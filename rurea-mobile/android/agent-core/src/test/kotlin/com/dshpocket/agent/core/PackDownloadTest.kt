package com.dshpocket.agent.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val bytes = ByteArray(300_000) { (it * 31).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val target get() = File(folder.root, "parts/pack")

    /** Gives [length] bytes from [from] and then breaks like a lost connection. */
    private fun breaking(from: Long, length: Int): InputStream = object : InputStream() {
        private val inner = ByteArrayInputStream(bytes, from.toInt(), length)
        override fun read(): Int = inner.read().also { if (it < 0) throw IOException("timeout") }
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { if (it < 0) throw IOException("timeout") }
    }

    @Test fun goesOnWhereTheLineBroke() {
        val asked = mutableListOf<Long>(); val waits = mutableListOf<Long>(); val seen = mutableListOf<Long>()
        PackDownload({ at -> asked += at; PackDownload.Piece(at, breaking(at, minOf(100_000, bytes.size - at.toInt()))) }, {}, { waits += it })
            .fetch(target, bytes.size.toLong(), sha) { seen += it }
        assertArrayEquals(bytes, target.readBytes())
        assertEquals(listOf(0L, 100_000L, 200_000L), asked)
        assertEquals("every piece brought something, so it never waits long", listOf(1_000L, 1_000L), waits)
        assertEquals(seen.sorted(), seen); assertEquals(bytes.size.toLong(), seen.last())
    }

    @Test fun keepsWhatItHasForTheNextPress() {
        var online = true
        fun load() = PackDownload({ at -> if (!online) throw IOException("offline"); online = false; PackDownload.Piece(at, breaking(at, 120_000)) }, {}, {})
            .fetch(target, bytes.size.toLong(), sha) {}
        assertEquals(PackDownload.INTERRUPTED, assertThrows(IOException::class.java) { load() }.message)
        assertEquals(120_000L, target.length())
        val asked = mutableListOf<Long>()
        PackDownload({ at -> asked += at; PackDownload.Piece(at, ByteArrayInputStream(bytes, at.toInt(), bytes.size)) }, {}, {}).fetch(target, bytes.size.toLong(), sha) {}
        assertEquals(listOf(120_000L), asked); assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun aServerThatStartsOverDoesNotDoubleTheFile() {
        target.parentFile!!.mkdirs(); target.writeBytes(bytes.copyOf(1_000))
        PackDownload({ PackDownload.Piece(0, bytes.inputStream()) }, {}, {}).fetch(target, bytes.size.toLong(), sha) {}
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test fun cancellingAndWrongContentEndIt() {
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            PackDownload({ at -> PackDownload.Piece(at, breaking(at, 1_000)) }, { check(++calls < 3) { "安装已取消" } }, {}).fetch(target, bytes.size.toLong(), sha) {}
        }
        target.delete()
        val wrong = bytes.copyOf().also { it[7] = 9 }
        assertThrows(IllegalArgumentException::class.java) { PackDownload({ PackDownload.Piece(0, wrong.inputStream()) }, {}, {}).fetch(target, bytes.size.toLong(), sha) {} }
        assertFalse("a bad file would fail every later try", target.exists())
        assertThrows(IllegalArgumentException::class.java) { PackDownload({ PackDownload.Piece(0, (bytes + 1).inputStream()) }, {}, {}).fetch(target, bytes.size.toLong(), sha) {} }
    }
}
