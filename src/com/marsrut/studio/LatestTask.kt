package com.marsrut.studio

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors

/**
 * One channel of background requests where only the latest one counts. Each [launch] supersedes
 * the request before it, and [cancel] supersedes it without starting a new one: a superseded
 * result is dropped. A result reaches `onResult` on the main thread, and only while [isAlive].
 *
 * An exception from `work` no longer kills the app: [launch]'s `recover` turns it into a value
 * that is delivered like a result, or, without `recover`, it is logged and dropped.
 *
 * Call [launch] and [cancel] on the main thread. The token that decides "latest" lives here, not
 * in the screen state, so resetting that state cannot make an old result look current.
 */
class LatestTask(private val isAlive: () -> Boolean) {
    private var generation = 0

    fun <T> launch(work: () -> T, recover: ((Exception) -> T)? = null, onResult: (T) -> Unit) {
        val gen = ++generation
        POOL.execute {
            val value: T = try {
                work()
            } catch (e: Exception) {
                if (recover == null) {
                    Log.w(TAG, "background request failed", e)
                    return@execute
                }
                recover(e)
            }
            MAIN.post {
                if (gen == generation && isAlive()) onResult(value)
            }
        }
    }

    /** Drops the result of the request in flight, if there is one. */
    fun cancel() {
        generation++
    }

    private companion object {
        const val TAG = "LatestTask"
        val MAIN = Handler(Looper.getMainLooper())
        val POOL = Executors.newCachedThreadPool { r -> Thread(r, "ui-request").apply { isDaemon = true } }
    }
}
