// Retained Settings account operations for ui/SettingsSessionViewModel.kt.
// SPDX-License-Identifier: MIT

package com.soai.android.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.soai.android.network.SessionActionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

internal class SettingsSessionViewModel : ViewModel {
    constructor() : super()
    internal constructor(scope: CoroutineScope) : super(scope)

    class Operation(
        val label: String?,
        val current: () -> Boolean,
        val result: Deferred<SessionActionResult>
    )

    private var failed: Operation? = null

    fun requiresReconciliation(label: String?): Boolean {
        val previous = failed ?: return false
        return previous.label == label && previous.current()
    }

    var pending: Operation? = null
        private set

    fun submit(
        label: String?,
        current: () -> Boolean,
        execute: suspend () -> SessionActionResult
    ): Operation? {
        if (pending != null || !current()) return null
        return Operation(label, current, viewModelScope.async { execute() }).also { pending = it }
    }

    fun consume(operation: Operation, result: SessionActionResult): Boolean {
        if (pending !== operation || !operation.result.isCompleted) return false
        pending = null
        val current = operation.current()
        failed = operation.takeIf { current && result is SessionActionResult.Failure }
        return current
    }
}
