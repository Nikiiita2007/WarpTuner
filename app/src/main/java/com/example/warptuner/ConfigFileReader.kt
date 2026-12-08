package com.example.warptuner

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal class ConfigFileTooLargeException : IOException()

private const val CONFIG_FILE_LIMIT_BYTES = 128 * 1024

/** Caller closes the stream. Reject oversized files before extracting settings from them. */
internal fun readConfigFileText(input: InputStream, checkActive: () -> Unit): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (bytes.size() + count > CONFIG_FILE_LIMIT_BYTES) throw ConfigFileTooLargeException()
        bytes.write(buffer, 0, count)
    }
    checkActive()
    return bytes.toString("UTF-8").removePrefix("\uFEFF")
}

internal fun readObfuscationTemplate(input: InputStream, checkActive: () -> Unit = {}): String =
    extractTemplate(readConfigFileText(input, checkActive))
