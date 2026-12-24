package de.fgna.pocketdev.localmodel

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

/** Runs one model at a time. Every failure is an [IllegalStateException] with a readable reason. */
interface ModelRunner {
    /** Loads the model, replacing another one, and returns its description. Closes [file]. */
    suspend fun load(file: ParcelFileDescriptor): String
    /** If the caller is cancelled, this returns only after the model has stopped. */
    suspend fun ask(question: String, onText: (String) -> Unit)
    /** Frees the memory. */
    fun unload()
}

internal object PhoneRequirements {
    private const val MB = 1024L * 1024

    /** Null if a model of this size can be loaded, otherwise what to do. */
    fun problem(modelBytes: Long, freeBytes: Long, abis: List<String>): String? {
        if ("arm64-v8a" !in abis) return "Local models need a phone with a 64-bit ARM processor."
        // Weights plus conversation and working memory.
        val needed = modelBytes + modelBytes / 10 + 300 * MB
        if (needed <= freeBytes) return null
        return "This model needs about ${needed / MB} MB of memory, but only ${freeBytes / MB} MB are free. Close other apps or choose a smaller model."
    }

    /** The faster library needs instructions that older processors do not have. */
    fun library(cpuInfo: String): String {
        val cores = cpuInfo.lines().filter { it.startsWith("Features") }.map { it.substringAfter(':').trim().split(' ') }
        val fast = cores.isNotEmpty() && cores.all { it.containsAll(listOf("asimddp", "fphp", "asimdhp")) }
        return if (fast) "pocketdev-llama-dotprod" else "pocketdev-llama"
    }
}

class IsolatedModelRunner(private val context: Context) : ModelRunner {
    private sealed interface Event {
        data class Loaded(val description: String) : Event
        data class Text(val part: String) : Event
        data object Finished : Event
        data class Failed(val message: String) : Event
    }

    private class Connection : ServiceConnection {
        val service = CompletableDeferred<IModelService>()
        val events = Channel<Event>(Channel.UNLIMITED)
        val callback = object : IModelCallback.Stub() {
            override fun loaded(description: String) { events.trySend(Event.Loaded(description)) }
            override fun text(part: String) { events.trySend(Event.Text(part)) }
            override fun finished() { events.trySend(Event.Finished) }
            override fun failed(message: String) { events.trySend(Event.Failed(message)) }
        }

        fun lost() {
            val error = IllegalStateException("The model stopped unexpectedly. The memory may be too small for it, or the file is damaged.")
            service.completeExceptionally(error)
            events.close(error)
        }

        override fun onServiceConnected(name: ComponentName, binder: IBinder) { service.complete(IModelService.Stub.asInterface(binder)) }
        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) = lost()
    }

    private var connection: Connection? = null

    override suspend fun load(file: ParcelFileDescriptor): String = file.use {
        unload()
        val memory = ActivityManager.MemoryInfo().also { info -> context.getSystemService(ActivityManager::class.java).getMemoryInfo(info) }
        PhoneRequirements.problem(file.statSize, memory.availMem, Build.SUPPORTED_ABIS.toList())?.let { problem -> error(problem) }
        val current = Connection()
        connection = current
        try {
            check(context.bindService(Intent(context, LocalModelService::class.java), current, Context.BIND_AUTO_CREATE)) { "The model could not be started." }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            val library = PhoneRequirements.library(runCatching { File("/proc/cpuinfo").readText() }.getOrDefault(""))
            current.call { load(file, library, CONTEXT_SIZE, threads, current.callback) }
            when (val event = current.events.receive()) {
                is Event.Loaded -> event.description
                is Event.Failed -> error(event.message)
                else -> error("The model answered unexpectedly.")
            }
        } catch (problem: Throwable) {
            // Ending the process is the fastest way to stop loading.
            unload()
            throw problem
        }
    }

    override suspend fun ask(question: String, onText: (String) -> Unit) {
        val current = checkNotNull(connection) { "No model is loaded." }
        var done = false
        try {
            current.call { ask(question) }
            while (true) when (val event = current.events.receive()) {
                is Event.Text -> onText(event.part)
                is Event.Failed -> { done = true; error(event.message) }
                else -> { done = true; return }
            }
        } catch (lost: IllegalStateException) {
            // Also reached by a cancelled coroutine, whose model is stopped below.
            if (current.events.isClosedForReceive) { done = true; if (connection === current) unload() }
            throw lost
        } finally {
            if (!done) withContext(NonCancellable) {
                runCatching {
                    current.call { cancel() }
                    while (current.events.receive() is Event.Text) Unit
                }.onFailure { if (connection === current) unload() }
            }
        }
    }

    private suspend fun Connection.call(action: IModelService.() -> Unit) {
        val target = service.await()
        try {
            target.action()
        } catch (_: android.os.RemoteException) {
            lost()
            service.await()
            error("The model stopped unexpectedly.")
        }
    }

    override fun unload() {
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
    }

    private companion object {
        const val CONTEXT_SIZE = 4096
    }
}
