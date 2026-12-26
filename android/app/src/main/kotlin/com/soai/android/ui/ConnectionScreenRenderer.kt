// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.content.Context
import android.transition.TransitionManager
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.transition.platform.MaterialFadeThrough
import com.soai.android.R
import com.soai.android.databinding.ActivityConnectionBinding
import com.soai.android.network.DiscoveryResult

internal class ConnectionScreenRenderer(
    private val context: Context,
    private val binding: ActivityConnectionBinding
) {
    private var renderedState: ConnectionState? = null

    fun render(state: ConnectionState, discoveryResult: DiscoveryResult?, qrScannerAvailable: Boolean) {
        val hasText = !binding.serverUrlInput.text.isNullOrBlank()
        if (renderedState != state || hasText == binding.infoContainer.isVisible) {
            TransitionManager.endTransitions(binding.root)
            TransitionManager.beginDelayedTransition(binding.root, MaterialFadeThrough())
            renderedState = state
        }
        val checking = state == ConnectionState.CHECKING
        binding.infoContainer.isVisible = !hasText
        binding.serverUrlLayout.isEndIconVisible = !checking && qrScannerAvailable
        binding.serverUrlInput.isEnabled = !checking
        binding.progressBar.isVisible = checking
        val button = binding.actionButton
        button.contentDescription = if (checking) context.getString(R.string.checking) else null
        button.isVisible = state != ConnectionState.IDLE
        if (state != ConnectionState.IDLE) {
            button.isEnabled = !checking
            button.text = state.label?.let(context::getString)
            state.tint?.let { color -> button.backgroundTintList = ContextCompat.getColorStateList(context, color) }
        }
        when (state) {
            ConnectionState.IDLE, ConnectionState.READY, ConnectionState.CHECKING -> binding.statusText.isVisible = false
            ConnectionState.ERROR -> Unit
            ConnectionState.VERIFIED -> discoveryResult?.let { result ->
                val status = DiscoveryResultPresentation.describeVerified(context, result)
                binding.statusText.isVisible = true
                binding.statusText.text = status.text
                binding.statusText.setTextColor(ContextCompat.getColor(context, status.colorRes))
            }
        }
    }
}

internal enum class ConnectionState(@param:StringRes val label: Int?, @param:ColorRes val tint: Int?) {
    IDLE(null, null),
    READY(R.string.check_button, R.color.blue_500),
    CHECKING(null, null),
    VERIFIED(R.string.connect_button, R.color.green_500),
    ERROR(R.string.retry_button, R.color.blue_500);

    val canCheck: Boolean get() = this == READY || this == ERROR
}
