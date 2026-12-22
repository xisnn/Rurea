package com.dshpocket.agent.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val password get() = "口令 pass".toCharArray()

    private fun sealed(write: (BackupArchive.Writer) -> Unit): ByteArray =
        ByteArrayOutputStream().also { out -> BackupArchive.write(EncryptedConfiguration.seal(out, password), write) }.toByteArray()

    private fun unpack(bytes: ByteArray, password: CharArray = this.password) = folder.newFolder().also { target ->
        val opened = EncryptedConfiguration.open(ByteArrayInputStream(bytes), password)
        assertEquals(2, opened.version)
        BackupArchive.unpack(opened.content, target)
    }

    @Test
    fun `a backup larger than the old limit comes back byte for byte`() {
        val photo = folder.newFile("photo.jpg").apply { writeBytes(ByteArray(20 * 1024 * 1024 + 7).also(Random(1)::nextBytes)) }
        val bytes = sealed { it.document("config.json", """{"name":"流云"}"""); it.file("files/a/照片 1.jpg", photo) }
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("config.json"))
        val out = unpack(bytes)
        assertEquals("""{"name":"流云"}""", out.resolve("config.json").readText())
        assertArrayEquals(photo.readBytes(), out.resolve("files/a/照片 1.jpg").readBytes())
    }

    @Test
    fun `a wrong password, a cut file and swapped parts are all refused`() {
        val big = folder.newFile().apply { writeBytes(ByteArray(3 * 1024 * 1024).also(Random(2)::nextBytes)) }
        val bytes = sealed { it.file("big", big) }
        assertTrue(assertThrows(IllegalArgumentException::class.java) { unpack(bytes, "other".toCharArray()) }.message!!.contains("口令不正确"))
        for (cut in listOf(bytes.size - 1, bytes.size / 2, 41 + 4 + 1024 * 1024 + 16)) {
            assertTrue(assertThrows(IllegalArgumentException::class.java) { unpack(bytes.copyOf(cut)) }.message!!.contains("不完整"))
        }
        val segment = 4 + 1024 * 1024 + 16
        val swapped = bytes.copyOf()
        bytes.copyInto(swapped, 41, 41 + segment, 41 + 2 * segment)
        bytes.copyInto(swapped, 41 + segment, 41, 41 + segment)
        assertThrows(IllegalArgumentException::class.java) { unpack(swapped) }
        assertThrows(IllegalArgumentException::class.java) { unpack(bytes.copyOf().also { it[bytes.size - 3] = (it[bytes.size - 3] + 1).toByte() }) }
        assertThrows(IllegalArgumentException::class.java) { EncryptedConfiguration.open(ByteArrayInputStream(ByteArray(100)), password) }
    }

    @Test
    fun `backups of the first version still open`() {
        val old = EncryptedConfiguration.encrypt("""{"version":1}""".toByteArray(), password)
        val opened = EncryptedConfiguration.open(ByteArrayInputStream(old), password)
        assertEquals(1, opened.version)
        assertEquals("""{"version":1}""", opened.content.readBytes().decodeToString())
        assertThrows(IllegalArgumentException::class.java) { EncryptedConfiguration.open(ByteArrayInputStream(old), "x".toCharArray()) }
    }

    @Test
    fun `no entry can leave the folder it is unpacked into`() {
        for (name in listOf("../evil", "/evil", "a/../../evil", "a\\..\\evil", "a//b", "")) {
            assertThrows(name, IllegalArgumentException::class.java) { sealed { it.document(name, "x") } }
            val raw = ByteArrayOutputStream()
            ZipOutputStream(raw).use { zip -> zip.putNextEntry(ZipEntry(name)); zip.write(1); zip.closeEntry() }
            assertThrows(name, IllegalArgumentException::class.java) { BackupArchive.unpack(ByteArrayInputStream(raw.toByteArray()), folder.newFolder()) }
        }
    }
}
