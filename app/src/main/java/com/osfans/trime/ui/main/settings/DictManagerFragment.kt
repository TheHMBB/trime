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
import com.osfans.trime.ui.main.settings.schema.ToolSchemata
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
    private var customNames: Map<String, String> = emptyMap()

    // Main/tool dictionaries are load-bearing configuration, not
    // something to manage here; hidden until explicitly expanded.
    private var showAll = false

    override fun onCreatePreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        refresh()
    }

    private fun refresh() {
        val ctx = requireContext()
        if (DictImportHelper.cleanupOldTrash() > 0) syncExternal()
        val dicts = listDicts()
        currentDicts = dicts
        val trash = DictImportHelper.listTrash()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addCategory(R.string.dict_manager) {
                isIconSpaceReserved = false
                if (dicts.isEmpty()) {
                    addPreference(R.string.dict_manager_empty)
                }
                // Preset data stays visible even when a schema
                // names it directly; only main/tool dictionaries
                // are hidden.
                val visible = if (showAll) {
                    dicts
                } else {
                    dicts.filter { !it.isMain || it.presetManaged }
                }
                visible.forEach { info ->
                    addPreference(titleOf(info), summaryOf(info)) {
                        onDictClicked(info)
                    }
                }
                val hiddenCount = dicts.count { it.isMain && !it.presetManaged }
                if (hiddenCount > 0) {
                    addPreference(
                        if (showAll) {
                            getString(R.string.dict_manager_hide_main)
                        } else {
                            getString(R.string.dict_manager_show_all, hiddenCount)
                        },
                    ) {
                        showAll = !showAll
                        refresh()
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

    /**
     * Auto-update targets and preset-owned paths, kept apart: a
     * custom download and a preset file can share a name, but only
     * the preset one is read-only.
     */
    private fun listDicts(): List<DictImportHelper.DictInfo> {
        val entries = com.osfans.trime.worker.CustomDictUrls.load(prefs)
        customNames = entries
            .mapNotNull { entry ->
                entry.fileName?.let { it to entry.name.trim() }
            }
            .filter { it.second.isNotEmpty() }
            .toMap()
        val custom = entries.filter { it.enabled }
            .mapNotNull { it.fileName }
            .toSet()
        val userDir = UserDataManager.userDataDir
        val presetAuto = com.osfans.trime.worker.WubiDictUpdateWork
            .presetAutoFileNames(userDir, custom)
        val presetManaged = com.osfans.trime.worker.WubiDictUpdateWork
            .presetManagedFileNames(custom)
        return DictImportHelper.listDicts(custom + presetAuto, presetManaged)
    }

    // A user-given name for a custom dictionary wins over the
    // schema-derived display name; empty means keep the derived one.
    private fun titleOf(info: DictImportHelper.DictInfo): String {
        if (info.presetManaged) {
            return getString(
                when (info.name.substringAfterLast('/')) {
                    "8105" -> R.string.dict_manager_pinyin_8105
                    "base" -> R.string.dict_manager_pinyin_base
                    "ext" -> R.string.dict_manager_pinyin_ext
                    "others" -> R.string.dict_manager_pinyin_others
                    "corrections" -> R.string.dict_manager_pinyin_corrections
                    "essay" -> R.string.dict_manager_essay
                    else -> return info.name
                },
            )
        }
        val title = customNames[info.file.name] ?: info.displayName
        // Same display name twice (e.g. two schemas sharing a name)
        // gets the dictionary id appended so rows stay tellable apart.
        val duplicated = currentDicts.count { other ->
            (customNames[other.file.name] ?: other.displayName) == title
        } > 1
        return if (duplicated && title != info.name) "$title (${info.name})" else title
    }

    private fun summaryOf(info: DictImportHelper.DictInfo): String {
        val size = formatSize(info.sizeBytes)
        val base = when {
            !info.isDictionary ->
                getString(R.string.dict_manager_essay_data, size)

            info.presetManaged && info.name.startsWith("cn_dicts/") ->
                getString(R.string.dict_manager_pinyin_data, size)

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
        if (info.autoUpdated && prefs.wubiDictAutoUpdate.getValue() &&
            (
                prefs.presetDictUpdate.getValue() ||
                    com.osfans.trime.worker.CustomDictUrls.load(prefs).none { it.enabled }
                )
        ) {
            extras += getString(R.string.dict_manager_auto_update)
        }
        return if (extras.isEmpty()) base else base + " · " + extras.joinToString(" · ")
    }

    private fun onDictClicked(info: DictImportHelper.DictInfo) {
        val ctx = requireContext()
        // Preset pinyin data is the scheme's body: read-only. The
        // preset Wubi supplement may be unreferenced/re-referenced
        // (phrases off/on) but never deleted here.
        if (info.presetManaged && info.name != "wubi86_frost") {
            ctx.toast(R.string.dict_manager_preset_hint)
            return
        }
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
        if (!info.presetManaged) {
            actions += getString(R.string.dict_manager_action_delete) to {
                confirmDelete(info)
            }
        }
        AlertDialog.Builder(ctx)
            .setTitle(info.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    /**
     * Which main schema this dictionary most likely belongs to,
     * for users who do not know where a downloaded dictionary
     * should go: Wubi codes are at most four letters, pinyin
     * codes routinely run longer, so sampling entry codes tells
     * the families apart well enough for a recommendation.
     */
    private fun recommendedCandidate(
        info: DictImportHelper.DictInfo,
        primary: List<DictImportHelper.DictInfo>,
    ): DictImportHelper.DictInfo? {
        if (primary.size < 2) return null
        val family = dictFamily(info.file) ?: return null
        return primary.firstOrNull { candidate ->
            candidate.schemaIds.any { schemaId ->
                when (family) {
                    "wubi" -> schemaId.startsWith("wubi")

                    else -> schemaId.startsWith("rime_frost") ||
                        schemaId.contains("pinyin")
                }
            }
        }
    }

    private fun dictFamily(file: File): String? {
        var sampled = 0
        var longCodes = 0
        var inEntries = false
        runCatching {
            file.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!inEntries) {
                        if (line.trim() == "...") inEntries = true
                        continue
                    }
                    if (line.isBlank() || line.startsWith("#")) continue
                    val code = line.split('\t').getOrNull(1)?.trim()
                        ?: continue
                    if (code.isEmpty()) continue
                    sampled++
                    if (code.length > 4) longCodes++
                    if (sampled >= 200) break
                }
            }
        }
        if (sampled < 20) return null
        return if (longCodes * 4 > sampled) "pinyin" else "wubi"
    }

    private fun chooseMainDict(
        info: DictImportHelper.DictInfo,
        showAll: Boolean = false,
    ) {
        val ctx = requireContext()
        val userDir = UserDataManager.userDataDir
        val allCandidates = listDicts().filter { candidate ->
            candidate.name != info.name &&
                candidate.isDictionary &&
                !candidate.presetManaged &&
                (candidate.isMain || candidate.referencedBy.isNotEmpty()) &&
                !DictImportHelper.wouldCreateCycle(userDir, candidate.name, info.name)
        }
        // Like the enable-schema dialog: by default only the main
        // dictionaries of main schemata, so tool schemata (English
        // mixing, aux-code, reverse lookup) and referenced
        // supplements do not clutter the choice. "Show all"
        // brings the rest back.
        val hiddenSchemata = ToolSchemata.hiddenIds()
        // A tool dictionary is also named by the main schema that
        // uses it for reverse lookup / English mixing, so its own
        // name being a hidden schema is the reliable signal.
        val primary = allCandidates.filter { candidate ->
            candidate.isMain &&
                candidate.name !in hiddenSchemata &&
                candidate.schemaIds.any { it !in hiddenSchemata }
        }
        val recommended = recommendedCandidate(info, primary)
        val candidates = (
            if (showAll || primary.isEmpty()) allCandidates else primary
            ).sortedWith(
            compareByDescending<DictImportHelper.DictInfo> {
                it.name == recommended?.name
            }.thenBy { it.displayName },
        )
        if (candidates.isEmpty()) {
            ctx.toast(R.string.dict_manager_no_main)
            return
        }
        val labels = candidates.map { candidate ->
            val duplicated = candidates.count {
                it.displayName == candidate.displayName
            } > 1
            // The bundled schemata share dictionaries across their
            // variants (26-key and nine-key pinyin both use
            // rime_frost; simplified and trad-output Wubi both use
            // wubi86), so the choice is really just pinyin vs
            // Wubi. Label it that way; schema display names
            // elsewhere keep telling the variants apart.
            val familyLabel = when (candidate.name) {
                "rime_frost" -> getString(R.string.dict_import_label_pinyin)
                "wubi86" -> getString(R.string.dict_import_label_wubi)
                else -> null
            }
            val base = if (familyLabel != null) {
                familyLabel
            } else if (duplicated && candidate.displayName != candidate.name) {
                "${candidate.displayName} (${candidate.name})"
            } else {
                candidate.displayName
            }
            if (candidate.name == recommended?.name) {
                base + getString(R.string.dict_import_recommended)
            } else {
                base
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
        val builder = AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.dict_import_choose, info.name))
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
        if (!showAll && primary.isNotEmpty() &&
            primary.size < allCandidates.size
        ) {
            builder.setNeutralButton(R.string.dict_import_show_all) { _, _ ->
                chooseMainDict(info, showAll = true)
            }
        }
        val dialog = builder.create()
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
                        refresh()
                        redeploy(getString(R.string.dict_import_done, main.name))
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
        val ok = DictImportHelper.removeImportFromAll(
            UserDataManager.userDataDir,
            info.referencedBy,
            info.name,
        )
        if (ok) {
            refresh()
            redeploy(getString(R.string.dict_manager_unreference_done))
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
        if (info.autoUpdated && prefs.wubiDictAutoUpdate.getValue() &&
            (
                prefs.presetDictUpdate.getValue() ||
                    com.osfans.trime.worker.CustomDictUrls.load(prefs).none { it.enabled }
                )
        ) {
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
        val ok = DictImportHelper.deleteDict(
            UserDataManager.userDataDir,
            info.file,
            info.referencedBy,
            info.name,
        )
        if (ok) {
            refresh()
            redeploy(getString(R.string.dict_manager_deleted, info.name))
        } else {
            ctx.toast(getString(R.string.dict_manager_delete_failed, info.name))
        }
    }

    private fun onTrashClicked(item: DictImportHelper.TrashInfo) {
        val ctx = requireContext()
        val actions = listOf(
            getString(R.string.dict_manager_trash_restore) to { restore(item) },
            getString(R.string.dict_manager_trash_delete) to {
                confirmDeleteTrash(item)
            },
        )
        AlertDialog.Builder(ctx)
            .setTitle(item.name)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    private fun confirmDeleteTrash(item: DictImportHelper.TrashInfo) {
        val ctx = requireContext()
        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.dict_manager_trash_delete_title, item.name))
            .setMessage(R.string.dict_manager_trash_delete_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                DictImportHelper.deleteTrash(item)
                refresh()
                syncExternal()
            }
            .show()
    }

    private fun restore(item: DictImportHelper.TrashInfo) {
        val ctx = requireContext()
        if (File(UserDataManager.userDataDir, item.originalPath).exists()) {
            ctx.toast(getString(R.string.dict_manager_trash_restore_exists, item.name))
            return
        }
        if (DictImportHelper.restoreTrash(item)) {
            refresh()
            redeploy(getString(R.string.dict_manager_trash_restored, item.name))
            // Restoring the file does not restore its reference;
            // offer to reference it again instead of leaving the
            // user with a dictionary that silently does nothing.
            val restored = currentDicts.firstOrNull { it.name == item.name }
            if (restored != null && restored.isDictionary &&
                restored.referencedBy.isEmpty() && !restored.isMain
            ) {
                AlertDialog.Builder(ctx)
                    .setTitle(
                        getString(
                            R.string.dict_manager_trash_restore_reference_title,
                            item.name,
                        ),
                    )
                    .setMessage(R.string.dict_manager_trash_restore_reference_message)
                    .setNegativeButton(R.string.dict_manager_trash_restore_later, null)
                    .setPositiveButton(R.string.dict_manager_action_reference) { _, _ ->
                        chooseMainDict(restored)
                    }
                    .show()
            }
        } else {
            ctx.toast(getString(R.string.dict_manager_restore_failed, item.name))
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
                syncExternal()
            }
            .show()
    }

    /**
     * Redeploys and reports the real outcome: [doneMessage] only
     * when the deploy succeeded, otherwise a failure toast and a
     * pending-deploy flag so the next dictionary check retries.
     */
    private fun redeploy(doneMessage: String) {
        val ctx = requireContext()
        lifecycleScope.launch {
            val ok = runCatching {
                val deployed = viewModel.rime.runOnReady { deploy() }
                UserDataManager.sync()
                deployed
            }.getOrDefault(false)
            if (ok) {
                prefs.dictDeployPending.setValue(false)
                ctx.toast(doneMessage)
            } else {
                prefs.dictDeployPending.setValue(true)
                ctx.toast(R.string.dict_manager_deploy_failed)
            }
        }
    }

    private fun syncExternal() {
        lifecycleScope.launch {
            runCatching { UserDataManager.sync() }
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
