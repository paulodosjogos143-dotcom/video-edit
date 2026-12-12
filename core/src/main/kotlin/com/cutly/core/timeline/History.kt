package com.cutly.core.timeline

/**
 * Snapshot-based undo/redo history. Snapshots are opaque strings (the app
 * stores serialized project JSON), which keeps this class generic and tested.
 */
class History<T>(
    private val limit: Int = 50,
    private val snapshot: (T) -> String,
    private val restore: (String) -> T,
) {
    private val past = ArrayDeque<String>()
    private val future = ArrayDeque<String>()
    private var current: String? = null

    fun seed(state: T) {
        current = snapshot(state)
        past.clear()
        future.clear()
    }

    /** Records a new state, clearing the redo stack. */
    fun record(state: T) {
        val next = snapshot(state)
        if (next == current) return
        current?.let { past.addLast(it) }
        while (past.size > limit) past.removeFirst()
        future.clear()
        current = next
    }

    fun canUndo(): Boolean = past.isNotEmpty()

    fun canRedo(): Boolean = future.isNotEmpty()

    fun undo(): T? {
        val prev = past.removeLastOrNull() ?: return null
        current?.let { future.addLast(it) }
        current = prev
        return restore(prev)
    }

    fun redo(): T? {
        val next = future.removeLastOrNull() ?: return null
        current?.let { past.addLast(it) }
        current = next
        return restore(next)
    }

    fun clear() {
        past.clear()
        future.clear()
        current = null
    }
}
