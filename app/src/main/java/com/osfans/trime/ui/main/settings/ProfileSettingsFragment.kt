/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.osfans.trime.R
import com.osfans.trime.core.data.DataManager
import com.osfans.trime.core.data.DataStorageMode
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.daemon.RimeDaemon
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.prefs.PreferenceDelegate
import com.osfans.trime.ui.common.PaddingPreferenceFragment
import com.osfans.trime.ui.common.withLoadingDialog
import com.osfans.trime.ui.main.MainViewModel
import com.osfans.trime.ui.main.NavigationRoute
import com.osfans.trime.util.ResourceUtils
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.addPreference
import com.osfans.trime.util.buildDocumentsProviderIntent
import com.osfans.trime.util.customFormatTimeInDefault
import com.osfans.trime.util.navigateWithAnim
import com.osfans.trime.util.toast
import com.osfans.trime.worker.WubiDictUpdateWork
import io.github.whiredplanck.storageaccess.StorageAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProfileSettingsFragment : PaddingPreferenceFragment() {
    private val viewModel: MainViewModel by activityViewModels()
    private val prefs = AppPrefs.defaultInstance().profile
    private var dataStorageMode by prefs.dataStorageMode
    private val externalRimeDir by prefs.externalRimeTreeUri
    private val backgroundSyncEnable = prefs.periodicBackgroundSync
    private val lastSyncTime by prefs.lastBackgroundSyncTime
    private val lastSyncStatus by prefs.lastBackgroundSyncStatus
    private val wubiDictAutoUpdateEnable = prefs.wubiDictAutoUpdate
    private val lastWubiDictUpdateTime by prefs.lastWubiDictUpdateTime
    private val lastWubiDictUpdateStatus by prefs.lastWubiDictUpdateStatus
    private val lastWubiDictUpdateSummary by prefs.lastWubiDictUpdateSummary

    /** Set while the picker runs as part of switching the storage mode to external sync. */
    private var pendingExternalSyncSetup = false

    /**
     * The dictionary-address row, kept so its summary can refresh
     * the moment addresses are added/removed in the dialog instead
     * of waiting for the settings page to be rebuilt.
     */
    private var customDictUrlPreference: Preference? = null

    /** Same live-refresh treatment for the auto-update switch row. */
    private var dictAutoUpdatePreference: SwitchPreferenceCompat? = null

    /**
     * "Also update built-in dictionaries" switch; only shown
     * while a custom address is enabled, because that is the
     * only setup where turning the preset off still leaves
     * something updating.
     */
    private var presetDictUpdatePreference: SwitchPreferenceCompat? = null

    private fun customDictUrlSummaryText(): String {
        val count = com.osfans.trime.worker.CustomDictUrls
            .load(prefs).count { it.enabled }
        if (count > 0) {
            return if (prefs.presetDictUpdate.getValue()) {
                getString(R.string.custom_dict_url_count_summary, count)
            } else {
                getString(R.string.custom_dict_url_count_preset_off_summary, count)
            }
        }
        // Name only the groups that would actually update, from
        // the same scope decision the update itself makes.
        val scope = com.osfans.trime.worker.WubiDictUpdateWork.presetScope(
            com.osfans.trime.core.data.UserDataManager.userDataDir,
            emptySet(),
        )
        return getString(
            when {
                scope.wubi && scope.pinyin ->
                    R.string.custom_dict_url_preset_summary

                scope.wubi -> R.string.custom_dict_url_preset_summary_wubi

                scope.pinyin -> R.string.custom_dict_url_preset_summary_pinyin

                else -> R.string.custom_dict_url_preset_summary_none
            },
        )
    }

    private fun refreshCustomDictUrlSummary() {
        customDictUrlPreference?.summary = customDictUrlSummaryText()
        dictAutoUpdatePreference?.summary = dictAutoUpdateSummaryText()
        presetDictUpdatePreference?.isVisible =
            com.osfans.trime.worker.CustomDictUrls.load(prefs).any { it.enabled }
    }

    private fun dictAutoUpdateSummaryText(): String = if (wubiDictAutoUpdateEnable.getValue() && lastWubiDictUpdateTime != 0L) {
        getString(
            R.string.wubi_dict_auto_update_status,
            customFormatTimeInDefault("yyyy-MM-dd HH:mm", lastWubiDictUpdateTime),
            lastDictUpdateStatusText(),
        )
    } else {
        getString(R.string.wubi_dict_auto_update_summary)
    }

    /**
     * Per-source form of the last run ("built-in failed, custom
     * updated"), falling back to plain success/failure for runs
     * recorded before summaries existed.
     */
    private fun lastDictUpdateStatusText(): String {
        val summary = WubiDictUpdateWork.decodeSummary(lastWubiDictUpdateSummary)
            ?: return getString(
                if (lastWubiDictUpdateStatus) R.string.success else R.string.failure,
            )
        val lines = mutableListOf<String>()
        // Only report sources that still exist in the current
        // setup: a custom part left over from addresses the user
        // has since deleted (or a preset part after its scheme
        // was disabled) would describe a run against a setup
        // that is no longer there.
        val scope = WubiDictUpdateWork.presetScope(
            com.osfans.trime.core.data.UserDataManager.userDataDir,
            emptySet(),
        )
        val customEnabled = com.osfans.trime.worker.CustomDictUrls
            .load(prefs).any { it.enabled }
        if ((scope.wubi || scope.pinyin) && summary.preset != null &&
            (prefs.presetDictUpdate.getValue() || !customEnabled)
        ) {
            lines += getString(
                R.string.wubi_dict_summary_preset_line,
                getString(
                    when (summary.preset) {
                        WubiDictUpdateWork.Outcome.UPDATED ->
                            R.string.wubi_dict_summary_preset_updated

                        WubiDictUpdateWork.Outcome.UP_TO_DATE ->
                            R.string.wubi_dict_summary_preset_up_to_date

                        WubiDictUpdateWork.Outcome.NOT_INSTALLED ->
                            R.string.wubi_dict_summary_preset_not_installed

                        WubiDictUpdateWork.Outcome.FAILED ->
                            R.string.wubi_dict_summary_preset_failed

                        null -> R.string.wubi_dict_summary_preset_up_to_date
                    },
                ),
            )
        }
        val customEntries = com.osfans.trime.worker.CustomDictUrls
            .load(prefs).filter { it.enabled }
        if (customEntries.isNotEmpty() && summary.custom != null) {
            // Successes are a count; failures are named, because
            // those are the rows the user has to fix. Names come
            // from the current rows, so deleted rows vanish.
            val recorded = customEntries.filter { it.lastOutcome.isNotEmpty() }
            if (recorded.isEmpty()) {
                lines += getString(
                    R.string.wubi_dict_summary_custom_line,
                    getString(
                        when (WubiDictUpdateWork.customShort(summary.custom)) {
                            WubiDictUpdateWork.CustomShort.UPDATED ->
                                R.string.wubi_dict_summary_custom_updated

                            WubiDictUpdateWork.CustomShort.UP_TO_DATE ->
                                R.string.wubi_dict_summary_custom_up_to_date

                            WubiDictUpdateWork.CustomShort.FAILED ->
                                R.string.wubi_dict_summary_custom_failed

                            WubiDictUpdateWork.CustomShort.PARTIAL_FAILED ->
                                R.string.wubi_dict_summary_custom_partial_failed

                            WubiDictUpdateWork.CustomShort.DEFERRED ->
                                R.string.wubi_dict_summary_custom_deferred
                        },
                    ),
                )
            } else {
                val parts = mutableListOf<String>()
                val normal = recorded.count {
                    it.lastOutcome == "updated" || it.lastOutcome == "up_to_date"
                }
                if (normal > 0) {
                    parts += getString(R.string.wubi_dict_summary_custom_normal, normal)
                }
                val failedNames = recorded
                    .filter { it.lastOutcome == "failed" }
                    .map { it.displayName }
                if (failedNames.isNotEmpty()) {
                    parts += getString(
                        R.string.wubi_dict_summary_custom_failed_names,
                        failedNames.size,
                        failedNames.joinToString(
                            getString(R.string.wubi_dict_summary_name_separator),
                        ),
                    )
                }
                val deferred = recorded.count { it.lastOutcome == "deferred" }
                if (deferred > 0) {
                    parts += getString(
                        R.string.wubi_dict_summary_custom_deferred_count,
                        deferred,
                    )
                }
                if (parts.isNotEmpty()) {
                    lines += getString(
                        R.string.wubi_dict_summary_custom_line,
                        parts.joinToString(
                            getString(R.string.wubi_dict_summary_separator),
                        ),
                    )
                }
            }
        }
        if (summary.deployFailed) {
            lines += getString(R.string.wubi_dict_summary_deploy_failed)
        }
        if (lines.isEmpty()) {
            return getString(
                if (lastWubiDictUpdateStatus) R.string.success else R.string.failure,
            )
        }
        return lines.joinToString("\n")
    }

    private val onBackgroundSyncEnable = PreferenceDelegate.OnChangeListener<Boolean> { _, v ->
        editSyncIntervalPreference.isEnabled = v
    }

    private val onSyncIntervalChange =
        PreferenceDelegate.OnChangeListener<Int> { _, _ ->
            if (backgroundSyncEnable.getValue()) {
                viewModel.restartBackgroundSyncWork.value = true
            }
        }

    private val onDataPathChange = PreferenceDelegate.OnChangeListener<String> { _, _ ->
        updateDataPathSummary()
    }

    private val onStorageModeChange =
        PreferenceDelegate.OnChangeListener<DataStorageMode> { _, _ ->
            updateStorageModeUi()
        }

    // A check finishing (manual or periodic) rewrites these; the
    // summary must follow without leaving the page. The write may
    // come from the worker thread, so hop to the main thread.
    private val onDictUpdateRecorded =
        PreferenceDelegate.OnChangeListener<Any> { _, _ ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                refreshCustomDictUrlSummary()
            }
        }

    private lateinit var dataStorageModePreference: ListPreference
    private lateinit var dataPathPreference: Preference

    private lateinit var editSyncIntervalPreference: EditTextIntPreference

    private val storageAccess = StorageAccess(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs.periodicBackgroundSync.registerOnChangeListener(onBackgroundSyncEnable)
        prefs.periodicBackgroundSyncInterval.registerOnChangeListener(onSyncIntervalChange)
        prefs.externalRimeTreeUri.registerOnChangeListener(onDataPathChange)
        prefs.dataStorageMode.registerOnChangeListener(onStorageModeChange)
        prefs.lastWubiDictUpdateSummary.registerOnChangeListener(onDictUpdateRecorded)
        prefs.lastWubiDictUpdateTime.registerOnChangeListener(onDictUpdateRecorded)
    }

    private fun provideDataPathSummary(): String? {
        if (externalRimeDir.isEmpty()) return null
        val dirUri = Uri.parse(externalRimeDir)
        val docId = DocumentsContract.getTreeDocumentId(dirUri)
        return if (docId.contains(':')) {
            val (volume, rel) = docId.split(':', limit = 2)
            when (volume) {
                "raw" -> rel
                "primary" -> "/$rel"
                else -> "/storage/$volume/$rel"
            }
        } else {
            docId
        }.removePrefix("/storage/emulated/0")
    }

    private fun updateDataPathSummary() {
        dataPathPreference.summary = provideDataPathSummary()
    }

    private fun updateStorageModeUi() {
        dataStorageModePreference.value = dataStorageMode.name
        dataPathPreference.isEnabled = dataStorageMode == DataStorageMode.EXTERNAL_SYNC
    }

    private fun pickDataPath() {
        lifecycleScope.launch {
            val picked = storageAccess.pickDirectory()
            if (picked == null) {
                // Cancelling the picker never nags: the current folder stays as it is, and a
                // storage mode switch the user did not finish setting up is undone silently.
                if (pendingExternalSyncSetup) {
                    pendingExternalSyncSetup = false
                    cancelExternalSyncSetup()
                }
                return@launch
            }
            val ctx = requireContext()
            val externalSyncSetup = pendingExternalSyncSetup
            pendingExternalSyncSetup = false
            lifecycleScope.launch {
                withLoadingDialog(ctx) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            UserDataManager.persistTreeUri(picked.uri)
                            // Rime may have refused to start before this grant existed.
                            check(RimeDaemon.ensureRimeStarted()) {
                                "Rime is not running and cannot be started yet"
                            }
                            viewModel.rime.runOnReady { deploy() }
                        }
                    }.onSuccess {
                        updateDataPathSummary()
                        ctx.toast(R.string.setup__data_path_imported)
                    }.onFailure {
                        if (externalSyncSetup) {
                            fallbackToAppStorage()
                        } else {
                            // Keep the picked folder: it stays the user's choice, and a folder
                            // that keeps failing makes the deploy path fall back on its own.
                            updateDataPathSummary()
                            ctx.toast(R.string.setup__data_path_import_failed)
                        }
                    }
                }
            }
        }
    }

    private fun promptSelectAnotherDirectory() {
        AlertDialog
            .Builder(requireContext())
            .setMessage(R.string.select_another_directory_to_sync)
            .setPositiveButton(R.string.select_another_directory) { _, _ ->
                // The current folder stays in place until the user picks another one.
                pickDataPath()
            }.setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun promptExternalSyncFolderSelection() {
        val ctx = requireContext()
        AlertDialog
            .Builder(ctx)
            .setMessage(R.string.external_sync_select_folder_message)
            .setPositiveButton(R.string.setup__select_data_path) { _, _ ->
                pendingExternalSyncSetup = true
                pickDataPath()
            }.setNegativeButton(android.R.string.cancel) { _, _ ->
                cancelExternalSyncSetup()
            }.setOnCancelListener {
                cancelExternalSyncSetup()
            }.show()
    }

    /** Falls back to app-specific storage when the user gives up on choosing a folder. */
    private fun cancelExternalSyncSetup() {
        prefs.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        updateStorageModeUi()
    }

    private fun fallbackToAppStorage() {
        prefs.dataStorageMode.setValue(DataStorageMode.APP_STORAGE)
        updateStorageModeUi()
        updateDataPathSummary()
        AlertDialog
            .Builder(requireContext())
            .setMessage(R.string.external_sync_fallback_app_storage)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addCategory(R.string.storage) {
                isIconSpaceReserved = false
                val storageModes = DataStorageMode.entries
                addPreference(
                    ListPreference(ctx).apply {
                        dataStorageModePreference = this
                        key = AppPrefs.Profile.DATA_STORAGE_MODE
                        isIconSpaceReserved = false
                        setTitle(R.string.data_storage_mode)
                        entries = storageModes.map { getString(it.stringRes) }.toTypedArray()
                        entryValues = storageModes.map { it.name }.toTypedArray()
                        value = dataStorageMode.name
                        summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                        setOnPreferenceChangeListener { _, newValue ->
                            val oldMode = prefs.dataStorageMode.getValue()
                            val mode =
                                DataStorageMode.valueOf(newValue as String)
                            prefs.dataStorageMode.setValue(mode)
                            if (
                                oldMode == DataStorageMode.APP_STORAGE &&
                                mode == DataStorageMode.EXTERNAL_SYNC &&
                                !UserDataManager.hasExternalAccess()
                            ) {
                                promptExternalSyncFolderSelection()
                            } else if (
                                oldMode == DataStorageMode.EXTERNAL_SYNC &&
                                mode == DataStorageMode.APP_STORAGE
                            ) {
                                // The picked folder and its grant are kept, so switching back to
                                // external sync does not ask the user to pick it again.
                                updateDataPathSummary()
                            }
                            true
                        }
                    },
                )
                addPreference(
                    Preference(ctx).apply {
                        dataPathPreference = this
                        key = AppPrefs.Profile.EXTERNAL_RIME_TREE_URI
                        isIconSpaceReserved = false
                        setTitle(R.string.user_data_dir)
                        summary = provideDataPathSummary()
                        setOnPreferenceClickListener {
                            promptSelectAnotherDirectory()
                            true
                        }
                    },
                )
            }
            addCategory(R.string.synchronization) {
                isIconSpaceReserved = false
                addPreference(R.string.sync_user_data_immediately) {
                    lifecycleScope.launch {
                        withLoadingDialog(ctx) {
                            runCatching {
                                viewModel.rime.runOnReady { syncUserData() }
                            }.onSuccess { success ->
                                ctx.toast(
                                    when {
                                        !success -> R.string.sync_user_data_failure

                                        UserDataManager.useExternalSync() ->
                                            R.string.sync_user_data_success_external

                                        else -> R.string.sync_user_data_success
                                    },
                                )
                            }.onFailure {
                                ctx.toast(R.string.sync_user_data_failure)
                            }
                        }
                    }
                }
                addPreference(
                    SwitchPreferenceCompat(ctx).apply {
                        key = AppPrefs.Profile.PERIODIC_BACKGROUND_SYNC
                        isIconSpaceReserved = false
                        setTitle(R.string.periodic_background_sync)
                        setDefaultValue(false)
                        summaryProvider = Preference.SummaryProvider<SwitchPreferenceCompat> {
                            if (backgroundSyncEnable.getValue()) {
                                val lastTime: String
                                val lastStatus: String
                                if (lastSyncTime != 0L) {
                                    lastTime = customFormatTimeInDefault("yyyy-MM-dd HH:mm", lastSyncTime)
                                    lastStatus = getString(if (lastSyncStatus) R.string.success else R.string.failure)
                                } else {
                                    lastTime = "N/A"
                                    lastStatus = "N/A"
                                }
                                getString(
                                    R.string.periodic_background_sync_status,
                                    lastTime,
                                    lastStatus,
                                )
                            } else {
                                ""
                            }
                        }
                    },
                )
                addPreference(
                    EditTextIntPreference(ctx).apply {
                        editSyncIntervalPreference = this
                        key = AppPrefs.Profile.PERIODIC_BACKGROUND_SYNC_INTERVAL
                        isIconSpaceReserved = false
                        setTitle(R.string.periodic_background_sync_interval)
                        min = 15
                        setDefaultValue(30)
                        summaryProvider = EditTextIntPreference.SimpleSummaryProvider
                        isEnabled = backgroundSyncEnable.getValue()
                    },
                )
                val dictUpdateDependents = mutableListOf<Preference>()
                addPreference(
                    SwitchPreferenceCompat(ctx).apply {
                        key = AppPrefs.Profile.WUBI_DICT_AUTO_UPDATE
                        isIconSpaceReserved = false
                        setTitle(R.string.wubi_dict_auto_update)
                        setDefaultValue(false)
                        summary = dictAutoUpdateSummaryText()
                        dictAutoUpdatePreference = this
                        setOnPreferenceChangeListener { preference, newValue ->
                            val enabled = newValue as Boolean
                            if (enabled && !wubiDictAutoUpdateEnable.getValue()) {
                                // Turning updates on spends traffic on
                                // whatever network is up, mobile data
                                // included; let the user decide with
                                // the cost in front of them. Returning
                                // false keeps the switch off until
                                // they confirm.
                                AlertDialog.Builder(ctx)
                                    .setTitle(R.string.wubi_dict_traffic_title)
                                    .setMessage(R.string.wubi_dict_traffic_message)
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .setPositiveButton(R.string.wubi_dict_traffic_enable) { _, _ ->
                                        wubiDictAutoUpdateEnable.setValue(true)
                                        (preference as SwitchPreferenceCompat)
                                            .isChecked = true
                                        dictUpdateDependents.forEach {
                                            it.isEnabled = true
                                        }
                                        refreshCustomDictUrlSummary()
                                        com.osfans.trime.worker.WubiDictUpdateWork
                                            .start(ctx)
                                    }
                                    .show()
                                false
                            } else {
                                dictUpdateDependents.forEach { it.isEnabled = enabled }
                                // Preference value is written after this
                                // returns; post to reschedule with the
                                // new value.
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    refreshCustomDictUrlSummary()
                                    com.osfans.trime.worker.WubiDictUpdateWork.start(ctx)
                                }
                                true
                            }
                        }
                    },
                )
                addPreference(
                    ListPreference(ctx).apply {
                        key = AppPrefs.Profile.DICT_UPDATE_INTERVAL_DAYS
                        isEnabled = wubiDictAutoUpdateEnable.getValue()
                        dictUpdateDependents += this
                        isIconSpaceReserved = false
                        setTitle(R.string.dict_update_interval)
                        entries = arrayOf(
                            getString(R.string.dict_update_interval_daily),
                            getString(R.string.dict_update_interval_3_days),
                            getString(R.string.dict_update_interval_weekly),
                            getString(R.string.dict_update_interval_monthly),
                        )
                        entryValues = arrayOf("1", "3", "7", "30")
                        setDefaultValue("3")
                        summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
                        setOnPreferenceChangeListener { _, _ ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                com.osfans.trime.worker.WubiDictUpdateWork.start(ctx)
                            }
                            true
                        }
                    },
                )
                addPreference(
                    Preference(ctx).apply {
                        isEnabled = wubiDictAutoUpdateEnable.getValue()
                        dictUpdateDependents += this
                        isIconSpaceReserved = false
                        setTitle(R.string.custom_dict_url)
                        summary = customDictUrlSummaryText()
                        customDictUrlPreference = this
                        setOnPreferenceClickListener {
                            showCustomDictUrlsDialog()
                            true
                        }
                    },
                )
                addPreference(
                    SwitchPreferenceCompat(ctx).apply {
                        key = AppPrefs.Profile.PRESET_DICT_UPDATE
                        isEnabled = wubiDictAutoUpdateEnable.getValue()
                        dictUpdateDependents += this
                        isIconSpaceReserved = false
                        isVisible = com.osfans.trime.worker.CustomDictUrls
                            .load(prefs).any { it.enabled }
                        setTitle(R.string.preset_dict_update)
                        setSummary(R.string.preset_dict_update_summary)
                        setDefaultValue(true)
                        presetDictUpdatePreference = this
                        setOnPreferenceChangeListener { _, _ ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                refreshCustomDictUrlSummary()
                            }
                            true
                        }
                    },
                )
                addPreference(
                    Preference(ctx).apply {
                        isEnabled = wubiDictAutoUpdateEnable.getValue()
                        dictUpdateDependents += this
                        isIconSpaceReserved = false
                        setTitle(R.string.wubi_dict_check_now)
                        setOnPreferenceClickListener {
                            com.osfans.trime.worker.WubiDictUpdateWork.runOnce(ctx)
                            ctx.toast(R.string.wubi_dict_checking)
                            true
                        }
                    },
                )
                addPreference(
                    Preference(ctx).apply {
                        isIconSpaceReserved = false
                        setTitle(R.string.dict_manager)
                        val unreferencedDict = com.osfans.trime.worker.DictImportHelper
                            .unreferencedDict(
                                com.osfans.trime.worker.CustomDictUrls.load(prefs)
                                    .filter { it.enabled }
                                    .mapNotNull { it.fileName }
                                    .toSet(),
                            )
                        summary = if (unreferencedDict != null) {
                            getString(
                                R.string.dict_manager_summary_unreferenced,
                                unreferencedDict,
                            )
                        } else {
                            getString(R.string.dict_manager_summary)
                        }
                        setOnPreferenceClickListener {
                            findNavController().navigateWithAnim(NavigationRoute.DictManager)
                            true
                        }
                    },
                )
            }
            addCategory(R.string.maintenance) {
                isIconSpaceReserved = false
                addPreference(
                    title = getString(R.string.browse_app_data_dir),
                    summary = DataManager.userDataDir.absolutePath,
                ) {
                    runCatching {
                        ctx.startActivity(buildDocumentsProviderIntent())
                    }.onFailure {
                        ctx.toast(R.string.browse_app_data_dir_failed)
                    }
                }
                addPreference(R.string.reset, R.string.reset_hint) {
                    val items = ctx.assets.list("shared") ?: return@addPreference
                    val checked = BooleanArray(items.size) { false }
                    AlertDialog
                        .Builder(ctx)
                        .setTitle(R.string.reset)
                        .setMultiChoiceItems(items, checked) { _, id, isChecked ->
                            checked[id] = isChecked
                        }.setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            lifecycleScope.launch {
                                var res = true
                                withLoadingDialog(ctx) {
                                    withContext(Dispatchers.IO) {
                                        res =
                                            items
                                                .filterIndexed { index, _ -> checked[index] }
                                                .fold(true) { acc, asset ->
                                                    val destPath =
                                                        DataManager.sharedDataDir.resolve(asset).absolutePath
                                                    ResourceUtils
                                                        .copyFile("shared/$asset", destPath)
                                                        .fold({ acc and true }, { acc and false })
                                                }
                                    }
                                }
                                ctx.toast((if (res) R.string.reset_success else R.string.reset_failure))
                            }
                        }.show()
                }
            }
        }
        updateStorageModeUi()
    }

    override fun onDestroy() {
        super.onDestroy()
        prefs.periodicBackgroundSync.unregisterOnChangeListener(onBackgroundSyncEnable)
        prefs.periodicBackgroundSyncInterval.unregisterOnChangeListener(onSyncIntervalChange)
        prefs.externalRimeTreeUri.unregisterOnChangeListener(onDataPathChange)
        prefs.dataStorageMode.unregisterOnChangeListener(onStorageModeChange)
        prefs.lastWubiDictUpdateSummary.unregisterOnChangeListener(onDictUpdateRecorded)
        prefs.lastWubiDictUpdateTime.unregisterOnChangeListener(onDictUpdateRecorded)
    }

    override fun onResume() {
        super.onResume()
        updateStorageModeUi()
        refreshCustomDictUrlSummary()
        val ctx = requireContext()
        if (UserDataManager.useExternalSync() && !UserDataManager.hasExternalAccess()) {
            ctx.toast(R.string.data_path_permission_revoked)
        }
    }

    /**
     * Editable table of user-supplied dictionary addresses. Empty
     * table = built-in preset dictionaries (placeholder text in the
     * add/edit dialog says so); any enabled row takes precedence.
     */
    private fun showCustomDictUrlsDialog() {
        val ctx = requireContext()
        val entries = com.osfans.trime.worker.CustomDictUrls.load(prefs)
            .toMutableList()
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val scroll = android.widget.ScrollView(ctx).apply { addView(container) }
        lateinit var dialog: AlertDialog
        fun persistAndRefresh() {
            com.osfans.trime.worker.CustomDictUrls.save(prefs, entries)
            refreshCustomDictUrlSummary()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                com.osfans.trime.worker.WubiDictUpdateWork.start(ctx)
            }
            renderCustomDictRows(container, entries, ::persistAndRefresh) { index ->
                showCustomDictEditDialog(entries, index, ::persistAndRefresh)
            }
        }
        renderCustomDictRows(container, entries, ::persistAndRefresh) { index ->
            showCustomDictEditDialog(entries, index, ::persistAndRefresh)
        }
        dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.custom_dict_url)
            .setView(scroll)
            .setPositiveButton(R.string.custom_dict_url_add) { _, _ -> }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                showCustomDictEditDialog(entries, -1, ::persistAndRefresh)
            }
        }
        dialog.show()
    }

    private fun renderCustomDictRows(
        container: android.widget.LinearLayout,
        entries: MutableList<com.osfans.trime.worker.CustomDictUrls.Entry>,
        onChanged: () -> Unit,
        onEdit: (Int) -> Unit,
    ) {
        val ctx = requireContext()
        container.removeAllViews()
        if (entries.isEmpty()) {
            container.addView(
                android.widget.TextView(ctx).apply {
                    text = customDictUrlSummaryText()
                },
            )
            return
        }
        entries.forEachIndexed { index, entry ->
            // Two rows per entry: name on its own line so long names
            // are never squeezed out by the controls below.
            val block = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val pad = (8 * resources.displayMetrics.density).toInt()
                setPadding(0, pad, 0, pad)
            }
            val label = android.widget.TextView(ctx).apply {
                text = entry.displayName
                setSingleLine()
                ellipsize = android.text.TextUtils.TruncateAt.END
                setOnClickListener { onEdit(index) }
            }
            val controls = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL or
                    android.view.Gravity.END
            }
            val toggle = android.widget.Switch(ctx).apply {
                isChecked = entry.enabled
                setOnCheckedChangeListener { _, checked ->
                    entries[index] = entry.copy(enabled = checked)
                    onChanged()
                }
            }
            val edit = android.widget.Button(ctx).apply {
                text = getString(R.string.custom_dict_url_edit)
                setOnClickListener { onEdit(index) }
            }
            val delete = android.widget.Button(ctx).apply {
                text = getString(R.string.custom_dict_url_delete)
                setOnClickListener {
                    // Deleting the address stops future updates
                    // only; the downloaded file and its reference
                    // stay until removed in dictionary management.
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.custom_dict_url_delete_title)
                        .setMessage(R.string.custom_dict_url_delete_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            entries.removeAt(index)
                            onChanged()
                        }
                        .show()
                }
            }
            controls.addView(
                android.widget.TextView(ctx).apply {
                    text = getString(R.string.custom_dict_url_auto_update)
                },
            )
            controls.addView(toggle)
            controls.addView(edit)
            controls.addView(delete)
            block.addView(label)
            block.addView(controls)
            container.addView(block)
        }
    }

    private fun showCustomDictEditDialog(
        entries: MutableList<com.osfans.trime.worker.CustomDictUrls.Entry>,
        index: Int,
        onChanged: () -> Unit,
    ) {
        val ctx = requireContext()
        val existing = entries.getOrNull(index)
        val nameInput = android.widget.EditText(ctx).apply {
            hint = getString(R.string.custom_dict_name_hint)
            setText(existing?.name.orEmpty())
            setSingleLine()
            filters = arrayOf(
                android.text.InputFilter.LengthFilter(
                    com.osfans.trime.worker.CustomDictUrls.MAX_NAME_LENGTH,
                ),
            )
        }
        val urlInput = android.widget.EditText(ctx).apply {
            // Placeholder, not a filled value: empty means preset.
            hint = getString(R.string.custom_dict_url_placeholder)
            setText(existing?.url.orEmpty())
            setSingleLine()
        }
        val layout = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(
                android.widget.TextView(ctx).apply {
                    text = getString(R.string.custom_dict_name)
                },
            )
            addView(nameInput)
            addView(
                android.widget.TextView(ctx).apply {
                    text = getString(R.string.custom_dict_url)
                },
            )
            addView(urlInput)
        }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.custom_dict_url)
            .setView(layout)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val url = urlInput.text.toString().trim()
                val fileName =
                    com.osfans.trime.worker.WubiDictUpdateWork.dictFileName(url)
                val duplicate = entries.withIndex().any { (i, other) ->
                    i != index && other.fileName == fileName
                }
                val candidateName = com.osfans.trime.worker.CustomDictUrls
                    .displayNameOf(nameInput.text.toString().trim(), url)
                val duplicateName = entries.withIndex().any { (i, other) ->
                    i != index && other.displayName == candidateName
                }
                val isProtected = fileName != null &&
                    com.osfans.trime.worker.WubiDictUpdateWork
                        .isProtectedDictFileName(
                            fileName,
                            com.osfans.trime.core.data.UserDataManager.userDataDir,
                        )
                when {
                    fileName == null -> ctx.toast(R.string.custom_dict_url_invalid)

                    isProtected -> ctx.toast(R.string.custom_dict_url_protected)

                    duplicate -> ctx.toast(R.string.custom_dict_url_duplicate)

                    duplicateName -> ctx.toast(R.string.custom_dict_name_duplicate)

                    else -> {
                        val entry = com.osfans.trime.worker.CustomDictUrls.Entry(
                            name = nameInput.text.toString().trim(),
                            url = url,
                            enabled = existing?.enabled ?: true,
                            hash = if (existing?.url == url) existing.hash else "",
                            etag = if (existing?.url == url) existing.etag else "",
                            lastOutcome = if (existing?.url == url) {
                                existing.lastOutcome
                            } else {
                                ""
                            },
                        )
                        if (index >= 0) entries[index] = entry else entries += entry
                        onChanged()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
