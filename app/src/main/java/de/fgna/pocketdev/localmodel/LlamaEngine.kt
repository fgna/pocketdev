package de.fgna.pocketdev.localmodel

/** Runs one model with llama.cpp. Not thread-safe, except for [cancel]. */
internal class LlamaEngine : AutoCloseable {
    private val handle = create()

    /** Reads the open file from its start; the caller may close it afterwards. Fails with a readable reason. */
    fun load(fd: Int, contextSize: Int, threads: Int): String {
        load(handle, fd, contextSize, threads)
        return String(describe(handle))
    }

    /** Every question starts a new conversation. [onText] receives the answer in parts. */
    fun ask(question: String, onText: (String) -> Unit) {
        ask(handle, question.toByteArray())
        while (true) onText(String(next(handle) ?: return))
    }

    /** Ends the current or next call early, until [proceed]. */
    fun cancel() = cancel(handle)

    fun proceed() = proceed(handle)

    override fun close() = destroy(handle)

    private external fun create(): Long
    private external fun load(handle: Long, fd: Int, contextSize: Int, threads: Int)
    private external fun describe(handle: Long): ByteArray
    private external fun ask(handle: Long, question: ByteArray)
    private external fun next(handle: Long): ByteArray?
    private external fun cancel(handle: Long)
    private external fun proceed(handle: Long)
    private external fun destroy(handle: Long)
}
