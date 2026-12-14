package com.mido.gtasa.modmanager

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

data class InstalledFile(val path: String, val backup: String?)
data class InstalledMod(
    val id: String,
    val name: String,
    val tree: String,
    val installedAt: Long,
    val enabled: Boolean,
    val files: List<InstalledFile>,
    val installed: Boolean = true,
    val operationKey: String? = null,
)

class InstallManager(private val context: Context) {
    private val preferences = context.getSharedPreferences("installed_mods", Context.MODE_PRIVATE)
    private val backupRoot = File(context.noBackupFilesDir, "mod-backups").apply { mkdirs() }

    fun all(): List<InstalledMod> {
        val array = JSONArray(preferences.getString("records", "[]"))
        return (0 until array.length()).map { index ->
            val value = array.getJSONObject(index)
            val files = value.getJSONArray("files")
            InstalledMod(
                id = value.getString("id"),
                name = value.getString("name"),
                tree = value.getString("tree"),
                installedAt = value.getLong("installedAt"),
                enabled = value.optBoolean("enabled", true),
                installed = value.optBoolean("installed", true),
                files = (0 until files.length()).map { fileIndex ->
                    val file = files.getJSONObject(fileIndex)
                    InstalledFile(file.getString("path"), file.optString("backup").takeIf { it.isNotEmpty() })
                },
                operationKey = value.optString("operationKey").takeIf(String::isNotEmpty),
            )
        }
    }

    fun backupsBytes(): Long = backupRoot.walkTopDown().filter(File::isFile).sumOf { it.length() }

    fun install(
        report: CompatibilityReport,
        tree: Uri,
        log: (String) -> Unit = {},
        progress: OperationProgress = NoOperationProgress,
        operationKey: String? = null,
    ): InstalledMod {
        require(report.files.isNotEmpty()) { "No files to install." }
        val all = all().toMutableList()
        val interrupted = operationKey?.let { key -> all.firstOrNull { it.operationKey == key } }
        if (interrupted != null) {
            require(interrupted.tree == tree.toString()) { "Interrupted install destination changed; refusing recovery." }
            interrupted.files.asReversed().forEach { file ->
                progress.checkpoint()
                restorePath(context, tree, file, interrupted.enabled, progress)
            }
            val interruptedIndex = all.indexOfFirst { it.id == interrupted.id }
            all[interruptedIndex] = interrupted.copy(enabled = false, installed = false, operationKey = null)
            save(all)
            logEvent("Recovered an interrupted installation of ${interrupted.name}; retained its backups.")
        }
        val id = UUID.randomUUID().toString()
        val modName = report.modName.ifBlank { "GTA SA mod" }
        val mod = InstalledMod(
            id, modName, tree.toString(), System.currentTimeMillis(), true, emptyList(),
            installed = false, operationKey = operationKey,
        )
        val pathsOwned = all.filter { it.installed && it.tree == tree.toString() }
            .flatMap { it.files }.map { it.path.lowercase(Locale.ROOT) }.toSet()
        val duplicatePaths = report.files.map { it.path.lowercase(Locale.ROOT) }
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        require(duplicatePaths.isEmpty()) { "Duplicate paths prevent safe installation: ${duplicatePaths.first()}" }
        require(report.files.none { it.path.lowercase(Locale.ROOT) in pathsOwned }) {
            "Another installed mod owns one or more matching paths. Uninstall that mod first."
        }
        all += mod
        save(all)

        val recorded = mutableListOf<InstalledFile>()
        val totalBytes = report.files.sumOf { it.size }
        var completedBytes = 0L
        try {
            report.files.forEachIndexed { index, file ->
                progress.checkpoint()
                progress.update("Preparing ${file.path}", 5 + index * 90 / report.files.size, "${index + 1}/${report.files.size} files")
                val target = findPath(context, tree, file.path)
                val backup = target?.let {
                    val backupFile = File(backupRoot, "$id-${UUID.randomUUID()}.bak")
                    try {
                        context.contentResolver.openInputStream(it)?.use { input ->
                            backupFile.outputStream().use { output ->
                                copyWithProgress(input, output, progress) { copied ->
                                    reportInstallProgress(progress, file, index, report.files.size, completedBytes, totalBytes, copied,
                                        "Backing up ${file.path}")
                                }
                            }
                        } ?: error("Cannot back up ${file.path}")
                    } catch (error: Exception) {
                        backupFile.delete()
                        throw error
                    }
                    backupFile.absolutePath
                }
                val record = InstalledFile(file.path, backup)
                recorded += record
                replaceMod(all, id, mod.copy(files = recorded.toList()))
                val destination = target ?: createPath(context, tree, file.path)
                try {
                    context.contentResolver.openOutputStream(destination, "wt")?.use { output ->
                        file.copyTo(context, output, progress) { copied ->
                            reportInstallProgress(progress, file, index, report.files.size, completedBytes, totalBytes, copied,
                                "Installing ${file.path}")
                        }
                    } ?: error("Cannot write ${file.path}")
                } catch (error: Exception) {
                    restorePath(context, tree, record, enabled = true)
                    throw error
                }
                completedBytes = Math.addExact(completedBytes, file.size)
                progress.update("Installed ${file.path}", 5 + (index + 1) * 90 / report.files.size,
                    "${index + 1}/${report.files.size} files")
                logEvent("Installed file ${file.path}.")
                log("Installed ${file.path}${if (backup == null) " (new file)" else " (original backed up)"}")
            }
            val installed = mod.copy(files = recorded.toList(), installed = true)
            replaceMod(all, id, installed)
            progress.update("Installation complete", 100, "${recorded.size} files installed")
            logEvent("Installed ${installed.name} (${installed.files.size} files).")
            return installed
        } catch (error: Exception) {
            val rollbackErrors = mutableListOf<String>()
            recorded.asReversed().forEach { file ->
                runCatching { restorePath(context, tree, file, enabled = true) }
                    .onFailure { rollbackErrors += "${file.path}: ${it.message}" }
            }
            val index = all.indexOfFirst { it.id == id }
            if (index >= 0) {
                all[index] = mod.copy(
                    files = recorded.toList(),
                    enabled = rollbackErrors.isNotEmpty(),
                    installed = rollbackErrors.isNotEmpty(),
                )
            }
            save(all)
            if (rollbackErrors.isNotEmpty()) {
                logEvent("Install rollback needs attention for ${mod.name}: ${rollbackErrors.joinToString()}")
                throw IllegalStateException(
                    "${error.message}; rollback was incomplete: ${rollbackErrors.joinToString()}",
                    error,
                )
            }
            logEvent("Installation of ${mod.name} failed and was rolled back. Original backups were retained.")
            throw error
        }
    }

