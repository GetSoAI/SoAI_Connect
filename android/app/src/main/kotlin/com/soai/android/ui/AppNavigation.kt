// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.google.android.material.appbar.MaterialToolbar
import com.soai.android.R
import com.soai.android.web.ExternalNavigation

internal object AppNavigation {
    fun handleMenu(activity: Activity, item: MenuItem, openSettings: (Intent) -> Unit = activity::startActivity): Boolean {
        when (item.itemId) {
            R.id.menu_settings -> openSettings(Intent(activity, SettingsActivity::class.java))
            R.id.menu_about -> activity.startActivity(Intent(activity, AboutActivity::class.java))
            else -> return false
        }
        return true
    }

    fun bindWebsite(activity: AppCompatActivity, link: View, onFailure: () -> Unit) {
        link.setOnClickListener {
            ExternalNavigation.openInExternalApp(activity, activity.getString(R.string.website_url), onFailure)
        }
    }

    fun bindUpNavigation(activity: AppCompatActivity, toolbar: MaterialToolbar) {
        activity.setSupportActionBar(toolbar)
        activity.supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { activity.finish() }
    }

    fun openAppDetails(activity: Activity, onFailure: (Int) -> Unit) {
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri()))
        } catch (_: ActivityNotFoundException) {
            onFailure(R.string.error_opening_link)
        } catch (_: SecurityException) {
            onFailure(R.string.permission_denied)
        }
    }

    fun openConnectionAndClearTask(activity: Activity) {
        openAndClearTask(activity, ConnectionActivity::class.java)
    }

    fun openMainAndClearTask(activity: Activity) {
        openAndClearTask(activity, MainActivity::class.java)
    }

    fun openMainAndFinish(activity: Activity) {
        activity.startActivity(Intent(activity, MainActivity::class.java))
        activity.finish()
    }

    private fun openAndClearTask(activity: Activity, destination: Class<out Activity>) {
        val intent = Intent(activity, destination).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        activity.startActivity(intent)
        activity.finish()
    }
}
