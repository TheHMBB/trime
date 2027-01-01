/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings.schema

import android.view.View
import androidx.lifecycle.viewModelScope
import com.osfans.trime.R
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.ui.common.OnItemChangedListener
import com.osfans.trime.ui.main.settings.ProgressFragment
import com.osfans.trime.util.NaiveDustman
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.time.Duration.Companion.minutes

class SchemaListFragment :
    ProgressFragment(),
    OnItemChangedListener<SchemaItem> {
    private lateinit var ui: SchemaListUi

    private val dustman = NaiveDustman<SchemaItem>()

    override val loadingTextRes: Int = R.string.schema_loading_deploying

    override suspend fun initialize(): View {
        // During a first deployment (dictionary compilation can take
        // minutes) the schema list reads empty. Subscribe before reading
        // so the terminal deploy message cannot slip past, then wait it
        // out and re-read instead of leaving a blank page behind.
        val (available, enabled) = coroutineScope {
            val deployFinished = async {
                rime.run { messageFlow }.first {
                    it is RimeMessage.DeployMessage &&
                        it.data != RimeMessage.DeployMessage.State.Start
                }
            }
            var available = rime.runOnReady { availableSchemata().toSet() }
            var enabled = rime.runOnReady { enabledSchemata().map { it.id } }
            if (available.isEmpty() && rime.run { isDeploying }) {
                Timber.i("Schema list empty while deploying; waiting for deployment")
                withTimeoutOrNull(5.minutes) { deployFinished.await() }
                available = rime.runOnReady { availableSchemata().toSet() }
                enabled = rime.runOnReady { enabledSchemata().map { it.id } }
            } else {
                deployFinished.cancel()
            }
            available to enabled
        }
        val entries = available.filter { enabled.contains(it.id) }
        ui =
            SchemaListUi(
                requireContext(),
                initialEntries = entries,
                contentSource = { (available - adapter.items.toSet()).toTypedArray() },
            )
        resetDustman()
        ui.adapter.setViewModel(viewModel)
        ui.adapter.addOnItemChangedListener(this)
        viewModel.enableToolbarEditButton(enabled.isNotEmpty()) {
            ui.adapter.enterMultiSelect(requireActivity().onBackPressedDispatcher)
        }
        return ui.root
    }

    override fun onStart() {
        super.onStart()
        if (::ui.isInitialized) {
            viewModel.enableToolbarEditButton(ui.adapter.items.isNotEmpty()) {
                ui.adapter.enterMultiSelect(requireActivity().onBackPressedDispatcher)
            }
        }
    }

    override fun onStop() {
        persistSchemaList()
        if (::ui.isInitialized) {
            ui.adapter.exitMultiSelect()
        }
        viewModel.disableToolbarEditButton()
        super.onStop()
    }

    override fun onDestroy() {
        if (::ui.isInitialized) {
            ui.adapter.removeItemChangedListener()
        }
        super.onDestroy()
    }

    override fun onItemAdded(
        idx: Int,
        item: SchemaItem,
    ) {
        dustman.addOrUpdate(item.toString(), item)
    }

    override fun onItemRemoved(
        idx: Int,
        item: SchemaItem,
    ) {
        dustman.remove(item.toString())
    }

    override fun onItemAddedBatch(items: List<SchemaItem>) {
        items.forEach { dustman.addOrUpdate(it.toString(), it) }
    }

    override fun onItemRemovedBatch(items: List<SchemaItem>) {
        items.forEach { dustman.remove(it.toString()) }
    }

    private fun persistSchemaList() {
        if (!dustman.dirty) return
        val schemaIds = ui.adapter.items.map { it.id }.toTypedArray()
        resetDustman()
        Timber.d("Persisting schema list: ${schemaIds.joinToString()}")
        viewModel.viewModelScope.launch {
            viewModel.rime.runOnReady {
                setEnabledSchemata(schemaIds)
                deploy()
                UserDataManager.sync()
            }
        }
    }

    private fun resetDustman() {
        dustman.reset(ui.adapter.items.associateBy { it.toString() })
    }
}
