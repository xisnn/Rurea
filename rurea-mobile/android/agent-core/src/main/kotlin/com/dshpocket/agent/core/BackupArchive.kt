package com.dshpocket.agent.core

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The contents of a backup: small JSON documents and plain files, each under a checked name. */
object BackupArchive {
    const val MAX_BYTES = 1024L * 1024 * 1024
    const val MAX_DOCUMENT_BYTES = 64 * 1024 * 1024
    private const val MAX_ENTRIES = 50_000
    private val part = Regex("[^/\\\\\\u0000-\\u001f]{1,200}")

    fun name(value: String) = value.also {
        require(it.split('/').let { parts -> parts.size in 1..8 && parts.all { p -> part.matches(p) && p != "." && p != ".." } }) { "备份里有无效的文件名" }
    }

    class Writer internal constructor(private val zip: ZipOutputStream) {
        private var total = 0L
        private fun count(bytes: Long) {
            total += bytes
            require(total <= MAX_BYTES) { "要备份的内容超过 1 GB。请先删掉带大文件的旧聊天，再导出" }
        }
        fun document(name: String, text: String) {
            val bytes = text.toByteArray()
            require(bytes.size <= MAX_DOCUMENT_BYTES) { "有一项内容过大，无法备份" }
            count(bytes.size.toLong())
            zip.putNextEntry(ZipEntry(name(name))); zip.write(bytes); zip.closeEntry()
        }
        fun file(name: String, source: File) {
            count(source.length())
            source.inputStream().use { input -> zip.putNextEntry(ZipEntry(name(name))); input.copyTo(zip); zip.closeEntry() }
        }
    }

    fun write(out: OutputStream, body: (Writer) -> Unit) = ZipOutputStream(out).use { body(Writer(it)) }

    /** Unpacks everything into [target], an empty folder of the app's own. Nothing is applied yet. */
    fun unpack(input: InputStream, target: File) {
        val root = target.canonicalFile
        var total = 0L
        var entries = 0
        ZipInputStream(input).use { zip ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= MAX_ENTRIES) { "备份里的文件过多" }
                val file = File(root, name(entry.name)).canonicalFile
                require(!entry.isDirectory && file.path.startsWith(root.path + File.separator) && !file.exists()) { "备份里有无效的文件名" }
                check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                file.outputStream().use { out ->
                    while (true) {
                        val count = zip.read(buffer); if (count < 0) break
                        total += count
                        require(total <= MAX_BYTES) { "备份文件过大" }
                        out.write(buffer, 0, count)
                    }
                }
            }
            // The last encrypted segment proves that nothing was cut off.
            while (input.read(buffer) >= 0) Unit
        }
    }
}
