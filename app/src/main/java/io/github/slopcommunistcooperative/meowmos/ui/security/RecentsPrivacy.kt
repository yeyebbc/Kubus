package io.github.slopcommunistcooperative.meowmos.ui.security

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.slopcommunistcooperative.meowmos.ext.settingsDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps notes out of the recent-apps preview while app lock is on. Screenshots by the user still work. */
internal class RecentsPrivacy private constructor() : Application.ActivityLifecycleCallbacks {
    private val activities = mutableSetOf<Activity>()

    // Hidden until the settings are known.
    private var hidden = true

    private fun update(hide: Boolean) {
        hidden = hide
        activities.forEach { it.setRecentsScreenshotEnabled(!hide) }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        activities += activity
        activity.setRecentsScreenshotEnabled(!hidden)
    }

    override fun onActivityDestroyed(activity: Activity) {
        activities -= activity
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    companion object {
        fun install(application: Application) {
            val privacy = RecentsPrivacy()
            application.registerActivityLifecycleCallbacks(privacy)
            ProcessLifecycleOwner.get().lifecycleScope.launch {
                application.settingsDataStore.data
                    .map { it.appLockEnabled }
                    .catch { emit(true) }
                    .distinctUntilChanged()
                    .collect(privacy::update)
            }
        }
    }
}
