package com.mido.gtasa.modmanager

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class ModSource(val uri: Uri, val isTree: Boolean)

data class ModFile(
    val path: String,
    val uri: Uri? = null,
    val archiveUri: Uri? = null,
    val size: Long = 0L,
) {
    fun copyTo(context: Context, output: java.io.OutputStream) {
        if (uri != null) {
            context.contentResolver.openInputStream(uri)?.use { it.copyTo(output, BUFFER_SIZE) }
                ?: error("Cannot open $path")
            return
        }
        val archive = archiveUri ?: error("Missing source for $path")
        val input = context.contentResolver.openInputStream(archive)
            ?: error("Cannot open mod archive")
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val normalized = safeRelativePath(entry.name.trimEnd('/'))
                if (!entry.isDirectory && normalized == path) {
                    zip.copyTo(output, BUFFER_SIZE)
                    while (zip.read() != -1) Unit
                    return
                }
                zip.closeEntry()
            }
        }
        error("Archive entry disappeared: $path")
    }

    fun open(context: Context): InputStream {
        if (uri != null) {
            return context.contentResolver.openInputStream(uri) ?: error("Cannot open $path")
        }
        val archive = archiveUri ?: error("Missing source for $path")
        val input = context.contentResolver.openInputStream(archive)
            ?: error("Cannot open mod archive")
        val zip = ZipInputStream(input)
        try {
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && safeRelativePath(entry.name.trimEnd('/')) == path) return zip
                zip.closeEntry()
            }
        } catch (error: Exception) {
            zip.close()
            throw error
        }
        zip.close()
        error("Archive entry disappeared: $path")
    }
}

data class Finding(val level: FindingLevel, val message: String)
enum class FindingLevel { CONFIRMED, POTENTIAL, UNKNOWN }
enum class RiskLevel { GREEN, YELLOW, RED }

data class CompatibilityReport(
    val modName: String,
    val files: List<ModFile>,
    val risk: RiskLevel,
    val findings: List<Finding>,
    val detectedMethods: Map<String, Int>,
    val totalBytes: Long,
)

