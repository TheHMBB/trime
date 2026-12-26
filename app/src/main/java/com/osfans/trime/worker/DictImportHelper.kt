/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import com.osfans.trime.core.data.UserDataManager
import java.io.File

/**
 * Dictionary management for the user data directory: one-tap import of a
 * downloaded dictionary into a main dictionary's `import_tables`, listing
 * installed dictionaries with their reference status, removing references
 * and moving dictionaries to a trash folder (restorable, purged after
 * [TRASH_RETENTION_MS]) so managing dictionaries never needs hand-editing
 * YAML or a file manager. Only runs from explicit settings actions; a main
 * dictionary is backed up to `<name>.bak` before its header is rewritten.
 */
object DictImportHelper {
    const val TRASH_DIR_NAME = "dict-trash"
    const val TRASH_RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    /** One installed `*.dict.yaml` in the user data directory. */
    data class DictInfo(
        val name: String,
        /** Human-readable name from the schema using this dictionary, else [name]. */
        val displayName: String,
        val file: File,
        val sizeBytes: Long,
        val version: String?,
        /** Names of dictionaries whose import_tables reference this one. */
        val referencedBy: List<String>,
        /** True when a schema file names this dictionary directly. */
        val usedBySchema: Boolean,
        /** True when this is the file the auto-update URL downloads. */
        val autoUpdated: Boolean,
    ) {
        /** Main dictionaries are load-bearing: never offer to delete them. */
        val isMain: Boolean get() = usedBySchema
    }

    /** One dictionary sitting in the trash folder. */
    data class TrashInfo(
        val name: String,
        val file: File,
        val sizeBytes: Long,
        val deletedAtMs: Long,
    )

    /** Dictionary name (without .dict.yaml) downloaded but not imported anywhere. */
    fun unreferencedDict(customUrl: String): String? {
        val fileName = WubiDictUpdateWork.dictFileName(customUrl) ?: return null
        val name = fileName.removeSuffix(".dict.yaml")
        val userDir = UserDataManager.userDataDir
        if (!File(userDir, fileName).exists()) return null
        val referenced = dictFiles(userDir).any { file ->
            file.name != fileName && importTables(file).contains(name)
        }
        return if (referenced) null else name
    }

    /** Main dictionaries the user can import into (all except the dict itself). */
    fun mainDictCandidates(dictName: String): List<File> = dictFiles(UserDataManager.userDataDir)
        .filter { it.name != "$dictName.dict.yaml" }
        .sortedBy { it.name }

    /** All installed dictionaries with reference status, main ones first. */
    fun listDicts(
        customUrl: String,
        userDir: File = UserDataManager.userDataDir,
    ): List<DictInfo> {
        val files = dictFiles(userDir)
        val importsByFile = files.associateWith { importTables(it) }
        val schemaNames = schemaDisplayNames(userDir)
        val schemaDicts = schemaNames.keys
        val autoFileName = WubiDictUpdateWork.dictFileName(customUrl)
        return files.map { file ->
            val name = file.name.removeSuffix(".dict.yaml")
            DictInfo(
                name = name,
                displayName = schemaNames[name]?.firstOrNull() ?: name,
                file = file,
                sizeBytes = file.length(),
                version = headerValue(file, "version"),
                referencedBy = files
                    .filter { it != file && importsByFile[it]?.contains(name) == true }
                    .map { it.name.removeSuffix(".dict.yaml") }
                    .sorted(),
                usedBySchema = name in schemaDicts,
                autoUpdated = file.name == autoFileName,
            )
        }.sortedWith(
            compareByDescending<DictInfo> { it.isMain }
                .thenByDescending { it.referencedBy.isNotEmpty() }
                .thenBy { it.name },
        )
    }

    /**
     * Adds [dictName] to [mainDict]'s import_tables, preserving the
     * existing header format. Returns false when already imported.
     */
    fun addImport(mainDict: File, dictName: String): Boolean {
        if (importTables(mainDict).contains(dictName)) return false
        val lines = mainDict.readLines().toMutableList()
        val headerEnd = lines.indexOfFirst { it.trim() == "..." }
            .takeIf { it >= 0 } ?: lines.size
        val importIndex = (0 until headerEnd)
            .firstOrNull { lines[it].trimStart().startsWith("import_tables:") }
        if (importIndex == null) {
            lines.addAll(headerEnd, listOf("import_tables:", "  - $dictName"))
        } else {
            val inline = lines[importIndex].substringAfter("import_tables:").trim()
            if (inline.startsWith("[")) {
                val items = inline.trim('[', ']')
                    .split(',').map { it.trim() }.filter { it.isNotEmpty() }
                lines[importIndex] = "import_tables: [${(items + dictName).joinToString(", ")}]"
            } else {
                var insertAt = importIndex + 1
                while (insertAt < headerEnd &&
                    (
                        lines[insertAt].trimStart().startsWith("- ") ||
                            lines[insertAt].isBlank()
                        )
                ) {
                    insertAt++
                }
                lines.add(insertAt, "  - $dictName")
            }
        }
        writeBack(mainDict, lines)
        return true
    }

