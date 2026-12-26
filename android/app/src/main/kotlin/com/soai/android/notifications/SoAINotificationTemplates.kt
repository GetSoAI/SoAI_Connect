// Server notification templates with an Android text for notifications/SoAINotificationTemplates.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.notifications

import com.soai.android.R

internal object SoAINotificationTemplates {
    private val templates: Map<String, SoAINotificationTemplate> = mapOf(
        "tool_approval_required_title" to template(R.string.notification_tool_approval_title),
        "tool_approval_required_message" to template(R.string.notification_tool_approval_message, "toolName"),
        "ask_user_required_title" to template(R.string.notification_ask_user_title),
        "ask_user_required_message" to template(R.string.notification_ask_user_message),
        "vault_secret_request_required_title" to template(R.string.notification_secret_request_title),
        "vault_secret_request_required_message" to template(R.string.notification_secret_request_message),
        "automation_completed_title" to template(R.string.notification_automation_completed_title),
        "automation_completed_message" to template(R.string.notification_automation_completed_message, "automationTitle"),
        "automation_completed_message_generic" to template(R.string.notification_automation_completed_message_generic),
        "automation_failed_title" to template(R.string.notification_automation_failed_title),
        "automation_failed_message" to template(R.string.notification_automation_failed_message, "automationTitle"),
        "automation_failed_message_generic" to template(R.string.notification_automation_failed_message_generic),
        "automation_failed_message_with_status" to template(R.string.notification_automation_failed_message_with_status, "automationTitle", "statusMessage"),
        "automation_failed_message_with_status_generic" to template(R.string.notification_automation_failed_message_with_status_generic, "statusMessage"),
        "mail_new_title" to template(R.string.notification_mail_new_title, "accountLabel"),
        "mail_new_message" to template(R.string.notification_mail_new_message, "from", "subject"),
        "mail_sync_failure_title" to template(R.string.notification_mail_sync_failure_title, "accountLabel"),
        "mail_sync_failure_message" to template(R.string.notification_mail_sync_failure_message, "reason"),
        "calendar_invite_update_title" to template(R.string.notification_calendar_invite_update_title, "accountLabel"),
        "calendar_invite_update_message" to template(R.string.notification_calendar_invite_update_message, "summary", "start"),
        "calendar_reminder_due_title" to template(R.string.notification_calendar_reminder_due_title, "accountLabel"),
        "calendar_reminder_due_message" to template(R.string.notification_calendar_reminder_due_message, "summary", "start"),
        "calendar_reminder_missed_title" to template(R.string.notification_calendar_reminder_missed_title, "accountLabel"),
        "calendar_reminder_missed_message" to template(R.string.notification_calendar_reminder_missed_message, "summary", "start"),
        "calendar_sync_failure_title" to template(R.string.notification_calendar_sync_failure_title, "accountLabel"),
        "calendar_sync_failure_message" to template(R.string.notification_calendar_sync_failure_message, "reason"),
        "openai_quota_exhausted_title" to template(R.string.notification_openai_quota_exhausted_title, "keyLabel"),
        "openai_quota_exhausted_message" to template(R.string.notification_openai_quota_exhausted_message, "keyLabel", "windowLabel"),
        "api_rate_limit_applied_title" to template(R.string.notification_api_rate_limit_applied_title, "scopeLabel"),
        "api_rate_limit_applied_message" to template(R.string.notification_api_rate_limit_applied_message, "scopeLabel", "failureCount"),
        "backup_operation_failed_title" to template(R.string.notification_backup_operation_failed_title, "operationLabel"),
        "backup_operation_failed_message" to template(R.string.notification_backup_operation_failed_message, "operationLabel", "failureCount"),
        "low_disk_space_title" to template(R.string.notification_low_disk_space_title, "operationLabel"),
        "low_disk_space_message" to template(R.string.notification_low_disk_space_message, "operationLabel", "deficit"),
        "messaging_account_degraded_title" to template(R.string.notification_messaging_account_degraded_title),
        "messaging_account_degraded_message" to template(R.string.notification_messaging_account_degraded_message, "providerLabel", "accountLabel"),
        "messaging_account_recovered_title" to template(R.string.notification_messaging_account_recovered_title),
        "messaging_account_recovered_message" to template(R.string.notification_messaging_account_recovered_message, "providerLabel", "accountLabel"),
        "plugin_circuit_breaker_tripped_title" to template(R.string.notification_plugin_circuit_breaker_tripped_title),
        "plugin_circuit_breaker_tripped_message" to template(R.string.notification_plugin_circuit_breaker_tripped_message, "pluginName"),
        "security_login_throttle_title" to template(R.string.notification_security_login_throttle_title),
        "security_login_throttle_message" to template(R.string.notification_security_login_throttle_message, "attemptCount", "windowMinutes"),
        "automation_completed_message_with_excerpt" to template(R.string.notification_automation_completed_message_with_excerpt, "automationTitle", "excerpt"),
        "automation_completed_message_with_excerpt_generic" to template(R.string.notification_automation_completed_message_with_excerpt_generic, "excerpt"),
        "gpu_temperature_title" to template(R.string.notification_gpu_temperature_title, "deviceLabel"),
        "gpu_temperature_message" to template(R.string.notification_gpu_temperature_message, "temperatureCelsius"),
        "knowledge_processing_title" to template(R.string.notification_knowledge_processing_title, "attachmentLabel"),
        "knowledge_processing_title_generic" to template(R.string.notification_knowledge_processing_title_generic),
        "knowledge_indexed_message" to template(R.string.notification_knowledge_indexed_message, "indexedCount"),
        "knowledge_partially_indexed_message" to template(R.string.notification_knowledge_partially_indexed_message, "indexedCount", "nonIndexedCount"),
        "knowledge_not_indexed_message" to template(R.string.notification_knowledge_not_indexed_message, "nonIndexedCount"),
        "model_discovery_title" to template(R.string.notification_model_discovery_title),
        "model_discovery_completed_message" to template(R.string.notification_model_discovery_completed_message, "newModelCount"),
        "model_discovery_partial_message" to template(R.string.notification_model_discovery_partial_message, "newModelCount", "scopeCount"),
        "model_discovery_failed_message" to template(R.string.notification_model_discovery_failed_message, "newModelCount", "reason"),
        "model_download_title" to template(R.string.notification_model_download_title, "modelLabel"),
        "model_download_title_generic" to template(R.string.notification_model_download_title_generic),
        "model_download_completed_message" to template(R.string.notification_model_download_completed_message),
        "model_download_discovery_deferred_message" to template(R.string.notification_model_download_discovery_deferred_message),
        "model_download_discovery_queued_message" to template(R.string.notification_model_download_discovery_queued_message),
        "model_download_failed_message" to template(R.string.notification_model_download_failed_message, "reason"),
        "model_download_failed_message_generic" to template(R.string.notification_model_download_failed_message_generic),
        "model_pool_title" to template(R.string.notification_model_pool_title, "poolLabel"),
        "model_pool_impaired_message" to template(R.string.notification_model_pool_impaired_message),
        "model_pool_recovered_message" to template(R.string.notification_model_pool_recovered_message),
        "openai_quota_approaching_title" to template(R.string.notification_openai_quota_approaching_title, "keyLabel"),
        "openai_quota_approaching_message" to template(R.string.notification_openai_quota_approaching_message, "windowName", "resetAtMs"),
        "people_title" to template(R.string.notification_people_title),
        "people_message" to template(R.string.notification_people_message),
        "plugin_backend_update_title" to template(R.string.notification_plugin_backend_update_title),
        "plugin_backend_update_message" to template(R.string.notification_plugin_backend_update_message, "pluginName"),
        "storage_headroom_title" to template(R.string.notification_storage_headroom_title, "storageLabel"),
        "storage_headroom_message" to template(R.string.notification_storage_headroom_message, "availableBytes", "toleranceBytes"),
        "studio_title" to template(R.string.notification_studio_title),
        "studio_completed_message" to template(R.string.notification_studio_completed_message),
        "studio_failed_message" to template(R.string.notification_studio_failed_message, "reason"),
        "studio_failed_message_generic" to template(R.string.notification_studio_failed_message_generic),
        "storage_space_low_title" to template(R.string.notification_storage_space_low_title, "storageLabel"),
        "storage_space_low_message" to template(R.string.notification_storage_space_low_message, "availableBytes", "totalBytes"),
        "gpu_startup_settings_disabled_title" to template(R.string.notification_gpu_startup_settings_disabled_title),
        "gpu_startup_settings_disabled_message" to template(R.string.notification_gpu_startup_settings_disabled_message),
        "mcp_server_unreachable_title" to template(R.string.notification_mcp_server_unreachable_title),
        "mcp_server_unreachable_message" to template(R.string.notification_mcp_server_unreachable_message, "serverLabels"),
        "backup_overdue_title" to template(R.string.notification_backup_overdue_title),
        "backup_overdue_message" to template(R.string.notification_backup_overdue_message, "lastSuccessAtMs"),
        "tls_certificate_expiring_title" to template(R.string.notification_tls_certificate_expiring_title),
        "tls_certificate_expiring_message" to template(R.string.notification_tls_certificate_expiring_message, "expiresAtMs"),
        "soai_update_available_title" to template(R.string.notification_soai_update_available_title),
        "soai_update_available_message" to template(R.string.notification_soai_update_available_message, "version"),
        "account_credentials_changed_title" to template(R.string.notification_account_credentials_changed_title),
        "account_credentials_changed_message" to template(R.string.notification_account_credentials_changed_message),
        "account_role_changed_title" to template(R.string.notification_account_role_changed_title),
        "account_administrator_granted_message" to template(R.string.notification_account_administrator_granted_message),
        "account_administrator_removed_message" to template(R.string.notification_account_administrator_removed_message)
    )

    val supported: Set<String> = templates.keys

    val negotiationValue: String = supported.joinToString(",")

    fun find(name: String?): SoAINotificationTemplate? = templates[name]

    private fun template(resource: Int, vararg paramNames: String) =
        SoAINotificationTemplate(resource, paramNames.asList())
}

internal data class SoAINotificationTemplate(val resource: Int, val paramNames: List<String>)
