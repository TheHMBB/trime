/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main.settings

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.core.data.UserDataManager
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.ui.common.PaddingPreferenceFragment
import com.osfans.trime.ui.main.MainViewModel
import com.osfans.trime.util.addCategory
import com.osfans.trime.util.addPreference
import com.osfans.trime.util.customFormatTimeInDefault
import com.osfans.trime.util.toast
import com.osfans.trime.worker.DictImportHelper
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Lists the dictionaries in the user data directory with their reference
 * status and lets the user reference, unreference or trash them without
 * hand-editing YAML. Main dictionaries (used directly by a schema) are
 * shown for visibility but cannot be removed here.
 */
class DictManagerFragment : PaddingPreferenceFragment() {
    private val viewModel: MainViewModel by activityViewModels()
    private val prefs = AppPrefs.defaultInstance().profile
    private var currentDicts: List<DictImportHelper.DictInfo> = emptyList()

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        refresh()
    }

    private fun refresh() {
        val ctx = requireContext()
        DictImportHelper.cleanupOldTrash()
        val dicts = DictImportHelper.listDicts(prefs.customDictUrl.getValue().trim())
        currentDicts = dicts
        val trash = DictImportHelper.listTrash()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addCategory(R.string.dict_manager) {
                isIconSpaceReserved = false
                if (dicts.isEmpty()) {
                    addPreference(R.string.dict_manager_empty)
                }
                dicts.forEach { info ->
                    addPreference(titleOf(info), summaryOf(info)) {
                        onDictClicked(info)
                    }
                }
            }
            if (trash.isNotEmpty()) {
                addCategory(R.string.dict_manager_trash) {
                    isIconSpaceReserved = false
                    trash.forEach { item ->
                        addPreference(
                            item.name,
                            getString(
                                R.string.dict_manager_trash_item,
                                customFormatTimeInDefault("yyyy-MM-dd HH:mm", item.deletedAtMs),
                                formatSize(item.sizeBytes),
                            ),
                        ) {
                            onTrashClicked(item)
                        }
                    }
                    addPreference(R.string.dict_manager_trash_purge) {
                        confirmPurgeTrash()
                    }
                }
            }
        }
    }

    // A user-given name for the auto-update dictionary wins over the
    // schema-derived display name; empty means keep the derived one.
    private fun titleOf(info: DictImportHelper.DictInfo): String {
        val custom = prefs.customDictName.getValue().trim()
        return if (info.autoUpdated && custom.isNotEmpty()) custom else info.displayName
    }

    private fun summaryOf(info: DictImportHelper.DictInfo): String {
        val size = formatSize(info.sizeBytes)
        val base = when {
            info.isMain -> getString(R.string.dict_manager_main, size)

            info.referencedBy.isNotEmpty() -> getString(
                R.string.dict_manager_referenced,
                info.referencedBy.joinToString(", ") { ref ->
                    currentDicts.firstOrNull { it.name == ref }?.displayName ?: ref
                },
                size,
            )

            else -> getString(R.string.dict_manager_unreferenced, size)
        }
        val extras = mutableListOf<String>()
        if (titleOf(info) != info.name) extras += info.name
        info.version?.let { extras += getString(R.string.dict_manager_version, it) }
        // autoUpdated only means "this file is the update target"; the label
        // must also respect the master switch, or it claims updates are
        // running while the switch is off.
        if (info.autoUpdated && prefs.wubiDictAutoUpdate.getValue()) {
            extras += getString(R.string.dict_manager_auto_update)
        }
        return if (extras.isEmpty()) base else base + " · " + extras.joinToString(" · ")
    }

    private fun onDictClicked(info: DictImportHelper.DictInfo) {
        val ctx = requireContext()
        if (info.isMain) {
            ctx.toast(getString(R.string.dict_manager_main_hint, info.name))
            return
        }
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (info.referencedBy.isEmpty()) {
            actions += getString(R.string.dict_manager_action_reference) to {
                chooseMainDict(info)
            }
        } else {
            actions += getString(R.string.dict_manager_action_unreference) to {
                unreference(info)
            }
        }
        actions += getString(R.string.dict_manager_action_delete) to {
            confirmDelete(info)
        }
        AlertDialog.Builder(ctx)
            .setTitle(info.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    private fun chooseMainDict(info: DictImportHelper.DictInfo) {
        val ctx = requireContext()
        val candidates = DictImportHelper
            .listDicts(prefs.customDictUrl.getValue().trim())
            .filter { it.name != info.name && (it.isMain || it.referencedBy.isNotEmpty()) }
        if (candidates.isEmpty()) {
            ctx.toast(R.string.dict_manager_no_main)
            return
        }
        val labels = candidates.map { candidate ->
            val duplicated = candidates.count {
                it.displayName == candidate.displayName
            } > 1
            if (duplicated && candidate.displayName != candidate.name) {
                "${candidate.displayName} (${candidate.name})"
            } else {
                candidate.displayName
            }
        }
        // AlertDialog cannot show a message and a list at the same time
        // (the message hides the items), so use a custom view with the
        // explanation on top and the candidate list below it.
        val padding = (24 * ctx.resources.displayMetrics.density).toInt()
        val explanation = TextView(ctx).apply {
            setText(R.string.dict_import_choose_message)
            setPadding(padding, padding / 2, padding, padding / 2)
        }
        val listView = ListView(ctx).apply {
            adapter = ArrayAdapter(
                ctx,
                android.R.layout.simple_list_item_1,
                labels,
            )
        }
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(explanation)
            addView(listView)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.dict_import_choose, info.name))
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        listView.setOnItemClickListener { _, _, which, _ ->
            dialog.dismiss()
            val main = candidates[which]
            AlertDialog.Builder(ctx)
                .setTitle(
                    getString(
                        R.string.dict_import_confirm_title,
                        info.name,
                        labels[which],
                    ),
                )
                .setMessage(
                    getString(
                        R.string.dict_import_confirm_message,
                        info.name,
                        labels[which],
                    ),
                )
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val ok = runCatching {
                        DictImportHelper.addImport(main.file, info.name)
                    }.getOrDefault(false)
                    if (ok) {
                        ctx.toast(
                            getString(R.string.dict_import_done, main.name),
                        )
                        refresh()
                        redeploy()
                    } else {
                        ctx.toast(R.string.dict_import_failed)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        dialog.show()
    }

    private fun unreference(info: DictImportHelper.DictInfo) {
        val ctx = requireContext()
        val ok = runCatching {
            info.referencedBy.all { mainName ->
                DictImportHelper.removeImport(
                    File(UserDataManager.userDataDir, "$mainName.dict.yaml"),
                    info.name,
                )
            }
        }.getOrDefault(false)
        if (ok) {
            ctx.toast(R.string.dict_manager_unreference_done)
            refresh()
            redeploy()
        } else {
            ctx.toast(R.string.dict_manager_unreference_failed)
        }
    }

    private fun confirmDelete(info: DictImportHelper.DictInfo) {
        val ctx = requireContext()
        val message = StringBuilder()
        if (info.referencedBy.isEmpty()) {
            message.append(getString(R.string.dict_manager_delete_message_unreferenced))
        } else {
            message.append(
                getString(
                    R.string.dict_manager_delete_message,
                    info.referencedBy.joinToString(", ") { ref ->
                        currentDicts.firstOrNull { it.name == ref }?.displayName ?: ref
                    },
                ),
            )
        }
        if (info.autoUpdated && prefs.wubiDictAutoUpdate.getValue()) {
            message.append("\n\n").append(getString(R.string.dict_manager_delete_auto_warning))
        }
        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.dict_manager_delete_title, info.name))
            .setMessage(message.toString())
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> delete(info) }
            .show()
    }

    private fun delete(info: DictImportHelper.DictInfo) {
        val ctx = requireContext()
        val ok = runCatching {
            info.referencedBy.forEach { mainName ->
                DictImportHelper.removeImport(
                    File(UserDataManager.userDataDir, "$mainName.dict.yaml"),
                    info.name,
                )
            }
            DictImportHelper.trashDict(info.file) != null
        }.getOrDefault(false)
        if (ok) {
            ctx.toast(getString(R.string.dict_manager_deleted, info.name))
            refresh()
            redeploy()
        } else {
            ctx.toast(getString(R.string.dict_manager_delete_failed, info.name))
        }
    }

    private fun onTrashClicked(item: DictImportHelper.TrashInfo) {
        val ctx = requireContext()
        val actions = listOf(
            getString(R.string.dict_manager_trash_restore) to { restore(item) },
            getString(R.string.dict_manager_trash_delete) to {
                DictImportHelper.deleteTrash(item)
                refresh()
            },
        )
        AlertDialog.Builder(ctx)
            .setTitle(item.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    private fun restore(item: DictImportHelper.TrashInfo) {
        val ctx = requireContext()
        if (File(UserDataManager.userDataDir, "${item.name}.dict.yaml").exists()) {
            ctx.toast(getString(R.string.dict_manager_trash_restore_exists, item.name))
            return
        }
        if (DictImportHelper.restoreTrash(item)) {
            ctx.toast(getString(R.string.dict_manager_trash_restored, item.name))
            refresh()
            redeploy()
        } else {
            ctx.toast(getString(R.string.dict_manager_delete_failed, item.name))
        }
    }

    private fun confirmPurgeTrash() {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle(R.string.dict_manager_trash_purge_title)
            .setMessage(R.string.dict_manager_trash_purge_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                DictImportHelper.purgeTrash()
                ctx.toast(R.string.dict_manager_trash_purged)
                refresh()
            }
            .show()
    }

    private fun redeploy() {
        lifecycleScope.launch {
            runCatching {
                viewModel.rime.runOnReady { deploy() }
                UserDataManager.sync()
            }
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