object ModAnalyzer {
    private val knownExtensions = setOf(
        "dff", "txd", "col", "dat", "ide", "ipl", "img", "ifp", "wav", "mp3", "ogg",
        "adf", "anm", "csa", "cs", "lua", "asi", "cleo", "dll", "ini", "cfg", "xml", "txt",
        "json", "png", "jpg", "jpeg", "bmp", "fxp", "fxt", "so", "zip",
    )
    fun analyze(context: Context, source: ModSource, installedPaths: Set<String> = emptySet()): CompatibilityReport {
        val findings = mutableListOf<Finding>()
        val files = try {
            if (source.isTree) listTree(context.contentResolver, source.uri)
            else listArchive(context.contentResolver, source.uri)
        } catch (error: Exception) {
            val name = sourceName(context, source)
            return CompatibilityReport(
                name,
                emptyList(),
                RiskLevel.RED,
                listOf(Finding(FindingLevel.CONFIRMED, "File or archive validation failed: ${error.message ?: error.javaClass.simpleName}")),
                emptyMap(),
                0L,
            )
        }
        if (files.isEmpty()) findings += Finding(FindingLevel.CONFIRMED, "No files were found in the selected mod.")

        val seen = mutableSetOf<String>()
        val duplicates = files.map { it.path.lowercase(Locale.ROOT) }
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (duplicates.isNotEmpty()) {
            findings += Finding(FindingLevel.CONFIRMED, "Duplicate file paths: ${duplicates.take(8).joinToString()}")
        }
        val duplicateNames = files.map { it.path.substringAfterLast('/').lowercase(Locale.ROOT) }
            .groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (duplicateNames.isNotEmpty()) {
            findings += Finding(FindingLevel.POTENTIAL, "Repeated filenames in different folders: ${duplicateNames.take(8).joinToString()}")
        }
        val orderedPaths = files.map { it.path }.sorted()
        val pathSet = orderedPaths.toHashSet()
        val structuralConflicts = orderedPaths.filter { path -> hasPathParent(path, pathSet) }
        if (structuralConflicts.isNotEmpty()) {
            findings += Finding(FindingLevel.CONFIRMED, "A file path is also used as a parent folder: ${structuralConflicts.take(8).joinToString()}")
        }
        val installedPathSet = installedPaths.map { it.lowercase(Locale.ROOT) }.toSet()
        files.forEach { file ->
            if (!seen.add(file.path)) return@forEach
            val ext = file.path.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (ext.isEmpty() || ext !in knownExtensions) {
                findings += Finding(FindingLevel.POTENTIAL, "Unrecognized file type .$ext: ${file.path}")
            }
            if (file.path.lowercase(Locale.ROOT) in installedPathSet) {
                findings += Finding(FindingLevel.POTENTIAL, "Path overlaps an installed mod: ${file.path}")
            }
        }
        val textHints = files.filter {
            it.path.substringAfterLast('/').lowercase(Locale.ROOT) in
                setOf("readme.txt", "readme.md", "install.txt", "mod.ini", "manifest.json")
        }
        val metadata = textHints.take(4).joinToString(" ") { readSmallText(context, it) }.lowercase(Locale.ROOT)
        listOf("aml" to "AML", "cleo" to "CLEO", "mod loader" to "Mod Loader").forEach { (needle, name) ->
            if (needle in metadata) findings += Finding(FindingLevel.POTENTIAL, "Metadata mentions a $name dependency; verify it is installed.")
        }
        if (files.any { it.path.endsWith(".csa", true) || it.path.endsWith(".cs", true) } &&
            "cleo" !in metadata
        ) findings += Finding(FindingLevel.POTENTIAL, "CLEO scripts were detected, but a compatible CLEO dependency was not confirmed.")
        if (files.any { it.path.endsWith(".asi", true) || it.path.endsWith(".so", true) } &&
            "aml" !in metadata
        ) findings += Finding(FindingLevel.POTENTIAL, "Native plugin files were detected; AML / ABI requirements are unknown.")
        if (files.any { it.path.contains("android", true) } && "2.10" !in metadata) {
            findings += Finding(FindingLevel.POTENTIAL, "Android game-version compatibility is not stated.")
        }
        if ("2.10" !in metadata) {
            findings += Finding(FindingLevel.UNKNOWN, "Compatibility with GTA SA Android 2.10 Unprotected is not confirmed.")
        }
        if (textHints.isEmpty()) {
            findings += Finding(FindingLevel.UNKNOWN, "No readme or mod metadata was found; dependencies and game-version requirements are unknown.")
        }
        if (!("no original file" in metadata || "does not require original" in metadata)) {
            findings += Finding(FindingLevel.UNKNOWN, "Required original game-file availability is not checked.")
        }
        if (files.any { it.path.endsWith(".zip", true) }) {
            findings += Finding(FindingLevel.POTENTIAL, "Nested archives are listed but are not recursively inspected.")
        }
        if (files.any { it.path.endsWith(".img", true) }) {
            findings += Finding(FindingLevel.POTENTIAL, "IMG archive contents are not parsed; only the outer file is validated.")
        }
        val recognized = files.mapNotNull { ModHandlerRegistry.handler(it.path.substringAfterLast('.', ""))?.label }
            .groupingBy { it }.eachCount().toMutableMap()
        if (files.any { it.path.split('/').any { part -> part.equals("modloader", true) } } || "mod loader" in metadata) {
            recognized["Mod Loader package"] = files.count { it.path.contains("modloader", true) }.coerceAtLeast(1)
            findings += Finding(FindingLevel.POTENTIAL, "Mod Loader-style paths were detected; verify the loader version and expected folder layout.")
        }
        if (files.any { it.path.split('/').any { part -> part.equals("aml", true) } } || "aml" in metadata) {
            recognized["AML package"] = files.count { it.path.contains("aml", true) }.coerceAtLeast(1)
        }
        val risk = when {
            findings.any { it.level == FindingLevel.CONFIRMED } -> RiskLevel.RED
            findings.any { it.level == FindingLevel.POTENTIAL || it.level == FindingLevel.UNKNOWN } -> RiskLevel.YELLOW
            else -> RiskLevel.GREEN
        }
        return CompatibilityReport(
            modName = sourceName(context, source),
            files = files,
            risk = risk,
            findings = findings,
            detectedMethods = recognized,
            totalBytes = files.sumOf { it.size },
        )
    }

