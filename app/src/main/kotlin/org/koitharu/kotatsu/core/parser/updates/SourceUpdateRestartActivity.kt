package org.koitharu.kotatsu.core.parser.updates

import android.app.Activity
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process
import org.koitharu.kotatsu.main.ui.MainActivity

/** Uses the existing lightweight auxiliary process: mapped source DEX cannot be hot-swapped. */
class SourceUpdateRestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pid = intent.getIntExtra(MAIN_PID, -1)
        val manager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        manager.runningAppProcesses?.firstOrNull {
            it.pid == pid && it.uid == Process.myUid() && it.processName == packageName
        }?.let { Process.killProcess(it.pid) }
        startActivity(Intent.makeRestartActivityTask(ComponentName(this, MainActivity::class.java)))
        finishAndRemoveTask()
    }

    companion object {
        private const val MAIN_PID = "main_pid"
        fun restart(context: Context) {
            context.startActivity(Intent(context, SourceUpdateRestartActivity::class.java)
                .putExtra(MAIN_PID, Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        }
    }
}
