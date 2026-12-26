// Locale-aware notification quantities and dates for notifications/SoAINotificationValueFormatter.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.content.Context
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateUtils
import android.text.format.Formatter
import com.soai.android.R
import java.text.NumberFormat

internal object SoAINotificationValueFormatter {
    private val quantityNames = setOf("indexedCount", "nonIndexedCount", "newModelCount", "scopeCount")

    fun format(context: Context, params: Map<String, String>): Map<String, String>? {
        return params.mapValues { (name, value) ->
            when (name) {
                "temperatureCelsius" -> temperature(context, value)
                "availableBytes", "toleranceBytes", "totalBytes" -> nonNegative(value)?.let { bytes ->
                    Formatter.formatShortFileSize(context, bytes)
                }
                "resetAtMs", "lastSuccessAtMs", "expiresAtMs" -> nonNegative(value)?.let { milliseconds ->
                    DateUtils.formatDateTime(context, milliseconds, DATE_AND_TIME)
                }
                "windowName" -> quotaWindow(value)?.let(context::getString)
                in quantityNames -> nonNegative(value)?.let { quantity ->
                    NumberFormat.getIntegerInstance(context.resources.configuration.locales[0]).format(quantity)
                }
                else -> value
            } ?: return null
        }
    }

    internal fun nonNegative(value: String): Long? = value.toLongOrNull()?.takeIf { quantity -> quantity >= 0L }

    internal fun quotaWindow(name: String): Int? {
        return when (name) {
            "hourly" -> R.string.notification_quota_window_hourly
            "daily" -> R.string.notification_quota_window_daily
            "weekly" -> R.string.notification_quota_window_weekly
            "monthly" -> R.string.notification_quota_window_monthly
            else -> null
        }
    }

    private fun temperature(context: Context, value: String): String? {
        val degrees = value.toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null
        return MeasureFormat.getInstance(context.resources.configuration.locales[0], MeasureFormat.FormatWidth.SHORT)
            .format(Measure(degrees, MeasureUnit.CELSIUS))
    }

    private const val DATE_AND_TIME = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME
}