    fun listTree(resolver: ContentResolver, tree: Uri): List<ModFile> {
        val files = mutableListOf<ModFile>()
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        fun walk(folder: Uri, prefix: String, depth: Int) {
            require(depth <= 64) { "Folder nesting is too deep." }
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder))
            resolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE),
                null, null, null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val name = cursor.getString(1) ?: continue
                    require(name != "." && name != ".." && '/' !in name && '\\' !in name) { "Invalid filename: $name" }
                    val path = safeRelativePath(if (prefix.isEmpty()) name else "$prefix/$name")
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    if (cursor.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) walk(uri, path, depth + 1)
                    else {
                        require(files.size < 200_000) { "Folder contains too many files to scan safely." }
                        files += ModFile(path, uri = uri, size = if (cursor.isNull(3)) 0 else cursor.getLong(3))
                    }
                }
            } ?: error("Cannot read selected folder")
        }
        walk(root, "", 0)
        return files
    }

    fun listArchive(resolver: ContentResolver, archive: Uri): List<ModFile> {
        val files = mutableListOf<ModFile>()
        var totalBytes = 0L
        resolver.openInputStream(archive)?.use { raw ->
            ZipInputStream(raw).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val path = safeRelativePath(entry.name.trimEnd('/'))
                    if (!entry.isDirectory) {
                        var count = 0L
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            count = Math.addExact(count, n.toLong())
                            totalBytes = Math.addExact(totalBytes, n.toLong())
                            require(totalBytes <= 64L * 1024 * 1024 * 1024) {
                                "Archive expands beyond the 64 GiB safety limit."
                            }
                        }
                        require(files.size < 200_000) { "Archive contains too many files to scan safely." }
                        files += ModFile(path, archiveUri = archive, size = if (entry.size >= 0) entry.size else count)
                    }
                    zip.closeEntry()
                }
            }
        } ?: error("Cannot open selected archive")
        require(files.isNotEmpty()) { "Unsupported or corrupt archive. Select a readable ZIP package." }
        return files
    }

    private fun readSmallText(context: Context, file: ModFile): String = runCatching {
        file.open(context).use { input ->
            val buffer = ByteArray(32_768)
            val size = input.read(buffer)
            if (size <= 0) "" else String(buffer, 0, size, Charsets.UTF_8)
        }
    }.getOrDefault("")

    private fun sourceName(context: Context, source: ModSource): String {
        val uri = if (source.isTree) {
            runCatching {
                DocumentsContract.buildDocumentUriUsingTree(source.uri, DocumentsContract.getTreeDocumentId(source.uri))
            }.getOrDefault(source.uri)
        } else source.uri
        val displayName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return (displayName ?: uri.lastPathSegment ?: "Selected mod").substringAfterLast('/').substringBeforeLast('.')
    }
}

private fun hasPathParent(path: String, candidates: Set<String>): Boolean {
    var separator = path.indexOf('/')
    while (separator >= 0) {
        if (path.substring(0, separator) in candidates) return true
        separator = path.indexOf('/', separator + 1)
    }
    return false
}

fun safeRelativePath(value: String): String {
    val path = value.replace('\\', '/')
    require(
        path.isNotBlank() && !path.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(path) &&
            path.none { Character.isISOControl(it) } &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." }
    ) {
        "Unsafe archive path: $value"
    }
    return path
}

const val BUFFER_SIZE = 64 * 1024
