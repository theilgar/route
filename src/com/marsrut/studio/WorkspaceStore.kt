package com.marsrut.studio

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Keeps workspace.json in step with the in-memory [AppState] without writing it on every change.
 *
 * [markDirty] turns a burst of edits into one save, [SAVE_DELAY_MS] after the last of them. The JSON
 * is built on the main thread, because the state is mutable and only touched there; the bytes are
 * written on a background thread, to a temp file that then replaces the real one. [flush] saves at
 * once and waits for the write: call it from onPause and before anything that restarts the activity.
 */
class WorkspaceStore(private val dir: File, private val currentState: () -> AppState) {
    private val main = Handler(Looper.getMainLooper())
    private val saveRunnable = Runnable { save(wait = false) }

    /** True while a [markDirty] save is waiting to run. */
    var hasPendingSave = false
        private set

    /** Reads the saved workspace; null when there is none or it cannot be parsed. */
    fun load(): AppState? {
        waitFor(WRITER.submit {})  // a save from an activity that was just recreated may still be running
        val f = File(dir, FILE_NAME)
        if (!f.exists()) return null
        return try {
            AppStateJson.loadAppStateJson(f.readText(StandardCharsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** The workspace changed: save it once changes stop for [SAVE_DELAY_MS]. */
    fun markDirty() {
        main.removeCallbacks(saveRunnable)
        main.postDelayed(saveRunnable, SAVE_DELAY_MS)
        hasPendingSave = true
    }

    /** Saves now and waits (at most [WAIT_MS]) until the file is written. */
    fun flush() {
        main.removeCallbacks(saveRunnable)
        save(wait = true)
    }

    private fun save(wait: Boolean) {
        hasPendingSave = false
        val bytes = try {
            AppStateJson.serializeAppStateJson(currentState()).toByteArray(StandardCharsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "workspace not saved", e)
            return
        }
        val task = WRITER.submit { write(bytes) }
        if (wait) waitFor(task)
    }

    private fun write(bytes: ByteArray) {
        try {
            val tmp = File(dir, "$FILE_NAME.tmp")
            FileOutputStream(tmp).use { it.write(bytes) }
            tmp.renameTo(File(dir, FILE_NAME))
        } catch (e: Exception) {
            Log.w(TAG, "workspace not written", e)
        }
    }

    private fun waitFor(task: Future<*>) {
        try {
            task.get(WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        }
    }

    companion object {
        const val FILE_NAME = "workspace.json"
        private const val TAG = "WorkspaceStore"
        private const val SAVE_DELAY_MS = 400L
        /** Longest the main thread waits for a write in [flush] or [load]. */
        private const val WAIT_MS = 2000L
        /** One writer for the whole process, so saves from an old and a recreated activity never overlap. */
        private val WRITER = Executors.newSingleThreadExecutor { r ->
            Thread(r, "workspace-save").apply { isDaemon = true }
        }
    }
}
