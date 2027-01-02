package com.dshpocket.agent.core

/**
 * Finds the notes a new one may be meant to correct. Seen on a phone: “我以后早上都不喝” was noted, the next message said what, and both
 * notes stayed, the unclear one first. Which of the two is right is for the model to say; that they are close is counted here.
 */
object NearNotes {
    data class Note(val key: String, val value: String)

    fun find(key: String, value: String, notes: Collection<Note>): List<Note> = notes.filter { it.key != key }
        .map { it to maxOf(alike(it.key, key, 2), alike(it.value, value, 4) - VALUE_MORE) }
        .filter { (_, score) -> score >= ALIKE }.sortedByDescending { it.second }.take(2).map { it.first }

    /** How much of the shorter text is in the longer one. Fewer than [least] shared pieces say nothing. */
    private fun alike(first: String, second: String, least: Int): Double {
        val a = BuddyMemory.terms(first).toSet(); val b = BuddyMemory.terms(second).toSet()
        val both = a.intersect(b).size
        return if (both < least) 0.0 else both.toDouble() / minOf(a.size, b.size)
    }

    private const val ALIKE = 0.5
    /** Values are sentences and share words more easily than titles. */
    private const val VALUE_MORE = 0.2
}
