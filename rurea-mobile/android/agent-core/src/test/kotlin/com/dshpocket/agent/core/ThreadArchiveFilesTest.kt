package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

class ThreadArchiveFilesTest {
    private fun root(): Path = Files.createTempDirectory("thread-archive")
    private fun Path.head() = resolve(StorageMigrator.THREAD_FILE)
    private fun Path.archive() = resolve(StorageMigrator.THREAD_ARCHIVE_DIR)
    private fun Path.chunkFiles() = if (Files.isDirectory(archive())) Files.list(archive()).use { files -> files.map { it.fileName.toString() }.toList().toSet() } else emptySet()
    private fun Path.manifestVersion() = Json.parseToJsonElement(Files.readString(resolve(StorageMigrator.MANIFEST_FILE))).jsonObject["schemaVersion"]!!.jsonPrimitive.int
    private fun copyOf(source: Path): Path = root().also { target ->
        Files.walk(source).use { paths -> paths.forEach { if (it != source) Files.copy(it, target.resolve(source.relativize(it).toString())) } }
    }

    private fun body(chunk: String?) = if (chunk == null) """{"live":"a"}""" else """{"live":"a","chunk":"$chunk"}"""

    /** Commits one chunk holding [text] in place of [previous]. */
    private fun ThreadArchiveFiles.put(revision: String, text: String, previous: String? = null): String {
        val name = newChunkName()
        commit(stamp(), revision, body(name), mapOf(name to text.toByteArray()), listOfNotNull(previous), split = true)
        return name
    }

    @Test
    fun `every commit changes the stamp even when size and timestamp stay the same`() {
        val dir = root()
        val files = ThreadArchiveFiles(dir, writable = true)
        assertNull(files.stamp())
        val first = files.commit(null, "revision-1", """{"live":"a"}""", emptyMap(), emptyList(), split = false)
        val modified = Files.getLastModifiedTime(dir.head())
        val second = files.commit(first, "revision-2", """{"live":"b"}""", emptyMap(), emptyList(), split = false)
        Files.setLastModifiedTime(dir.head(), modified)
        assertEquals(first.size, second.size)
        assertNotEquals(first, files.stamp())
        assertEquals("""{"indexRevision":"revision-2","live":"b"}""", files.readHead()!!.text)
    }

    @Test
    fun `a power cut at any step leaves the old or the new state complete`() {
        val dir = root()
        ThreadArchiveFiles(dir, writable = true).put("revision-1", "old rows")
        val before = Files.readString(dir.head())
        val old = dir.chunkFiles().single()
        val cuts = mutableListOf<Pair<String, Path>>()
        val files = ThreadArchiveFiles(dir, writable = true, probe = { step -> cuts += step to copyOf(dir) })
        val new = files.put("revision-2", "new rows", previous = old)
        assertEquals(listOf("chunk", "layout", "head", "cleanup", "done"), cuts.map { it.first })
        for ((step, cut) in cuts) {
            val restarted = ThreadArchiveFiles(cut, writable = true)
            val head = restarted.readHead()!!
            val committed = step == "cleanup" || step == "done"
            val expected = if (committed) new else old
            assertEquals(step, committed, head.text != before)
            restarted.sweep(head.stamp, setOf(expected))
            assertEquals(step, setOf(expected), cut.chunkFiles())
            assertEquals(step, if (committed) "new rows" else "old rows", restarted.readChunk(expected))
        }
    }

    @Test
    fun `the manifest is raised before the first head that needs chunks and keeps its other fields`() {
        val dir = root()
        Files.writeString(dir.resolve(StorageMigrator.MANIFEST_FILE), """{"schemaVersion":2,"fromVersion":1,"migratedAt":77,"backupPath":"agent-backups/v1-77"}""")
        val atHead = mutableListOf<Int>()
        val files = ThreadArchiveFiles(dir, writable = true, probe = { if (it == "head") atHead += dir.manifestVersion() })
        files.commit(null, "revision-1", """{"live":"a"}""", emptyMap(), emptyList(), split = false)
        assertEquals("history without an archive stays writable for older builds", 2, dir.manifestVersion())
        files.put("revision-2", "rows")
        assertEquals(listOf(2, StorageMigrator.SPLIT_LAYOUT_VERSION), atHead)
        val report = StorageMigrator.migrateIfNeeded(dir, now = 99)
        assertEquals(StorageMigrator.MigrationStatus.UP_TO_DATE, report.status)
        assertEquals("agent-backups/v1-77", report.backupPath)
        assertEquals(77L, report.migratedAt)
    }

