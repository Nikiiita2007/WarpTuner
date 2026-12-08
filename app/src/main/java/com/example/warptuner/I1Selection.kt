package com.example.warptuner

import java.io.InputStream
import java.security.MessageDigest

internal enum class I1SelectionProblem { TOO_LARGE, MISSING_I1, ACCOUNT_CHANGED, BUSY, INVALID_CONFIG }
internal class I1SelectionException(val problem: I1SelectionProblem) : Exception()

/** A comparison token only; never persist account JSON in UI saved state. */
internal fun i1SelectionAccountToken(account: String): String =
    if (account.isBlank()) "" else MessageDigest.getInstance("SHA-256")
        .digest(account.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

/** Caller owns and closes input. No source contents are logged or persisted. */
internal fun readSelectedI1(input: InputStream, checkActive: () -> Unit = {}): String {
    val text = try {
        readConfigFileText(input, checkActive)
    } catch (_: ConfigFileTooLargeException) {
        throw I1SelectionException(I1SelectionProblem.TOO_LARGE)
    }
    return profileI1(text)
        ?: throw I1SelectionException(I1SelectionProblem.MISSING_I1)
}
