package com.dshpocket.agent.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Fetches one big file over a phone's network. A break of fifteen seconds used to throw fifty megabytes away: now the
 * part that arrived stays in the target file and the next try, or the next press of the button, goes on behind it.
 */
class PackDownload(
    private val open: (offset: Long) -> Piece,
    private val active: () -> Unit,
    private val wait: (ms: Long) -> Unit,
) {
    /** [start]: where the server really begins. Zero when it does not know how to go on. */
    class Piece(val start: Long, val body: InputStream)

    fun fetch(target: File, bytes: Long, sha256: String, progress: (Long) -> Unit) {
        if (target.length() > bytes) target.delete()
        target.parentFile?.mkdirs()
        var failures = 0
        while (target.length() < bytes) {
            active()
            val before = target.length()
            progress(before)
            try {
                val piece = open(before)
                piece.body.use { body ->
                    require(piece.start == before || piece.start == 0L) { REFUSED }
                    FileOutputStream(target, piece.start > 0).use { out ->
                        SpeechPackIO.copy(body, out, bytes - piece.start) { active(); progress(piece.start + it) }
                    }
                }
            } catch (error: IOException) {
                active()
            }
            if (target.length() >= bytes) break
            // Anything that arrived means the line is there, so the patience starts anew.
            failures = if (target.length() > before) 0 else failures + 1
            if (failures >= PAUSES.size) throw IOException(INTERRUPTED)
            wait(PAUSES[failures])
        }
        val digest = MessageDigest.getInstance("SHA-256")
        target.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n); active() }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != sha256) {
            target.delete()
            throw IllegalArgumentException("SHA-256 或文件大小校验失败")
        }
    }

    companion object {
        const val INTERRUPTED = "网络断了，下好的部分还留着。网络恢复后再点一次，会接着下。"
        const val REFUSED = "下载地址没有给出这个文件，请稍后再试"
        private val PAUSES = longArrayOf(1_000, 3_000, 6_000, 12_000, 20_000, 30_000)
    }
}