    fun uninstall(id: String, progress: OperationProgress = NoOperationProgress) {
        val all = all().toMutableList()
        val mod = all.firstOrNull { it.id == id } ?: error("Installed mod not found.")
        require(mod.installed) { "This mod is already uninstalled." }
        val shared = all.filter { it.id != id && it.installed && it.tree == mod.tree }
            .flatMap { it.files }.map { it.path.lowercase(Locale.ROOT) }.toSet()
        require(mod.files.none { it.path.lowercase(Locale.ROOT) in shared }) {
            "A file is shared with another installed mod. Ownership is ambiguous; no files were changed."
        }
        mod.files.asReversed().forEachIndexed { index, file ->
            progress.checkpoint()
            restorePath(context, Uri.parse(mod.tree), file, mod.enabled, progress)
            progress.update("Restored ${file.path}", 5 + (index + 1) * 90 / mod.files.size,
                "${index + 1}/${mod.files.size} files")
        }
        val index = all.indexOfFirst { it.id == id }
        all[index] = mod.copy(installed = false, enabled = false)
        save(all)
        logEvent("Uninstalled ${mod.name} and restored its original files.")
    }

    fun setEnabled(id: String, enabled: Boolean, progress: OperationProgress = NoOperationProgress) {
        val all = all().toMutableList()
        val index = all.indexOfFirst { it.id == id }
        require(index >= 0) { "Installed mod not found." }
        val mod = all[index]
        require(mod.installed) { "This mod is not installed." }
        if (mod.enabled == enabled) return
        val tree = Uri.parse(mod.tree)
        val moved = mutableListOf<Pair<String, Uri>>()
        try {
            mod.files.forEachIndexed { index, file ->
                progress.checkpoint()
                val currentPath = if (mod.enabled) file.path else "${file.path}.gtsam-disabled"
                val targetPath = if (enabled) file.path else "${file.path}.gtsam-disabled"
                val current = findPath(context, tree, currentPath) ?: error("Cannot locate $currentPath")
                if (findPath(context, tree, targetPath) != null && targetPath != currentPath) {
                    error("Cannot toggle ${file.path}; the destination path is already occupied.")
                }
                val renamed = DocumentsContract.renameDocument(context.contentResolver, current, targetPath.substringAfterLast('/'))
                    ?: error("This storage provider does not support safe rename for ${file.path}")
                moved += targetPath to renamed
                progress.update("${if (enabled) "Enabled" else "Disabled"} ${file.path}",
                    5 + (index + 1) * 90 / mod.files.size, "${index + 1}/${mod.files.size} files")
            }
        } catch (error: Exception) {
            moved.asReversed().forEach { (targetPath, uri) ->
                val previous = if (enabled) "${targetPath}.gtsam-disabled" else targetPath.removeSuffix(".gtsam-disabled")
                runCatching { DocumentsContract.renameDocument(context.contentResolver, uri, previous.substringAfterLast('/')) }
            }
            throw error
        }
        all[index] = mod.copy(enabled = enabled)
        save(all)
        logEvent("${if (enabled) "Enabled" else "Disabled"} ${mod.name}.")
    }

