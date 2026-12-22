package com.dshpocket.agent.core

/** Ordered mailboxes for the current run and the next task. Only a steer invalidates the current model request. */
class RunSteerInbox<T : Any>(
    private val idOf: (T) -> String,
    private val onSteer: () -> Unit = {},
    /** Everything that still waits, after every change. */
    private val onChange: (List<T>) -> Unit = {},
) {
    private val pending = linkedMapOf<String, T>()
    private val queue = ArrayDeque<T>()

    @Volatile var revision = 0L
        private set

    @Synchronized fun offer(message: T) {
        val id = idOf(message)
        require(id.isNotBlank() && id !in pending)
        pending[id] = message
        revision++
        changed()
        onSteer()
    }

    private fun changed() = onChange(pending.values + queue)

    @Synchronized fun enqueue(message: T) { queue.addLast(message); changed() }
    @Synchronized fun removeQueued(id: String): T? {
        val index = queue.indexOfFirst { idOf(it) == id }
        return if (index < 0) null else queue.removeAt(index).also { changed() }
    }

    @Synchronized fun promoteQueuedToSteer(id: String): T? {
        if (id.isBlank() || id in pending) return null
        val message = removeQueued(id) ?: return null
        offer(message)
        return message
    }

    @Synchronized fun withdraw(id: String): Boolean = (pending.remove(id) != null).also { if (it) changed() }
    @Synchronized fun hasPending(): Boolean = pending.isNotEmpty()
    @Synchronized fun pending(): List<T> = pending.values.toList()
    @Synchronized fun queued(): List<T> = queue.toList()
    @Synchronized fun size(): Int = queue.size + pending.size
    @Synchronized fun removeQueuedIf(predicate: (T) -> Boolean) { if (queue.removeAll(predicate)) changed() }
    @Synchronized fun nextQueued(): T? = queue.removeFirstOrNull()?.also { changed() }

    @Synchronized fun drain(): List<T> = pending.values.toList().also { pending.clear(); if (it.isNotEmpty()) changed() }

    @Synchronized fun finish(userStopped: Boolean, rollForward: (T) -> T = { it }) {
        if (!userStopped) pending.values.mapTo(queue, rollForward)
        if (pending.isEmpty()) return
        pending.clear()
        changed()
    }
}
