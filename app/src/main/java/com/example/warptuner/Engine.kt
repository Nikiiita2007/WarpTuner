package com.example.warptuner

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.amnezia.awg.backend.GoBackend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.backend.TunnelActionHandler
import org.amnezia.awg.config.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal fun Context.activeVpnNetwork(): Network {
    val cm = getSystemService(ConnectivityManager::class.java)
    val network = cm.activeNetwork ?: throw IOException("VPN network unavailable")
    if (cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) {
        throw IOException("VPN route unavailable")
    }
    return network
}

internal fun URL.openProbeConnection(network: Network?): HttpURLConnection =
    (if (network == null) openConnection() else network.openConnection(this)) as HttpURLConnection

class SimpleTunnel(private val tunnelName: String) : Tunnel {
    override fun getName(): String = tunnelName
    override fun onStateChange(newState: Tunnel.State) {}
    override fun isIpv4ResolutionPreferred(): Boolean = false
    override fun isMetered(): Boolean = false
}

/** The app does not run pre/post up/down scripts. */
class NoopHandler : TunnelActionHandler {
    override fun runPreUp(scripts: Collection<String?>?) {}
    override fun runPostUp(scripts: Collection<String?>?) {}
    override fun runPreDown(scripts: Collection<String?>?) {}
    override fun runPostDown(scripts: Collection<String?>?) {}
}

internal class GoTunnelBackend(ctx: Context) : TunnelBackend {
    private val applicationContext = ctx.applicationContext
    // Parse invalid configs before initializing the native backend, as before the refactor.
    private val backend by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        GoBackend(applicationContext, NoopHandler())
    }
    private val tunnel = SimpleTunnel("warptuner")

    override fun up(config: String): String {
        val original = Config.parse(ByteArrayInputStream(config.trim().toByteArray()))
        val effective = russianAppBypassConfig(applicationContext, config)
        val parsed = if (effective == config) original
            else Config.parse(ByteArrayInputStream(effective.trim().toByteArray()))
        TelegramProxy.stop(applicationContext, "Туннель переподключается. Прокси остановлен.")
        return backend.setState(tunnel, Tunnel.State.UP, parsed).name
    }

    override fun down(): String {
        TelegramProxy.stop(applicationContext, "Туннель отключён. Прокси остановлен.")
        return backend.setState(tunnel, Tunnel.State.DOWN, null).name
    }
    override fun state(): String = backend.getState(tunnel).name
}

object Engine {
    // The adapter retains only application context.
    @SuppressLint("StaticFieldLeak")
    @Volatile private var operations: TunnelOperations? = null

    // Initialization is synchronized; operation sequences are NOT serialized here.
    private fun operations(ctx: Context): TunnelOperations =
        operations ?: synchronized(this) {
            operations ?: TunnelOperations(GoTunnelBackend(ctx.applicationContext)).also {
                operations = it
            }
        }

    fun up(ctx: Context, text: String): String = operations(ctx).up(text)
    fun down(ctx: Context): String = operations(ctx).down()
    fun state(ctx: Context): String = operations(ctx).state()

    fun trace(ctx: Context): String {
        val route = if (state(ctx) == "UP") ctx.activeVpnNetwork() else null
        val c = URL("https://www.cloudflare.com/cdn-cgi/trace")
            .openProbeConnection(route)
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.instanceFollowRedirects = false
        c.useCaches = false
        val trace = try {
            if (c.responseCode != 200) throw IOException("Trace unavailable")
            c.inputStream.bufferedReader().use { reader ->
                reader.readBounded(16_384).lineSequence()
                    .filter { it.startsWith("warp=") || it.startsWith("ip=") || it.startsWith("loc=") }
                    .joinToString("\n")
            }.ifBlank { "Сервис trace не вернул диагностические поля." }
        } catch (_: IOException) {
            "Проверка trace не выполнена: сервис недоступен или истёк тайм-аут."
        } finally {
            c.disconnect()
        }
        return trace + "\n\n" + downloadSpeedSummary(route)
    }
}