    fun restoreBackup(id: String, progress: OperationProgress = NoOperationProgress) {
        val mod = all().firstOrNull { it.id == id } ?: error("Backup record not found.")
        require(!mod.installed) { "Uninstall this mod before restoring its backup." }
        require(mod.files.any { it.backup != null }) { "This mod has no original-file backup." }
        val backups = mod.files.filter { it.backup != null }
        backups.forEachIndexed { index, file ->
            progress.checkpoint()
            val backup = requireNotNull(file.backup)
            val backupFile = File(backup)
            require(backupFile.isFile) { "Backup file is missing for ${file.path}." }
            val target = createPath(context, Uri.parse(mod.tree), file.path)
            context.contentResolver.openOutputStream(target, "wt")?.use { output ->
                backupFile.inputStream().use { input -> copyWithProgress(input, output, progress) }
            } ?: error("Cannot restore ${file.path}")
            progress.update("Restored ${file.path}", 5 + (index + 1) * 90 / backups.size,
                "${index + 1}/${backups.size} files")
        }
        logEvent("Restored the original-file backup for ${mod.name}.")
    }

    fun logs(): List<String> = context.getSharedPreferences("history", Context.MODE_PRIVATE)
        .getString("events", "").orEmpty().lineSequence().filter(String::isNotBlank).toList().reversed()

    fun recordEvent(message: String) = logEvent(message)

