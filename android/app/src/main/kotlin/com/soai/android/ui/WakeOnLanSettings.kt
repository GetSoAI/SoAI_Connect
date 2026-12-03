// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.util.Log
import androidx.lifecycle.lifecycleScope
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivitySettingsBinding
import com.soai.android.network.WakeOnLanDeliveryException
import com.soai.android.network.WakeOnLanException
import com.soai.android.network.WakeOnLanField
import com.soai.android.network.WakeOnLanSender
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class WakeOnLanSettings(
    private val activity: SettingsActivity,
    private val binding: ActivitySettingsBinding,
    private val prefs: AppPreferences,
    private val localNetworkPermission: LocalNetworkPermission,
    private val showMessage: (String) -> Unit
) {
    fun initialize() {
        binding.wolMacInput.setText(prefs.wolMac.orEmpty())
        binding.wolBroadcastInput.setText(prefs.wolBroadcastAddress.orEmpty())
        binding.wolPortInput.setText(String.format(Locale.ROOT, "%d", prefs.wolPort))
        binding.wolWakeButton.setOnClickListener { send() }
    }

    fun persist() {
        val mac = binding.wolMacInput.text?.toString()?.trim()?.ifBlank { null }
        val port = parsePort(binding.wolPortInput.text?.toString()) ?: return
        if (mac != null) {
            try {
                WakeOnLanSender.parseMacAddress(mac)
            } catch (_: WakeOnLanException) {
                return
            }
        }
        val broadcast = binding.wolBroadcastInput.text?.toString()?.trim()?.ifBlank { null }
        try {
            WakeOnLanSender.validateBroadcastAddress(broadcast)
        } catch (_: WakeOnLanException) {
            return
        }
        prefs.saveWakeOnLan(mac, broadcast, port)
    }

    private fun send() {
        binding.wolMacLayout.error = null
        binding.wolPortLayout.error = null
        binding.wolBroadcastLayout.error = null
        val macAddress = binding.wolMacInput.text?.toString()?.trim().orEmpty()
        if (macAddress.isBlank()) {
            binding.wolMacLayout.error = activity.getString(R.string.wol_error_invalid_mac)
            return
        }
        val port = parsePort(binding.wolPortInput.text?.toString())
        if (port == null) {
            binding.wolPortLayout.error = activity.getString(R.string.wol_error_invalid_port)
            return
        }
        try {
            WakeOnLanSender.parseMacAddress(macAddress)
        } catch (exception: WakeOnLanException) {
            showFieldError(exception.field)
            return
        }
        val broadcastAddress = binding.wolBroadcastInput.text?.toString()?.trim()?.ifBlank { null }
        try {
            WakeOnLanSender.validateBroadcastAddress(broadcastAddress)
        } catch (exception: WakeOnLanException) {
            showFieldError(exception.field)
            return
        }
        binding.wolWakeButton.isEnabled = false
        activity.lifecycleScope.launch {
            try {
                if (!localNetworkPermission.request()) {
                    localNetworkPermission.showDenied(binding.root)
                    return@launch
                }
                if (activity.isFinishing || macAddress != binding.wolMacInput.text?.toString()?.trim().orEmpty() ||
                    broadcastAddress != binding.wolBroadcastInput.text?.toString()?.trim()?.ifBlank { null } ||
                    port != parsePort(binding.wolPortInput.text?.toString())
                ) return@launch
                withContext(Dispatchers.IO) {
                    WakeOnLanSender.sendWakeSignal(macAddress, broadcastAddress, port)
                }
                prefs.saveWakeOnLan(macAddress, broadcastAddress, port)
                showMessage(activity.getString(R.string.wol_success))
            } catch (exception: WakeOnLanException) {
                showFieldError(exception.field)
            } catch (exception: WakeOnLanDeliveryException) {
                Log.w(TAG, "Wake-on-LAN delivery failed", exception)
                showWakeFailure(R.string.wol_error_unexpected)
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                Log.e(TAG, "Unexpected Wake-on-LAN failure", exception)
                showWakeFailure(R.string.wol_error_unexpected)
            } finally {
                binding.wolWakeButton.isEnabled = true
            }
        }
    }

    private fun showFieldError(field: WakeOnLanField) {
        when (field) {
            WakeOnLanField.MAC -> binding.wolMacLayout.error =
                activity.getString(R.string.wol_error_invalid_mac)
            WakeOnLanField.PORT -> binding.wolPortLayout.error =
                activity.getString(R.string.wol_error_invalid_port)
            WakeOnLanField.BROADCAST -> binding.wolBroadcastLayout.error = activity.getString(R.string.wol_error_invalid_broadcast)
        }
    }

    private fun showWakeFailure(causeRes: Int) {
        showMessage(activity.getString(R.string.wol_error_failed, activity.getString(causeRes)))
    }

    private fun parsePort(text: String?): Int? {
        val value = text?.trim().orEmpty()
        if (value.isBlank()) return prefs.wolPort
        return value.toIntOrNull()?.takeIf { port -> port in 1..65535 }
    }

    private companion object {
        const val TAG = "WakeOnLanSettings"
    }
}
