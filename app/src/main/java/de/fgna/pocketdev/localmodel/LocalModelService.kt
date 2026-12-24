package de.fgna.pocketdev.localmodel

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import java.util.concurrent.Executors

/**
 * Runs the model in an isolated process: without network, files or credentials of the app. A broken model file
 * or a lack of memory ends only this process, never an SSH session.
 */
class LocalModelService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var engine: LlamaEngine? = null
    private var callback: IModelCallback? = null

    private val binder = object : IModelService.Stub() {
        override fun load(file: ParcelFileDescriptor, library: String, contextSize: Int, threads: Int, callback: IModelCallback) {
            this@LocalModelService.callback = callback
            work {
                file.use {
                    System.loadLibrary(library)
                    val loaded = LlamaEngine().also { engine = it }.load(it.fd, contextSize, threads)
                    callback.loaded(loaded)
                }
            }
        }

        // The app waits for the end of a cancelled answer before it asks again, so this cannot revive one.
        override fun ask(question: String) {
            engine?.proceed()
            work {
                val current = checkNotNull(engine) { "No model is loaded." }
                current.ask(question) { callback?.text(it) }
                callback?.finished()
            }
        }

        override fun cancel() { engine?.cancel() }
    }

    private fun work(task: () -> Unit) = worker.execute {
        try {
            task()
        } catch (error: Throwable) {
            runCatching { callback?.failed(error.message ?: error.javaClass.simpleName) }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    /** Android would keep the empty process and with it the memory of the model. */
    override fun onDestroy() = Process.killProcess(Process.myPid())
}
