package com.bumplog

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Reads at most [max] bytes. InputStream.readNBytes only exists from Android 13, and the app
 * supports Android 12, where calling it crashes the import.
 */
internal fun InputStream.readAtMost(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(65536)
    var left = max
    while (left > 0) {
        val n = read(buf, 0, minOf(buf.size, left))
        if (n < 0) break
        out.write(buf, 0, n)
        left -= n
    }
    return out.toByteArray()
}
