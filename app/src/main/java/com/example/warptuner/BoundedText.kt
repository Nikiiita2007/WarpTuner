package com.example.warptuner

import java.io.IOException
import java.io.Reader

internal const val CONFIG_CHAR_LIMIT = 200_000
internal class TextLimitExceeded : IOException()

internal fun Reader.readBounded(limit: Int, beforeRead: () -> Unit = {}): String = buildString {
    val buffer = CharArray(4096)
    while (true) {
        beforeRead()
        val count = read(buffer, 0, minOf(buffer.size, limit - length + 1))
        if (count < 0) break
        if (count == 0) throw IOException("Reader made no progress")
        if (length + count > limit) throw TextLimitExceeded()
        append(buffer, 0, count)
    }
}