    /**
     * Removes [dictName] from [mainDict]'s import_tables, preserving the
     * existing header format; drops the import_tables key entirely when
     * the last entry goes. Returns false when it was not imported.
     */
    fun removeImport(mainDict: File, dictName: String): Boolean {
        if (!importTables(mainDict).contains(dictName)) return false
        val lines = mainDict.readLines().toMutableList()
        val headerEnd = lines.indexOfFirst { it.trim() == "..." }
            .takeIf { it >= 0 } ?: lines.size
        val importIndex = (0 until headerEnd)
            .firstOrNull { lines[it].trimStart().startsWith("import_tables:") }
            ?: return false
        val inline = lines[importIndex].substringAfter("import_tables:").trim()
        if (inline.startsWith("[")) {
            val items = inline.trim('[', ']')
                .split(',').map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() && it != dictName }
            if (items.isEmpty()) {
                lines.removeAt(importIndex)
            } else {
                lines[importIndex] = "import_tables: [${items.joinToString(", ")}]"
            }
        } else {
            var i = importIndex + 1
            var remaining = 0
            while (i < headerEnd &&
                (lines[i].startsWith(" ") || lines[i].startsWith("\t") || lines[i].isBlank())
            ) {
                val item = lines[i].trim().takeIf { it.startsWith("-") }
                    ?.removePrefix("-")?.trim()?.trim('"', '\'')
                if (item == dictName) {
                    lines.removeAt(i)
                    // Removing a line shifts the header end up by one.
                    return finishRemoveImport(mainDict, lines, importIndex)
                }
                if (item != null) remaining++
                i++
            }
            if (remaining == 0) return false
        }
        writeBack(mainDict, lines)
        return true
    }

    private fun finishRemoveImport(
        mainDict: File,
        lines: MutableList<String>,
        importIndex: Int,
    ): Boolean {
        // If that was the only entry, the bare import_tables key would be a
        // null node; drop it so the header stays valid.
        val headerEnd = lines.indexOfFirst { it.trim() == "..." }
            .takeIf { it >= 0 } ?: lines.size
        var hasMore = false
        var i = importIndex + 1
        while (i < headerEnd &&
            (lines[i].startsWith(" ") || lines[i].startsWith("\t") || lines[i].isBlank())
        ) {
            if (lines[i].trimStart().startsWith("-")) hasMore = true
            i++
        }
        if (!hasMore) lines.removeAt(importIndex)
        writeBack(mainDict, lines)
        return true
    }

    /**
     * Moves [file] into the trash folder as `<name>.dict.yaml.<epochMs>`.
     * Returns the trash file, or null when the move failed.
     */
    fun trashDict(
        file: File,
        userDir: File = UserDataManager.userDataDir,
        nowMs: Long = System.currentTimeMillis(),
    ): File? {
        val trashDir = File(userDir, TRASH_DIR_NAME)
        if (!trashDir.exists() && !trashDir.mkdirs()) return null
        var dest = File(trashDir, "${file.name}.$nowMs")
        var counter = 1
        while (dest.exists()) {
            dest = File(trashDir, "${file.name}.${nowMs + counter}")
            counter++
        }
        return if (file.renameTo(dest)) dest else null
    }

    /** Dictionaries currently in the trash, newest first. */
    fun listTrash(userDir: File = UserDataManager.userDataDir): List<TrashInfo> {
        val trashDir = File(userDir, TRASH_DIR_NAME)
        val files = trashDir.listFiles { file -> file.isFile }?.toList() ?: return emptyList()
        return files.mapNotNull { file ->
            val deletedAt = file.name.substringAfterLast('.').toLongOrNull()
                ?: return@mapNotNull null
            val original = file.name.removeSuffix(".$deletedAt")
            if (!original.endsWith(".dict.yaml")) return@mapNotNull null
            TrashInfo(
                name = original.removeSuffix(".dict.yaml"),
                file = file,
                sizeBytes = file.length(),
                deletedAtMs = deletedAt,
            )
        }.sortedByDescending { it.deletedAtMs }
    }

    /**
     * Moves a trashed dictionary back into the user data directory.
     * Returns false when a file with that name already exists there.
     */
    fun restoreTrash(
        trash: TrashInfo,
        userDir: File = UserDataManager.userDataDir,
    ): Boolean {
        val dest = File(userDir, "${trash.name}.dict.yaml")
        if (dest.exists()) return false
        return trash.file.renameTo(dest)
    }

    /** Permanently deletes one trashed dictionary. */
    fun deleteTrash(trash: TrashInfo): Boolean = trash.file.delete()

    /** Permanently deletes every trashed dictionary. Returns the count. */
    fun purgeTrash(userDir: File = UserDataManager.userDataDir): Int = listTrash(userDir).count { it.file.delete() }

    /** Deletes trashed dictionaries older than the retention window. */
    fun cleanupOldTrash(
        userDir: File = UserDataManager.userDataDir,
        nowMs: Long = System.currentTimeMillis(),
    ): Int = listTrash(userDir)
        .filter { nowMs - it.deletedAtMs > TRASH_RETENTION_MS }
        .count { it.file.delete() }

    private fun writeBack(file: File, lines: List<String>) {
        file.copyTo(File(file.parentFile, "${file.name}.bak"), overwrite = true)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(lines.joinToString("\n") + "\n")
        check(tmp.renameTo(file)) { "Failed to update ${file.name}" }
    }

    private fun dictFiles(userDir: File): List<File> = userDir.listFiles { file -> file.isFile && file.name.endsWith(".dict.yaml") }
        ?.toList() ?: emptyList()

    private fun headerLines(file: File): List<String> = runCatching {
        file.bufferedReader().useLines { lines ->
            lines.takeWhile { it.trim() != "..." }.take(200).toList()
        }
    }.getOrDefault(emptyList())

    private fun headerValue(file: File, key: String): String? = headerLines(file)
        .firstOrNull { it.trimStart().startsWith("$key:") }
        ?.substringAfter(':')?.trim()?.trim('"', '\'')
        ?.takeIf { it.isNotEmpty() }

    private fun importTables(file: File): List<String> {
        val header = headerLines(file)
        val index = header.indexOfFirst { it.trimStart().startsWith("import_tables:") }
        if (index < 0) return emptyList()
        val inline = header[index].substringAfter("import_tables:").trim()
        if (inline.startsWith("[")) {
            return inline.trim('[', ']')
                .split(',').map { it.trim().trim('"', '\'') }
                .filter { it.isNotEmpty() }
        }
        return header.subList(index + 1, header.size)
            .takeWhile { it.startsWith(" ") || it.startsWith("\t") || it.isBlank() }
            .mapNotNull { line ->
                line.trim().takeIf { it.startsWith("-") }
                    ?.removePrefix("-")?.substringBefore(" #")?.trim()
                    ?.trim('"', '\'')
            }
    }

    /**
     * Maps each dictionary named by a `*.schema.yaml` to the display names
     * (`schema: name:`) of the schemas using it, so the list can show
     * "五笔86" instead of the bare id "wubi86" like the schema picker does.
     */
    private fun schemaDisplayNames(userDir: File): Map<String, List<String>> {
        val schemas = userDir.listFiles { file ->
            file.isFile && file.name.endsWith(".schema.yaml")
        }?.sortedBy { it.name } ?: return emptyMap()
        val names = mutableMapOf<String, MutableList<String>>()
        for (schema in schemas) {
            runCatching {
                var displayName: String? = null
                val dicts = mutableListOf<String>()
                var inSchemaBlock = false
                schema.bufferedReader().useLines { lines ->
                    lines.take(1000).forEach { line ->
                        val trimmed = line.trim()
                        when {
                            line.startsWith("schema:") -> inSchemaBlock = true

                            inSchemaBlock && line.isNotEmpty() &&
                                !line.startsWith(" ") && !line.startsWith("\t") ->
                                inSchemaBlock = false
                        }
                        if (inSchemaBlock && displayName == null &&
                            trimmed.startsWith("name:")
                        ) {
                            displayName = trimmed.substringAfter(':')
                                .substringBefore(" #").trim().trim('"', '\'')
                                .takeIf { it.isNotEmpty() }
                        }
                        if (trimmed.startsWith("dictionary:")) {
                            trimmed.substringAfter(':').substringBefore(" #")
                                .trim().trim('"', '\'')
                                .takeIf { it.isNotEmpty() }
                                ?.let { dicts += it }
                        }
                    }
                }
                dicts.forEach { dict ->
                    val list = names.getOrPut(dict) { mutableListOf() }
                    val label = displayName
                    if (label != null && label !in list) list += label
                }
            }
        }
        return names
    }
}
