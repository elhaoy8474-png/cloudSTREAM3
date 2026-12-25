package com.kodastream.app.downloads


internal class DownloadCalls {
    /** One open call: the handle is what untrack needs, the lambda is how it closes. */
    class Handle internal constructor(internal val close: () -> Unit)

    private val calls = HashMap<String, MutableList<Handle>>()

    fun track(id: String, close: () -> Unit): Handle {
        val handle = Handle(close)
        synchronized(this) { calls.getOrPut(id) { mutableListOf() }.add(handle) }
        return handle
    }

    fun untrack(id: String, handle: Handle) {
        synchronized(this) {
            val list = calls[id] ?: return
            list.removeAll { it === handle }
            if (list.isEmpty()) calls.remove(id)
        }
    }

    /** Closes exactly this download's calls, and leaves every other one running. */
    fun cancel(id: String) {
        val open = synchronized(this) { calls.remove(id) } ?: return
        open.forEach { handle -> runCatching { handle.close() } }
    }

    /** How many calls this download has open; used by the tests. */
    fun openCount(id: String): Int = synchronized(this) { calls[id]?.size ?: 0 }
}
