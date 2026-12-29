/*
 * SPDX-FileCopyrightText: 2026 TheHMBB
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.worker

import com.osfans.trime.core.data.DataManager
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

    // base.dict.yaml carries ~1900 comment lines before its header;
    // a 200-line cap hid its version and any import_tables below.
    private const val MAX_HEADER_LINES = 5_000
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
        /** True when the current update setup actually updates this file. */
        val autoUpdated: Boolean,
        /**
         * True when the built-in preset owns this file (preset mode,
         * no custom addresses): the Wubi supplement may be
         * referenced/unreferenced but not deleted, the pinyin data
         * and essay.txt are read-only here. In custom-address mode
         * nothing is preset-managed and every file is the user's.
         */
        val presetManaged: Boolean = false,
        /** False for essay.txt, which is data but not a dictionary. */
        val isDictionary: Boolean = true,
        /** Schema ids naming this dictionary directly. */
        val schemaIds: List<String> = emptyList(),
    ) {
        /** Main dictionaries are load-bearing: never offer to delete them. */
        val isMain: Boolean get() = usedBySchema
    }

    /** One dictionary sitting in the trash folder. */
    data class TrashInfo(
        /** Dictionary name, with cn_dicts/ prefix for subfolder files. */
        val name: String,
        /** Path relative to the user directory it restores to. */
        val originalPath: String,
        val file: File,
        val sizeBytes: Long,
        val deletedAtMs: Long,
    )

    /** First downloaded-but-unimported custom dictionary name, if any. */
    fun unreferencedDict(customFileNames: Set<String>): String? {
        val userDir = UserDataManager.userDataDir
        for (fileName in customFileNames) {
            val name = fileName.removeSuffix(".dict.yaml")
            if (!File(userDir, fileName).exists()) continue
            val referenced = dictFiles(userDir).any { file ->
                file.name != fileName && importTables(file).contains(name)
            }
            if (!referenced) return name
        }
        return null
    }

    /** Main dictionaries the user can import into (all except the dict itself). */
    fun mainDictCandidates(dictName: String): List<File> = dictFiles(UserDataManager.userDataDir)
        .filter { it.name != "$dictName.dict.yaml" }
        .sortedBy { it.name }

    /**
     * All installed dictionaries with reference status, main ones
     * first. [autoFileNames] are the paths (relative to the user
     * directory) the current update setup actually downloads;
     * [presetFileNames] are the paths the built-in preset owns.
     * The two are kept apart: a custom download and a preset file
     * can share a name, but only the preset one is read-only.
     */
    fun listDicts(
        autoFileNames: Set<String>,
        presetFileNames: Set<String> = emptySet(),
        userDir: File = UserDataManager.userDataDir,
    ): List<DictInfo> {
        val files = dictFiles(userDir)
        val importsByFile = files.associateWith { importTables(it) }
        val schemaRefs = schemaDictRefs(userDir)
        val schemaNames = schemaRefs.mapValues { it.value.labels }
        val schemaDicts = schemaNames.keys
        fun referencedBy(name: String): List<String> = files
            .filter { importsByFile[it]?.contains(name) == true }
            .map { it.name.removeSuffix(".dict.yaml") }
            .sorted()
        val rootInfos = files.map { file ->
            val name = file.name.removeSuffix(".dict.yaml")
            DictInfo(
                name = name,
                displayName = schemaNames[name]?.firstOrNull() ?: name,
                file = file,
                sizeBytes = file.length(),
                version = headerValue(file, "version"),
                referencedBy = referencedBy(name).filter { it != name },
                usedBySchema = name in schemaDicts,
                autoUpdated = file.name in autoFileNames,
                presetManaged = file.name in presetFileNames,
                schemaIds = schemaRefs[name]?.schemaIds ?: emptyList(),
            )
        }
        val pinyinFiles = File(userDir, "cn_dicts")
            .listFiles { file -> file.isFile && file.name.endsWith(".dict.yaml") }
            ?.sortedBy { it.name } ?: emptyList()
        val pinyinInfos = pinyinFiles.map { file ->
            val name = "cn_dicts/" + file.name.removeSuffix(".dict.yaml")
            DictInfo(
                name = name,
                displayName = schemaNames[name]?.firstOrNull() ?: name,
                file = file,
                sizeBytes = file.length(),
                version = headerValue(file, "version"),
                referencedBy = referencedBy(name),
                usedBySchema = name in schemaDicts,
                autoUpdated = "$name.dict.yaml" in autoFileNames,
                presetManaged = "$name.dict.yaml" in presetFileNames,
                schemaIds = schemaRefs[name]?.schemaIds ?: emptyList(),
            )
        }
        // essay.txt is preset data too; show it (read-only) whenever
        // the preset owns it, so its update status is visible like
        // the dictionaries'. In custom mode it is not listed.
        val essayFile = File(userDir, "essay.txt")
        val essayInfos = if (essayFile.isFile && "essay.txt" in presetFileNames) {
            listOf(
                DictInfo(
                    name = "essay",
                    displayName = "essay",
                    file = essayFile,
                    sizeBytes = essayFile.length(),
                    version = null,
                    referencedBy = emptyList(),
                    usedBySchema = false,
                    autoUpdated = "essay.txt" in autoFileNames,
                    presetManaged = true,
                    isDictionary = false,
                ),
            )
        } else {
            emptyList()
        }
        return (rootInfos + pinyinInfos + essayInfos).sortedWith(
            compareByDescending<DictInfo> { it.isMain && !it.presetManaged }
                .thenByDescending { it.presetManaged }
                .thenByDescending { it.referencedBy.isNotEmpty() }
                .thenBy { it.name },
        )
    }

    /** Dictionary names a schema uses directly (main/tool dictionaries). */
    fun schemaDictionaryNames(userDir: File = UserDataManager.userDataDir): Set<String> = schemaDisplayNames(userDir).keys

    /**
     * Adds [dictName] to [mainDict]'s import_tables, preserving the
     * existing header format. Returns false when already imported.
     */
    fun addImport(mainDict: File, dictName: String): Boolean {
        val parent = mainDict.parentFile ?: return false
        val inCnDicts = parent.name == "cn_dicts"
        val userDir = if (inCnDicts) parent.parentFile ?: return false else parent
        val mainName = if (inCnDicts) {
            "cn_dicts/" + mainDict.name.removeSuffix(".dict.yaml")
        } else {
            mainDict.name.removeSuffix(".dict.yaml")
        }
        if (dictName == mainName) return false
        if (importTables(mainDict).contains(dictName)) return false
        if (wouldCreateCycle(userDir, mainName, dictName)) return false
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
                val items = parseInlineList(inline)
                val comment = inline.substringAfter(" #", "").trim()
                val suffix = if (comment.isNotEmpty()) " # $comment" else ""
                lines[importIndex] =
                    "import_tables: [${(items + dictName).joinToString(", ")}]$suffix"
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
            val items = parseInlineList(inline).filter { it != dictName }
            if (items.isEmpty()) {
                lines.removeAt(importIndex)
            } else {
                val comment = inline.substringAfter(" #", "").trim()
                val suffix = if (comment.isNotEmpty()) " # $comment" else ""
                lines[importIndex] =
                    "import_tables: [${items.joinToString(", ")}]$suffix"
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
     * Which schema family a dictionary most likely belongs to,
     * for recommending where a downloaded dictionary should be
     * referenced: English entries are ASCII words, Wubi codes are
     * at most four letters and pinyin codes routinely run longer.
     * English is judged by entry text first, since its long word
     * codes would otherwise read as pinyin. Null when too few
     * entries could be sampled to tell.
     */
    fun dictFamily(file: File): String? {
        var sampled = 0
        var longCodes = 0
        var englishTexts = 0
        var inEntries = false
        runCatching {
            file.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (!inEntries) {
                        if (line.trim() == "...") inEntries = true
                        continue
                    }
                    if (line.isBlank() || line.startsWith("#")) continue
                    val columns = line.split('\t')
                    val code = columns.getOrNull(1)?.trim() ?: continue
                    if (code.isEmpty()) continue
                    sampled++
                    if (code.length > 4) longCodes++
                    val text = columns[0].trim()
                    if (text.any { it in 'a'..'z' || it in 'A'..'Z' } &&
                        text.all {
                            it.code < 128 &&
                                (it.isLetter() || it == '\'' || it == ' ' || it == '-')
                        }
                    ) {
                        englishTexts++
                    }
                    if (sampled >= 200) break
                }
            }
        }
        if (sampled < 20) return null
        if (englishTexts * 2 > sampled) return "english"
        return if (longCodes * 4 > sampled) "pinyin" else "wubi"
    }

    /**
     * True when referencing [dictName] into [mainName] would close
     * an import cycle (the dictionary already imports the main
     * dictionary, directly or through a chain).
     */
    fun wouldCreateCycle(userDir: File, mainName: String, dictName: String): Boolean {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque(listOf(dictName))
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == mainName) return true
            if (!visited.add(current)) continue
            val file = File(userDir, "$current.dict.yaml")
            if (file.isFile) queue.addAll(importTables(file))
        }
        return false
    }

    /**
     * Removes [dictName] from every referencing dictionary, or
     * from none of them: on any failure the already-rewritten
     * headers are restored from snapshots.
     */
    fun removeImportFromAll(
        userDir: File,
        referencedBy: List<String>,
        dictName: String,
    ): Boolean {
        val mains = referencedBy.map { File(userDir, "$it.dict.yaml") }
        val snapshots = mains.associateWith { runCatching { it.readBytes() }.getOrNull() }
        val ok = runCatching {
            mains.all { removeImport(it, dictName) }
        }.getOrDefault(false)
        if (!ok) restoreSnapshots(snapshots)
        return ok
    }

    /**
     * Unreferences and trashes a dictionary as one operation: if
     * the trash move fails, the references are put back.
     */
    fun deleteDict(
        userDir: File,
        file: File,
        referencedBy: List<String>,
        dictName: String,
    ): Boolean {
        val mains = referencedBy.map { File(userDir, "$it.dict.yaml") }
        val snapshots = mains.associateWith { runCatching { it.readBytes() }.getOrNull() }
        val ok = runCatching {
            mains.all { removeImport(it, dictName) } &&
                trashDict(file, userDir) != null
        }.getOrDefault(false)
        if (!ok) restoreSnapshots(snapshots)
        return ok
    }

    private fun restoreSnapshots(snapshots: Map<File, ByteArray?>) {
        for ((file, bytes) in snapshots) {
            if (bytes == null) continue
            runCatching {
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) tmp.delete()
            }
        }
    }

    /**
     * Moves [file] into the trash folder as
     * `<relative path with / encoded>.dict.yaml.<epochMs>` so a
     * cn_dicts/ file restores to cn_dicts/, not the root.
     * Returns the trash file, or null when the move failed.
     */
    fun trashDict(
        file: File,
        userDir: File = UserDataManager.userDataDir,
        nowMs: Long = System.currentTimeMillis(),
    ): File? {
        val trashDir = File(userDir, TRASH_DIR_NAME)
        if (!trashDir.exists() && !trashDir.mkdirs()) return null
        val relative = runCatching {
            file.relativeTo(userDir).path.replace(File.separatorChar, '/')
        }.getOrDefault(file.name)
        val encoded = relative.replace("/", "%2F")
        var dest = File(trashDir, "$encoded.$nowMs")
        var counter = 1
        while (dest.exists()) {
            dest = File(trashDir, "$encoded.${nowMs + counter}")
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
                .replace("%2F", "/")
            if (!original.endsWith(".dict.yaml") && original != "essay.txt") {
                return@mapNotNull null
            }
            TrashInfo(
                name = original.removeSuffix(".dict.yaml").removeSuffix(".txt"),
                originalPath = original,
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
        val dest = File(userDir, trash.originalPath)
        if (dest.exists()) return false
        dest.parentFile?.mkdirs()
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
        try {
            tmp.writeText(lines.joinToString("\n") + "\n")
            check(tmp.renameTo(file)) { "Failed to update ${file.name}" }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun dictFiles(userDir: File): List<File> = userDir.listFiles { file -> file.isFile && file.name.endsWith(".dict.yaml") }
        ?.toList() ?: emptyList()

    private fun headerLines(file: File): List<String> = runCatching {
        file.bufferedReader().useLines { lines ->
            lines.takeWhile { it.trim() != "..." }.take(MAX_HEADER_LINES).toList()
        }
    }.getOrDefault(emptyList())

    private fun headerValue(file: File, key: String): String? = headerLines(file)
        .firstOrNull { it.trimStart().startsWith("$key:") }
        ?.substringAfter(':')?.trim()?.trim('"', '\'')
        ?.takeIf { it.isNotEmpty() }

    fun importTables(file: File): List<String> {
        val header = headerLines(file)
        val index = header.indexOfFirst { it.trimStart().startsWith("import_tables:") }
        if (index < 0) return emptyList()
        val inline = header[index].substringAfter("import_tables:").trim()
        if (inline.startsWith("[")) return parseInlineList(inline)
        return header.subList(index + 1, header.size)
            .takeWhile { it.startsWith(" ") || it.startsWith("\t") || it.isBlank() }
            .mapNotNull { line ->
                line.trim().takeIf { it.startsWith("-") }
                    ?.removePrefix("-")?.substringBefore(" #")?.trim()
                    ?.trim('"', '\'')
            }
    }

    /** `[a, b] # comment` -> [a, b]; the comment is not an entry. */
    private fun parseInlineList(inline: String): List<String> = inline.substringBefore(" #").trim().trim('[', ']')
        .split(',').map { it.trim().trim('"', '\'') }
        .filter { it.isNotEmpty() }

    /**
     * Maps each dictionary named by a `*.schema.yaml` to a display
     * name. A dictionary whose id matches a schema id takes that
     * schema's own name (pinyin_simp -> 袖珍简化字拼音, even though
     * the Wubi schema also references it for reverse lookup);
     * otherwise it takes the name of a schema referencing it.
     * Without the own-name preference, auxiliary dictionaries show
     * up under the main schema's name and the list has duplicates.
     */
    // Labels and schema ids for one dictionary named by schemas.
    data class SchemaDictRef(val labels: List<String>, val schemaIds: List<String>)

    private fun schemaDisplayNames(userDir: File): Map<String, List<String>> = schemaDictRefs(userDir).mapValues { it.value.labels }

    private fun schemaDictRefs(userDir: File): Map<String, SchemaDictRef> {
        // Shared data too: pinyin_simp's schema lives there, and
        // without it the dictionary inherits the Wubi schema name
        // from the reverse-lookup reference. User files win.
        val sharedDir = runCatching { DataManager.sharedDataDir }.getOrNull()
        // .custom.yaml too: a patch can point a schema at another
        // dictionary (translator/dictionary), and that dictionary
        // is just as load-bearing as one named in the schema file.
        val schemas = listOfNotNull(sharedDir, userDir).flatMap { dir ->
            dir.listFiles { file ->
                file.isFile && (
                    file.name.endsWith(".schema.yaml") ||
                        file.name.endsWith(".custom.yaml")
                    )
            }?.sortedBy { it.name } ?: emptyList()
        }
        val ownNames = mutableMapOf<String, String>()
        val referencedBy = mutableMapOf<String, MutableList<String>>()
        val schemaIdsByDict = mutableMapOf<String, MutableList<String>>()
        for (schema in schemas) {
            runCatching {
                val schemaId = schema.name
                    .removeSuffix(".schema.yaml")
                    .removeSuffix(".custom.yaml")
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
                        // translator/dictionary: is the patch form
                        // used in .custom.yaml files.
                        val dictionaryValue = when {
                            trimmed.startsWith("dictionary:") ->
                                trimmed.substringAfter(':')

                            trimmed.contains("/dictionary:") ->
                                trimmed.substringAfter("/dictionary:")

                            else -> null
                        }
                        dictionaryValue?.substringBefore(" #")
                            ?.trim()?.trim('"', '\'')
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { dicts += it }
                    }
                }
                if (displayName != null) ownNames[schemaId] = displayName
                // A .custom.yaml carries no display name; its
                // dictionaries are labelled by the schema id for
                // now and upgraded to the schema's own name below
                // when that schema file is also present.
                val label = displayName ?: schemaId
                dicts.forEach { dict ->
                    val list = referencedBy.getOrPut(dict) { mutableListOf() }
                    if (label !in list) list += label
                    val ids = schemaIdsByDict.getOrPut(dict) { mutableListOf() }
                    if (schemaId !in ids) ids += schemaId
                }
            }
        }
        val names = mutableMapOf<String, SchemaDictRef>()
        for ((dict, labels) in referencedBy) {
            val resolved = ownNames[dict]?.let { listOf(it) }
                ?: labels.map { ownNames[it] ?: it }.distinct()
            names[dict] = SchemaDictRef(
                labels = resolved,
                schemaIds = schemaIdsByDict[dict] ?: emptyList(),
            )
        }
        return names
    }
}
