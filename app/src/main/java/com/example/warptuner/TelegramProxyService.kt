package com.example.warptuner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.Socket

internal enum class TelegramProxyPhase { OFF, STARTING, RUNNING }

internal data class TelegramProxyStatus(
    val phase: TelegramProxyPhase = TelegramProxyPhase.OFF,
    val message: String = ""
)

internal object TelegramProxy {
    private val lock = Any()
    private var nextId = 0L
    private var activeId: Long? = null
    private var listener: LocalSocksProxy? = null
    private val _status = MutableStateFlow(TelegramProxyStatus())
    val status = _status.asStateFlow()

    fun start(context: Context) {
        synchronized(lock) {
            if (activeId != null) return
            val id = ++nextId
            activeId = id
            _status.value = TelegramProxyStatus(TelegramProxyPhase.STARTING, "Проверяю подключение к WARP…")
            try {
                val intent = Intent(context, TelegramProxyService::class.java).putExtra(PROXY_SESSION, id)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                activeId = null
                _status.value = TelegramProxyStatus(message = "Не удалось запустить прокси. Откройте WarpTuner и повторите попытку.")
            }
        }
    }

    fun isCurrent(id: Long): Boolean = synchronized(lock) { activeId == id }

    fun install(id: Long, proxy: LocalSocksProxy) {
        synchronized(lock) {
            if (activeId != id) {
                proxy.close()
                return
            }
            listener = proxy
            proxy.start()
            _status.value = TelegramProxyStatus(TelegramProxyPhase.RUNNING, "Прокси через WARP запущен.")
        }
    }

    fun stop(context: Context?, message: String, id: Long? = null) {
        synchronized(lock) {
            if (activeId == null || (id != null && id != activeId)) return
            listener?.close()
            listener = null
            activeId = null
            context?.let { runCatching { it.stopService(Intent(it, TelegramProxyService::class.java)) } }
            _status.value = TelegramProxyStatus(message = message)
        }
    }
}

private const val PROXY_SESSION = "proxy_session"
private const val STOP_PROXY = "com.example.warptuner.STOP_TELEGRAM_PROXY"

class TelegramProxyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private var sessionId: Long? = null
    private var startup: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(PROXY_SESSION, 0) ?: 0
        if (intent?.action == STOP_PROXY) {
            TelegramProxy.stop(this, "Прокси остановлен.", id)
            return START_NOT_STICKY
        }
        if (!TelegramProxy.isCurrent(id)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (sessionId == id) return START_NOT_STICKY
        startup?.cancel()
        clearNetworkWatch()
        sessionId = id
        try {
            showNotification(id, "Проверяю подключение к WARP")
        } catch (_: Exception) {
            TelegramProxy.stop(this, "Не удалось запустить фоновый прокси.", id)
            return START_NOT_STICKY
        }
        startup = scope.launch { startProxy(id) }
        return START_NOT_STICKY
    }

    private suspend fun startProxy(id: Long) {
        val token = tunnelOperationCoordinator.tryAcquire()
        if (token == null) {
            TelegramProxy.stop(this, "Дождитесь завершения операции с туннелем.", id)
            return
        }
        try {
            val ctx = applicationContext
            val network = withContext(Dispatchers.IO) {
                if (Engine.state(ctx) != "UP") throw ProxyStartFailure("Сначала подключите WARP в WarpTuner.")
                ctx.activeVpnNetwork().also {
                    if (!Prober.traceWarp(it)) throw ProxyStartFailure("Проверка через туннель не подтвердила WARP.")
                }
            }
            val route = WarpSocksRoute(ctx, network)
            watchNetwork(network, id)
            withContext(Dispatchers.IO) {
                route.checkNetwork()
                val password = Store(ctx).getOrCreateTelegramProxyPassword()
                val proxy = LocalSocksProxy(password, route, onListenerFailure = {
                    scope.launch { TelegramProxy.stop(ctx, "Ошибка локального прокси.", id) }
                })
                TelegramProxy.install(id, proxy)
            }
            if (TelegramProxy.isCurrent(id)) showNotification(id, "SOCKS5 на $TELEGRAM_PROXY_HOST:$TELEGRAM_PROXY_PORT")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProxyStartFailure) {
            TelegramProxy.stop(this, e.message.orEmpty(), id)
        } catch (_: BindException) {
            TelegramProxy.stop(this, "Порт $TELEGRAM_PROXY_PORT занят. Освободите его и повторите попытку.", id)
        } catch (_: SecretStorageException) {
            TelegramProxy.stop(this, "Не удалось безопасно сохранить пароль прокси.", id)
        } catch (_: Exception) {
            TelegramProxy.stop(this, "Не удалось запустить прокси через WARP. Проверьте подключение.", id)
        } finally {
            tunnelOperationCoordinator.release(token)
        }
    }

    private fun watchNetwork(route: Network, id: Long) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                if (network == route) stopOnNetworkChange(id)
            }

            override fun onAvailable(network: Network) {
                if (network != route) stopOnNetworkChange(id)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network == route && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    stopOnNetworkChange(id)
                }
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        networkCallback = callback
    }

    private fun stopOnNetworkChange(id: Long) {
        scope.launch { TelegramProxy.stop(this@TelegramProxyService, "Сеть WARP изменилась. Прокси остановлен.", id) }
    }

    private fun showNotification(id: Long, message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = "telegram_proxy"
        manager.createNotificationChannel(NotificationChannel(channel, "Прокси для Telegram", NotificationManager.IMPORTANCE_LOW))
        val stop = Intent(this, TelegramProxyService::class.java).setAction(STOP_PROXY).putExtra(PROXY_SESSION, id)
        val stopAction = PendingIntent.getService(this, 21, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("WarpTuner · прокси для Telegram")
            .setContentText(message)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Остановить", stopAction).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(21, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(21, notification)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        clearNetworkWatch()
        sessionId?.let { TelegramProxy.stop(null, "Прокси остановлен.", it) }
        super.onDestroy()
    }

    private fun clearNetworkWatch() {
        networkCallback?.let { connectivity.unregisterNetworkCallback(it) }
        networkCallback = null
    }
}

private class ProxyStartFailure(message: String) : IOException(message)

private class WarpSocksRoute(private val context: Context, private val network: Network) : SocksRoute {
    fun checkNetwork() {
        if (context.activeVpnNetwork() != network) throw IOException("VPN changed")
    }

    override fun resolve(host: String): List<InetAddress> {
        checkNetwork()
        return network.getAllByName(host).filter { it.isPublicProxyDestination() }
    }

    override fun createSocket(): Socket {
        checkNetwork()
        return network.socketFactory.createSocket()
    }
}
