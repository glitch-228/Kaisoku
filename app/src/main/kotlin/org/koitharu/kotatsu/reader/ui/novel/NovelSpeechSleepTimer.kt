package org.koitharu.kotatsu.reader.ui.novel

import android.os.Handler
import android.os.SystemClock

/** Session-only elapsed-time timer. One callback, with no background polling. */
internal class NovelSpeechSleepTimer(
    private val handler: Handler,
    private val expire: () -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    var deadline: Long? = null
        private set
    private val callback = Runnable { expireIfDue() }

    fun expireIfDue(): Boolean {
        if (deadline?.let { now() >= it } == true) {
            clear()
            expire()
            return true
        }
        return false
    }

    fun setMinutes(minutes: Int) {
        require(minutes in 0..180)
        clear()
        if (minutes == 0) return
        val duration = minutes * 60_000L
        deadline = now() + duration
        handler.postDelayed(callback, duration)
    }

    fun clear() {
        handler.removeCallbacks(callback)
        deadline = null
    }
}