    private fun restorePath(
        context: Context,
        tree: Uri,
        file: InstalledFile,
        enabled: Boolean,
        progress: OperationProgress = NoOperationProgress,
    ) {
        val currentPath = if (enabled) file.path else "${file.path}.gtsam-disabled"
        val existing = findPath(context, tree, currentPath)
        if (file.backup == null) {
            existing?.let {
                check(DocumentsContract.deleteDocument(context.contentResolver, it)) {
                    "Cannot remove owned file ${file.path}."
                }
            }
            return
        }
        val backupFile = File(file.backup)
        require(backupFile.isFile) { "Backup is missing for ${file.path}; refusing to remove its installed file." }
        if (!enabled) {
            val original = findPath(context, tree, file.path)
            require(original == null || sameContent(context, original, backupFile, progress)) {
                "Cannot restore ${file.path}; another file now occupies its original path."
            }
            if (original != null) {
                existing?.let {
                    check(DocumentsContract.deleteDocument(context.contentResolver, it)) {
                        "Could not remove the disabled copy of ${file.path}."
                    }
                }
                return
            }
        }
        val target = if (enabled) existing ?: createPath(context, tree, file.path)
        else createPath(context, tree, file.path)
        target.let { uri ->
            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                backupFile.inputStream().use { input -> copyWithProgress(input, output, progress) }
            } ?: error("Cannot restore ${file.path}")
        }
        if (!enabled) existing?.let {
            check(DocumentsContract.deleteDocument(context.contentResolver, it)) {
                "Restored ${file.path}, but could not remove its disabled copy."
            }
        }
    }

    private fun sameContent(context: Context, uri: Uri, backup: File, progress: OperationProgress): Boolean {
        val input = context.contentResolver.openInputStream(uri) ?: return false
        input.use { current ->
            backup.inputStream().use { saved ->
                val a = ByteArray(BUFFER_SIZE)
                val b = ByteArray(BUFFER_SIZE)
                while (true) {
                    progress.checkpoint()
                    val readA = current.read(a)
                    val readB = saved.read(b)
                    if (readA != readB) return false
                    if (readA < 0) return true
                    for (index in 0 until readA) if (a[index] != b[index]) return false
                }
            }
        }
    }

    private fun reportInstallProgress(
        progress: OperationProgress,
        file: ModFile,
        fileIndex: Int,
        fileCount: Int,
        completedBytes: Long,
        totalBytes: Long,
        copiedBytes: Long,
        stage: String,
    ) {
        val withinFile = if (file.size > 0) copiedBytes.coerceAtMost(file.size) else 0L
        val fraction = if (totalBytes > 0) {
            ((completedBytes + withinFile) * 90 / totalBytes).toInt()
        } else {
            fileIndex * 90 / fileCount
        }
        progress.update(stage, 5 + fraction, file.path)
    }

    private fun replaceMod(all: MutableList<InstalledMod>, id: String, mod: InstalledMod) {
        val index = all.indexOfFirst { it.id == id }
        all[index] = mod
        save(all)
    }

    private fun save(mods: List<InstalledMod>) {
        val array = JSONArray()
        mods.forEach { mod ->
            val files = JSONArray()
            mod.files.forEach { file ->
                files.put(JSONObject().put("path", file.path).put("backup", file.backup ?: ""))
            }
            array.put(JSONObject().put("id", mod.id).put("name", mod.name).put("tree", mod.tree)
                .put("installedAt", mod.installedAt).put("enabled", mod.enabled).put("installed", mod.installed)
                .put("operationKey", mod.operationKey ?: "")
                .put("files", files))
        }
        check(preferences.edit().putString("records", array.toString()).commit()) { "Cannot persist installed-mod ownership." }
    }

    private fun logEvent(message: String) {
        val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)
        val existing = prefs.getString("events", "").orEmpty()
        prefs.edit().putString("events", (listOf("${System.currentTimeMillis()}|$message") + existing.lineSequence().take(199)).joinToString("\n")).apply()
    }

    companion object {
        fun findPath(context: Context, tree: Uri, path: String): Uri? {
            var parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val parts = safeRelativePath(path).split('/')
            parts.forEachIndexed { index, part ->
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
                val found = context.contentResolver.query(
                    children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null,
                )?.use { cursor ->
                    var result: Uri? = null
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == part) {
                            result = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                            break
                        }
                    }
                    result
                } ?: return null
                if (index < parts.lastIndex) {
                    if (!DocumentsContract.isDocumentUri(context, found)) return null
                    parent = found
                } else return found
            }
            return null
        }

        fun createPath(context: Context, tree: Uri, path: String): Uri {
            var parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val parts = safeRelativePath(path).split('/')
            parts.forEachIndexed { index, part ->
                val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
                val cursor = context.contentResolver.query(
                    childUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null,
                ) ?: error("Cannot read destination folder")
                val child = cursor.use { children ->
                    var found: Uri? = null
                    while (children.moveToNext()) {
                        if (children.getString(1) == part) {
                            found = DocumentsContract.buildDocumentUriUsingTree(tree, children.getString(0))
                            break
                        }
                    }
                    found
                }
                if (index == parts.lastIndex) return child ?: DocumentsContract.createDocument(
                    context.contentResolver, parent, mimeType(part), part,
                ) ?: error("Cannot create $part")
                parent = child ?: DocumentsContract.createDocument(
                    context.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, part,
                ) ?: error("Cannot create folder $part")
            }
            error("Invalid path")
        }

        private fun mimeType(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
    }
}
