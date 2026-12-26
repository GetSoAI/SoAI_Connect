// SPDX-License-Identifier: MIT

package com.soai.android

import android.app.Activity
import android.app.Application
import com.soai.android.data.AppPreferences
import com.soai.android.notifications.SoAINotificationChannels
import com.soai.android.notifications.SoAINotificationServiceController
import com.soai.android.web.WebViewDataCleaner
import java.util.concurrent.atomic.AtomicBoolean

class SoAIApplication : Application(), Application.ActivityLifecycleCallbacks {

    private var startedActivityCount = 0
    private val foreground = AtomicBoolean(false)
    private val externalScreens = mutableSetOf<Pair<Activity, ExternalScreen>>()

    enum class ExternalScreen { UPLOAD, DOWNLOAD }

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerActivityLifecycleCallbacks(this)
        SoAINotificationChannels.ensure(this)
        if (AppPreferences.getInstance(this).incognitoMode) {
            WebViewDataCleaner.clearSessionData()
        }
    }

    fun isAppForegrounded(): Boolean {
        return foreground.get()
    }

    fun hasExternalScreen(): Boolean = externalScreens.isNotEmpty()

    fun onExternalScreenOpened(owner: Activity, screen: ExternalScreen) {
        externalScreens.add(owner to screen)
    }

    fun onExternalScreenClosed(owner: Activity, screen: ExternalScreen) {
        if (externalScreens.remove(owner to screen)) invalidateIncognitoData()
    }

    private fun invalidateIncognitoData() {
        val prefs = AppPreferences.getInstance(this)
        if (!prefs.incognitoMode || foreground.get() || externalScreens.isNotEmpty()) return

        WebViewDataCleaner.clearSessionData()
        SoAINotificationServiceController.stop(this)
    }

    override fun onActivityStarted(activity: Activity) {
        startedActivityCount += 1
        if (foreground.compareAndSet(false, true)) {
            SoAINotificationServiceController.sync(this)
        }
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivityCount -= 1
        if (startedActivityCount > 0) return
        if (activity.isChangingConfigurations) return
        foreground.set(false)
        invalidateIncognitoData()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}

    override fun onActivityDestroyed(activity: Activity) {
        if (externalScreens.removeAll { it.first === activity } && !activity.isChangingConfigurations) {
            invalidateIncognitoData()
        }
    }

    companion object {
        lateinit var instance: SoAIApplication
            private set
    }
}
