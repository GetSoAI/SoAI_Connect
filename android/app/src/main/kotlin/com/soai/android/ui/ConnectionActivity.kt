// SPDX-License-Identifier: MIT

package com.soai.android.ui

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.transition.TransitionManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.transition.platform.MaterialFadeThrough
import com.google.android.material.color.MaterialColors
import com.soai.android.R
import com.soai.android.data.AppPreferences
import com.soai.android.databinding.ActivityConnectionBinding
import com.soai.android.network.DiscoveryException
import com.soai.android.network.DiscoveryFailureReason
import com.soai.android.network.DiscoveryInputParser
import com.soai.android.network.LocalNetworkAccess
import com.soai.android.network.ConnectPairingPayload
import com.soai.android.network.ConnectPairingPayloadParser
import com.soai.android.network.PairingScan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ConnectionActivity : AppCompatActivity() {

    private val localNetworkPermission = LocalNetworkPermission(this)
    private var accessCheck: Job? = null
    private lateinit var binding: ActivityConnectionBinding
    private lateinit var prefs: AppPreferences
    private val connectionScreenRenderer by lazy { ConnectionScreenRenderer(this, binding) }
    private val connectionSetup by lazy { ViewModelProvider(this)[ConnectionSetupViewModel::class.java] }
    private val qrScanLauncher = ConnectionQrScanLauncher(this, ::applyScannedPairing, ::showScanError)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        localNetworkPermission.restoreState(savedInstanceState)

        prefs = AppPreferences.getInstance(this)

        if (prefs.hasConnectedServer()) {
            navigateToMain()
            return
        }

        binding = ActivityConnectionBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ContentWindowInsets.applyBottom(binding.contentContainer)

        setSupportActionBar(binding.toolbar)

        val pairing = savedInstanceState?.getString(STATE_PENDING_QR_PAIRING)?.let { uri ->
            (ConnectPairingPayloadParser.parse(uri) as? PairingScan.Valid)?.payload
        }
        connectionSetup.restore(savedInstanceState?.getString(STATE_INPUT).orEmpty(), pairing)
        binding.serverUrlInput.isSaveEnabled = false
        binding.serverUrlInput.setText(connectionSetup.setup.value.input)
        setupTextWatcher()
        setupActionButton()
        qrScanLauncher.bind(binding.serverUrlLayout)
        binding.serverUrlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            if (connectionSetup.setup.value.state.canCheck) {
                checkAddress()
            }
            true
        }
        AppNavigation.bindWebsite(this, binding.websiteLink) { showError(getString(R.string.error_opening_link)) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                connectionSetup.setup.collect { setup ->
                    connectionScreenRenderer.render(setup.state, setup.result, qrScanLauncher.isAvailable)
                    val error = setup.error
                    if (setup.instanceMismatch) {
                        showError(getString(R.string.qr_error_instance_mismatch), notify = false)
                    } else if (error != null) {
                        showError(DiscoveryResultPresentation.describeFailure(this@ConnectionActivity, error), notify = false)
                        if (!LocalNetworkAccess.permissionGranted(this@ConnectionActivity) &&
                            error.reason in setOf(DiscoveryFailureReason.NOT_FOUND,
                                DiscoveryFailureReason.NOT_REACHABLE)
                        ) {
                            localNetworkPermission.offerSettings(binding.root)
                        }
                    }
                    if (setup.autoConnect && connectionSetup.setup.value === setup) connect()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::binding.isInitialized) {
            val setup = connectionSetup.setup.value
            outState.putString(STATE_INPUT, setup.input)
            setup.pairing?.let { pairing -> outState.putString(STATE_PENDING_QR_PAIRING, pairing.pairingUri) }
        }
        localNetworkPermission.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    private fun setupTextWatcher() {
        binding.serverUrlInput.doAfterTextChanged { text ->
            connectionSetup.edit(text?.toString().orEmpty())
        }
    }

    private fun setupActionButton() {
        binding.actionButton.setOnClickListener {
            val state = connectionSetup.setup.value.state
            when {
                state.canCheck -> checkAddress()
                state == ConnectionState.VERIFIED -> connect()
            }
        }
    }

    private fun checkAddress() {
        if (connectionSetup.setup.value.input.isBlank()) {
            binding.serverUrlLayout.error = getString(R.string.error_empty_url)
        } else {
            binding.serverUrlLayout.error = null
            checkWithPermission()
        }
    }

    private fun applyScannedPairing(pairing: ConnectPairingPayload) {
        if (!::binding.isInitialized || connectionSetup.setup.value.state == ConnectionState.CHECKING) return
        accessCheck?.cancel()
        connectionSetup.scan(pairing)
        binding.serverUrlInput.setText(pairing.discoveryInput)
        binding.serverUrlInput.setSelection(binding.serverUrlInput.length())
        checkWithPermission()
    }

    private fun checkWithPermission() {
        if (accessCheck?.isActive == true) return
        val setup = connectionSetup.setup.value
        accessCheck = lifecycleScope.launch {
            val hostname = try {
                DiscoveryInputParser.parse(setup.input).hostname
            } catch (_: DiscoveryException) {
                ""
            }
            val blocked = hostname.isNotEmpty() && !LocalNetworkAccess.permissionGranted(this@ConnectionActivity) &&
                withContext(Dispatchers.IO) { LocalNetworkAccess.isLocalDestination(hostname) }
            if (connectionSetup.setup.value !== setup || isFinishing) return@launch
            val allowed = !blocked || localNetworkPermission.request()
            if (connectionSetup.setup.value !== setup || isFinishing) return@launch
            if (allowed) connectionSetup.check()
            else localNetworkPermission.showDenied(binding.root)
        }
    }

    private fun showScanError(message: String) {
        if (::binding.isInitialized) showError(message)
    }

    private fun connect() {
        val result = connectionSetup.takeVerified() ?: return
        prefs.saveConnectedServer(result.serverUrl, result.instanceId)
        navigateToMain()
    }

    private fun navigateToMain() {
        AppNavigation.openMainAndFinish(this)
    }

    private fun showError(message: String, notify: Boolean = true) {
        TransitionManager.beginDelayedTransition(binding.root, MaterialFadeThrough())
        binding.statusText.visibility = View.VISIBLE
        binding.statusText.text = message
        binding.statusText.setTextColor(MaterialColors.getColor(binding.statusText, android.R.attr.colorError))
        if (notify) Snackbar.make(binding.root, message, Snackbar.LENGTH_LONG).show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_common, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        AppNavigation.handleMenu(this, item) || super.onOptionsItemSelected(item)

    private companion object {
        const val STATE_PENDING_QR_PAIRING = "pending_qr_pairing"
        const val STATE_INPUT = "connection_input"
    }
}
