package com.dshpocket.agent

import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.StorageMigrator
import java.io.File
import java.time.LocalDate

/** The finished journal pages of one companion, one file for each day. */
internal class BuddyJournal(private val directory: File) {
    private fun file(day: LocalDate) = File(directory, "$day.json")

    /** The latest first. */
    @Synchronized fun days(): List<LocalDate> = directory.list().orEmpty()
        .mapNotNull { name -> runCatching { LocalDate.parse(name.removeSuffix(".json")) }.getOrNull() }.sortedDescending()

    /** A damaged page reads as no page, so it can be written again. */
    @Synchronized fun read(day: LocalDate): JournalPage? = file(day).takeIf { it.isFile }?.let { runCatching { JournalPage.parse(it.readText()) }.getOrNull() }

    @Synchronized fun save(page: JournalPage) {
        check(directory.isDirectory || directory.mkdirs())
        StorageMigrator.atomicWriteBytes(file(page.day).toPath(), page.toJson().toByteArray(), ".journal-")
    }

    @Synchronized fun delete(day: LocalDate) = check(!file(day).exists() || file(day).delete()) { "没能删除这一页" }

    fun before(day: LocalDate, count: Int): List<JournalPage> = days().filter { it.isBefore(day) }.take(count).mapNotNull(::read)
}
