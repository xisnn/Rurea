package com.dshpocket.agent.core

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * On-disk protocol for chat history: one small head file plus immutable archive chunks.
 *
 * - `agent-thread.json` (the head) holds every session's live messages and the names of its
 *   archive chunks. Replacing the head is the only commit point.
 * - `agent-threads/<uuid>.json` holds older messages of exactly one session. A chunk is never
 *   edited: changed rows go to a new file, and the old one is deleted after the head stops
 *   naming it.
 *
 * So at any instant the head on disk names only complete, fsynced chunks. A power cut before the
 * head swap leaves the previous state plus unreferenced files, which [sweep] removes later.
 *
 * This class knows nothing about message contents; [probe] exists so tests can observe each step.
 */
class ThreadArchiveFiles(
    rootDir: Path,
    private val writable: Boolean,
    /** Preferred upper bound for one chunk file. */
    val chunkBytes: Int = 256 * 1024,
    private val probe: (String) -> Unit = {},
) {
    private val root = rootDir.toAbsolutePath().normalize()
    private val head = root.resolve(StorageMigrator.THREAD_FILE)
    private val archive = root.resolve(StorageMigrator.THREAD_ARCHIVE_DIR)
    private val lock = locks.computeIfAbsent(root) { Any() }
    private var layoutRaised = false

    /**
     * Identity of one head version. Every head written here starts with a fresh random revision,
     * so [opening] changes on each commit even when size and timestamp do not.
     */
    data class Stamp(val size: Long, val modified: Long, val file: String, val opening: String)

    class Head(val stamp: Stamp, val text: String)

    /** Null when there is no head file. */
    fun stamp(): Stamp? = try {
        val attributes = Files.readAttributes(head, BasicFileAttributes::class.java)
        val opening = Files.newInputStream(head).use { input ->
            val buffer = ByteArray(OPENING_BYTES)
            var filled = 0
            while (filled < buffer.size) {
                val count = input.read(buffer, filled, buffer.size - filled)
                if (count < 0) break
                filled += count
            }
            String(buffer, 0, filled, Charsets.ISO_8859_1)
        }
        Stamp(attributes.size(), attributes.lastModifiedTime().toMillis(), attributes.fileKey()?.toString().orEmpty(), opening)
    } catch (_: NoSuchFileException) {
        null
    }

    /** Reads the head together with a stamp that is known to describe the same bytes. */
    fun readHead(): Head? {
        repeat(READ_ATTEMPTS) {
            val before = stamp() ?: return null
            val text = try {
                String(Files.readAllBytes(head), Charsets.UTF_8)
            } catch (_: NoSuchFileException) {
                return@repeat
            }
            if (stamp() == before) return Head(before, text)
        }
        throw IOException("THREAD_STORE_BUSY")
    }

    fun hasArchive(): Boolean = Files.isDirectory(archive) && archiveEntries().any { CHUNK_NAME.matches(it.fileName.toString()) }

    fun newChunkName(): String = UUID.randomUUID().toString() + CHUNK_SUFFIX

    /** Null when the chunk is gone. Other I/O errors propagate: an unreadable file is not a lost one. */
    fun readChunk(name: String): String? = try {
        String(Files.readAllBytes(chunk(name)), Charsets.UTF_8)
    } catch (_: NoSuchFileException) {
        null
    }

    /**
     * Writes [chunks], then replaces the head with [body] tagged with [revision], then deletes
     * [obsolete] chunks. Fails without touching the committed state when the head on disk is no
     * longer [base], so a stale writer cannot overwrite or orphan newer messages.
     *
     * @param split true when the new head refers to chunks. The manifest is raised first, so an
     *   older app build opens the data read-only instead of dropping the references.
     */
    fun commit(
        base: Stamp?,
        revision: String,
        body: String,
        chunks: Map<String, ByteArray>,
        obsolete: Collection<String>,
        split: Boolean,
    ): Stamp = synchronized(lock) {
        check(writable) { "STORAGE_DOWNGRADE_BLOCKED" }
        require(REVISION.matches(revision) && body.startsWith("{") && body.length > 2)
        check(stamp() == base) { "THREAD_STORE_CONFLICT" }
        val opening = "{\"indexRevision\":\"$revision\","
        try {
            for ((name, bytes) in chunks) {
                probe("chunk")
                val target = chunk(name)
                check(!Files.exists(target)) { "ARCHIVE_NAME_TAKEN" }
                StorageMigrator.atomicWriteBytes(target, bytes, TEMP_PREFIX)
                check(Files.readAllBytes(target).contentEquals(bytes)) { "ARCHIVE_VERIFY_FAILED" }
            }
            if (chunks.isNotEmpty()) syncDirectory(archive)
            if (split && !layoutRaised) {
                probe("layout")
                StorageMigrator.raiseToSplitLayout(root)
                layoutRaised = true
            }
            probe("head")
            StorageMigrator.atomicWriteBytes(head, (opening + body.substring(1)).toByteArray(Charsets.UTF_8), ".agent-thread-")
        } catch (error: Throwable) {
            // Free the space again (a full disk is the likely cause), unless the head did land.
            val landed = runCatching { stamp()?.opening?.startsWith(opening) == true }.getOrDefault(true)
            if (!landed) for (name in chunks.keys) runCatching { Files.deleteIfExists(chunk(name)) }
            throw error
        }
        syncDirectory(root)
        probe("cleanup")
        for (name in obsolete) runCatching { Files.deleteIfExists(chunk(name)) }
        probe("done")
        stamp() ?: throw IOException("THREAD_STORE_BUSY")
    }

    /**
     * Removes leftovers of an interrupted commit. Only call with the references of a head that was
     * parsed successfully; without a readable head the chunks are the user's only copy.
     */
    fun sweep(stamp: Stamp, referenced: Set<String>): Unit = synchronized(lock) {
        if (!writable || !Files.isDirectory(archive) || stamp() != stamp) return
        for (path in archiveEntries()) {
            val name = path.fileName.toString()
            val leftover = name.startsWith(TEMP_PREFIX) || CHUNK_NAME.matches(name) && name !in referenced
            if (leftover) runCatching { Files.deleteIfExists(path) }
        }
    }

    /** Moves the unusable head [bad] aside, but never a head that was written after [bad] was read. */
    fun quarantineHead(bad: Stamp): String? = synchronized(lock) {
        if (!writable || stamp() != bad) null else StorageMigrator.quarantineCorruptFile(head)?.fileName?.toString()
    }

    /** Moves an unparseable chunk aside; the head keeps naming it, so a repaired file is found again. */
    fun quarantineChunk(name: String): String? = synchronized(lock) {
        if (!writable) null else StorageMigrator.quarantineCorruptFile(chunk(name))
            ?.let { StorageMigrator.THREAD_ARCHIVE_DIR + "/" + it.fileName }
    }

    /** With no usable head, sets the whole archive aside so later commits can never sweep it. */
    fun quarantineArchive(now: Long = System.currentTimeMillis()): String? = synchronized(lock) {
        if (!writable || Files.exists(head) || !hasArchive()) return null
        var target = root.resolve(StorageMigrator.THREAD_ARCHIVE_DIR + ".corrupt.$now")
        var suffix = 1
        while (Files.exists(target)) target = root.resolve(StorageMigrator.THREAD_ARCHIVE_DIR + ".corrupt.$now.${suffix++}")
        Files.move(archive, target, StandardCopyOption.ATOMIC_MOVE)
        target.fileName.toString()
    }

    private fun archiveEntries(): List<Path> = Files.newDirectoryStream(archive).use { it.toList() }

    private fun chunk(name: String): Path {
        require(CHUNK_NAME.matches(name)) { "ARCHIVE_NAME_INVALID" }
        return archive.resolve(name)
    }

    /** Persists renames themselves. Some filesystems refuse to open directories; the swap stays atomic there. */
    private fun syncDirectory(directory: Path) {
        runCatching { FileChannel.open(directory, StandardOpenOption.READ).use { it.force(true) } }
    }

    companion object {
        private val locks = ConcurrentHashMap<Path, Any>()
        private const val OPENING_BYTES = 128
        private const val READ_ATTEMPTS = 5
        private const val CHUNK_SUFFIX = ".json"
        private const val TEMP_PREFIX = ".chunk-"
        private val CHUNK_NAME = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.json")
        private val REVISION = Regex("[0-9a-zA-Z-]{8,64}")

        fun isChunkName(name: String): Boolean = CHUNK_NAME.matches(name)
    }
}
