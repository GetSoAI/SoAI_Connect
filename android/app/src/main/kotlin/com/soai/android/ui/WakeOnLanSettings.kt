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

    private data class Fields(val mac: String?, val broadcast: String?, val port: Int)

    private fun fields(sending: Boolean): Fields? {
        val mac = binding.wolMacInput.text?.toString()?.trim()?.ifBlank { null }
        val broadcast = binding.wolBroadcastInput.text?.toString()?.trim()?.ifBlank { null }
        return try {
            if (sending || mac != null) WakeOnLanSender.parseMacAddress(mac.orEmpty())
            val port = parsePort(binding.wolPortInput.text?.toString()) ?: throw WakeOnLanException(WakeOnLanField.PORT)
            WakeOnLanSender.validateBroadcastAddress(broadcast)
            Fields(mac, broadcast, port)
        } catch (exception: WakeOnLanException) {
            if (sending) showFieldError(exception.field)
            null
        }
    }

    fun persist() {
        val current = fields(false) ?: return
        prefs.saveWakeOnLan(current.mac, current.broadcast, current.port)
    }

    private fun send() {
        binding.wolMacLayout.error = null
        binding.wolPortLayout.error = null
        binding.wolBroadcastLayout.error = null
        val requested = fields(true) ?: return
        val mac = requested.mac ?: return
        binding.wolWakeButton.isEnabled = false
        activity.lifecycleScope.launch {
            try {
                if (!localNetworkPermission.request()) {
                    localNetworkPermission.showDenied(binding.root)
                    return@launch
                }
                if (activity.isFinishing || requested != fields(false)) return@launch
                withContext(Dispatchers.IO) {
                    WakeOnLanSender.sendWakeSignal(mac, requested.broadcast, requested.port)
                }
                if (requested == fields(false)) prefs.saveWakeOnLan(mac, requested.broadcast, requested.port)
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
