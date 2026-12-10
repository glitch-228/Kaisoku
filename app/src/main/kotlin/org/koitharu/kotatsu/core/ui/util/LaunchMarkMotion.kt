package org.koitharu.kotatsu.core.ui.util

import android.graphics.drawable.Animatable
import android.os.Build
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import org.koitharu.kotatsu.R

/** Use Android's existing starting window; never hold first draw or add a second splash Activity. */
object LaunchMarkMotion {
    fun install(activity: AppCompatActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        activity.splashScreen.setOnExitAnimationListener { screen ->
            if (!InterfaceMotion.enabled(activity)) { screen.remove(); return@setOnExitAnimationListener }
            val icon = screen.iconView as? ImageView
            icon?.setImageResource(R.drawable.avd_splash)
            (icon?.drawable as? Animatable)?.start()
            val cleanup = object : DefaultLifecycleObserver {
                fun finish() {
                    screen.animate().withEndAction(null).cancel()
                    (icon?.drawable as? Animatable)?.stop()
                    screen.remove()
                    activity.lifecycle.removeObserver(this)
                }
                override fun onStop(owner: LifecycleOwner) = finish()
            }
            activity.lifecycle.addObserver(cleanup)
            // First content is already drawn underneath; a finite exit replaces the default transition.
            screen.animate().alpha(0f).setDuration(180).withEndAction { cleanup.finish() }.start()
        }
    }
}
