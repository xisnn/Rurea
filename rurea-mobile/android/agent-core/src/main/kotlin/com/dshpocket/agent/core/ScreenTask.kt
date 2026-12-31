package com.dshpocket.agent.core

/**
 * A task on one screen. [packages]: the app whose page is on top, then the app the task belongs to. They differ while
 * an app shows a page of another one, and whoever moves the task takes both along.
 */
data class ScreenTask(val id: Int, val packages: List<String>) {
    /** How the helper process sends it. */
    fun line() = (listOf("$id") + packages).joinToString(" ")

    companion object {
        fun parse(line: String): ScreenTask? {
            val parts = line.split(' ').filter(String::isNotEmpty)
            return parts.firstOrNull()?.toIntOrNull()?.takeIf { it > 0 }?.let { ScreenTask(it, parts.drop(1)) }
        }
    }
}

/** Which tasks the user had in front of them during the last few seconds. */
class FrontTasks {
    private val lastSeen = HashMap<Int, Long>()
    private var front = -1
    private var cameAt = UNKNOWN
    private var passed: Int? = null

    /** [id] is in front at [at]; the one before it was there until now. */
    @Synchronized fun saw(id: Int, at: Long) {
        if (id != front) {
            if (front > 0) lastSeen[front] = at
            passed = front.takeIf { cameAt != UNKNOWN && at - cameAt <= PASSING_MS }
            // The first one may have been there for hours.
            cameAt = if (front > 0) at else UNKNOWN
            front = id
        }
        if (id > 0) lastSeen[id] = at
    }

    /** The task that was in front only for a moment before the present one came. */
    @Synchronized fun passed(): Int? = passed

    @Synchronized fun recent(now: Long): Set<Int> {
        lastSeen.values.removeAll { now - it > MEMORY_MS }
        return lastSeen.keys.toSet()
    }

    @Synchronized fun reset() {
        lastSeen.clear()
        front = -1
        cameAt = UNKNOWN
        passed = null
    }

    private companion object {
        const val MEMORY_MS = 5_000L
        const val PASSING_MS = 3_000L
        const val UNKNOWN = -1L
    }
}
