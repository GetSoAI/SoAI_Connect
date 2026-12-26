// Localized notification titles, messages and routes for notifications/SoAINotificationTextResolver.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import android.content.Context
import com.soai.android.R

object SoAINotificationTextResolver {

    fun resolveDisplay(context: Context, record: SoAINotificationRecord): SoAINotificationDisplay {
        val title = resolve(context, record.title, R.string.notification_generic_title)
        val message = resolve(context, record.message, R.string.notification_generic_message)
        return SoAINotificationDisplay(record.id, title, message, record.type)
    }

    private fun resolve(context: Context, value: SoAINotificationText, fallbackResource: Int): String {
        value.text?.let { return it }
        val params = SoAINotificationValueFormatter.format(context, value.params)
        val text = params?.let { formatted -> templateText(value.template, formatted) }
            ?: return context.getString(fallbackResource)
        return if (text.args.isEmpty()) {
            context.getString(text.resource)
        } else {
            context.getString(text.resource, *text.args.toTypedArray())
        }
    }

    internal fun templateText(template: String?, params: Map<String, String>): SoAINotificationTemplateText? {
        val definition = SoAINotificationTemplates.find(template) ?: return null
        return SoAINotificationTemplateText(
            definition.resource,
            definition.paramNames.map { name -> params[name] ?: return null }
        )
    }
}

internal data class SoAINotificationTemplateText(
    val resource: Int,
    val args: List<String>
)