    @Test
    fun `a failed commit keeps the old state and gives the space back`() {
        val dir = root()
        val old = ThreadArchiveFiles(dir, writable = true).put("revision-1", "old rows")
        val before = Files.readString(dir.head())
        for (step in listOf("chunk", "layout", "head")) {
            val files = ThreadArchiveFiles(dir, writable = true, probe = { if (it == step) throw IOException("disk full") })
            assertThrows(IOException::class.java) { files.put("revision-2", "new rows", previous = old) }
            assertEquals(step, before, Files.readString(dir.head()))
            assertEquals(step, setOf(old), dir.chunkFiles())
        }
    }

    @Test
    fun `a stale writer is refused and cannot remove chunks that are in use`() {
        val dir = root()
        val first = ThreadArchiveFiles(dir, writable = true)
        val second = ThreadArchiveFiles(dir, writable = true)
        val old = first.put("revision-1", "old rows")
        val stale = first.stamp()
        val current = second.put("revision-2", "newer rows", previous = old)
        val name = first.newChunkName()
        val error = assertThrows(IllegalStateException::class.java) {
            first.commit(stale, "revision-3", body(name), mapOf(name to "lost update".toByteArray()), listOf(current), split = true)
        }
        assertEquals("THREAD_STORE_CONFLICT", error.message)
        assertEquals(setOf(current), dir.chunkFiles())
        first.sweep(stale!!, setOf(old))
        assertEquals("a sweep based on an outdated head must not delete anything", "newer rows", second.readChunk(current))
    }

    @Test
    fun `an unusable head takes its archive aside instead of leaving it to be swept`() {
        val dir = root()
        val files = ThreadArchiveFiles(dir, writable = true)
        val chunk = files.put("revision-1", "rows")
        assertNull("the archive stays while a head exists", files.quarantineArchive())
        val healthy = files.stamp()!!
        Files.writeString(dir.head(), "{broken")
        assertNull("only the version that was read may be moved", files.quarantineHead(healthy))
        assertTrue(files.quarantineHead(files.stamp()!!)!!.startsWith("agent-thread.json.corrupt."))
        val moved = files.quarantineArchive(now = 5)!!
        assertEquals("agent-threads.corrupt.5", moved)
        assertEquals("rows", Files.readString(dir.resolve(moved).resolve(chunk)))
        assertFalse(files.hasArchive())
    }

    @Test
    fun `sweep only touches its own leftovers`() {
        val dir = root()
        val files = ThreadArchiveFiles(dir, writable = true)
        val kept = files.put("revision-1", "rows")
        val orphan = files.newChunkName()
        for (name in listOf(orphan, ".chunk-1.tmp", "$orphan.corrupt.9", "notes.txt")) Files.writeString(dir.archive().resolve(name), "x")
        files.sweep(files.stamp()!!, setOf(kept))
        assertEquals(setOf(kept, "$orphan.corrupt.9", "notes.txt"), dir.chunkFiles())
    }

    @Test
    fun `read only access never writes and names cannot leave the archive`() {
        val dir = root()
        val chunk = ThreadArchiveFiles(dir, writable = true).put("revision-1", "rows")
        Files.writeString(dir.archive().resolve(".chunk-1.tmp"), "x")
        val files = ThreadArchiveFiles(dir, writable = false)
        val head = files.readHead()!!
        files.sweep(head.stamp, emptySet())
        assertNull(files.quarantineHead(head.stamp))
        assertNull(files.quarantineChunk(chunk))
        assertThrows(IllegalStateException::class.java) { files.commit(head.stamp, "revision-2", body(null), emptyMap(), listOf(chunk), split = false) }
        assertEquals(setOf(chunk, ".chunk-1.tmp"), dir.chunkFiles())
        assertNull(files.readChunk(files.newChunkName()))
        for (name in listOf("../agent-thread.json", "agent-thread.json", "")) {
            assertFalse(ThreadArchiveFiles.isChunkName(name))
            assertThrows(IllegalArgumentException::class.java) { files.readChunk(name) }
        }
        assertNotNull(files.readChunk(chunk))
    }
}
