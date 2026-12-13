package com.mido.gtasa.modmanager

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ArchivePreview(
    val mainEntries: Int,
    val patchEntries: Int,
    val modFiles: Int,
    val replaceMain: Int,
    val replacePatch: Int,
    val additions: Int,
    val changes: List<ArchiveChange>,
)

data class ArchiveChange(
    val path: String,
    val replaceMain: Boolean,
    val replacePatch: Boolean,
    val additionTarget: String?,
)

data class ObbInputs(val main: Uri, val patch: Uri, val mod: ModSource, val outputTree: Uri, val newFilesTarget: String)
data class ObbResult(
    val mainName: String,
    val patchName: String,
    val preview: ArchivePreview,
    val warnings: List<String>,
)

object ObbMerger {
    private const val ZIP32_LIMIT = 0xffff_ffffL

    fun preview(context: Context, inputs: ObbInputs): ArchivePreview {
        val main = scanArchive(context, inputs.main)
        val patch = scanArchive(context, inputs.patch)
        val mods = if (inputs.mod.isTree) ModAnalyzer.listTree(context.contentResolver, inputs.mod.uri)
        else ModAnalyzer.listArchive(context.contentResolver, inputs.mod.uri)
        require(mods.isNotEmpty()) { "The selected mod contains no files." }
        val duplicatePaths = mods.groupingBy { it.path }.eachCount().filterValues { it > 1 }.keys
        require(duplicatePaths.isEmpty()) { "Duplicate mod path: ${duplicatePaths.first()}" }
        val baseFiles = main.files + patch.files
        val baseFileSet = baseFiles.toSet()
        val baseDirectories = main.directories + patch.directories
        val modPathSet = mods.map { it.path }.toSet()
        val structuralConflicts = mods.map { it.path }.filter { it in baseDirectories || hasPathParent(it, baseFileSet) } +
            baseFiles.filter { hasPathParent(it, modPathSet) }
        require(structuralConflicts.isEmpty()) {
            "Mod files conflict with OBB file/folder structure: ${structuralConflicts.take(8).joinToString()}"
        }

        private fun hasPathParent(path: String, candidates: Set<String>): Boolean {
            var separator = path.indexOf('/')
            while (separator >= 0) {
                if (path.substring(0, separator) in candidates) return true
                separator = path.indexOf('/', separator + 1)
            }
            return false
        }
        val all = main.paths + patch.paths
        val additions = mods.map { it.path }.filterNot(all::contains)
        return ArchivePreview(
            mainEntries = main.paths.size,
            patchEntries = patch.paths.size,
            modFiles = mods.size,
            replaceMain = mods.count { it.path in main.paths },
            replacePatch = mods.count { it.path in patch.paths },
            additions = additions.size,
            changes = mods.sortedBy { it.path }.map { file ->
                val inMain = file.path in main.files
                val inPatch = file.path in patch.files
                ArchiveChange(
                    file.path,
                    inMain,
                    inPatch,
                    if (inMain || inPatch) null else inputs.newFilesTarget,
                )
            },
        )
    }

    fun merge(context: Context, inputs: ObbInputs): ObbResult {
        val preview = preview(context, inputs)
        val mainEntries = scanArchive(context, inputs.main)
        val patchEntries = scanArchive(context, inputs.patch)
        val mods = if (inputs.mod.isTree) ModAnalyzer.listTree(context.contentResolver, inputs.mod.uri)
        else ModAnalyzer.listArchive(context.contentResolver, inputs.mod.uri)
        val replacementMap = mods.associateBy { it.path }
        val additions = mods.map { it.path }.filterNot((mainEntries.paths + patchEntries.paths)::contains).toSet()
        val suffix = "${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}"
        val mainName = "main_merged_$suffix.obb"
        val patchName = "patch_merged_$suffix.obb"
        val mainPartialName = "$mainName.partial"
        val patchPartialName = "$patchName.partial"
        val mainOut = createUnique(context, inputs.outputTree, mainPartialName)
        var patchOut: Uri? = null
        try {
            patchOut = createUnique(context, inputs.outputTree, patchPartialName)
            writeArchive(context, inputs.main, mainOut, replacementMap,
                if (inputs.newFilesTarget == "main") additions else emptySet())
            writeArchive(context, inputs.patch, patchOut, replacementMap,
                if (inputs.newFilesTarget == "patch") additions else emptySet())
            val mainCheck = scanArchive(context, mainOut)
            val patchCheck = scanArchive(context, patchOut)
            val expectedMain = mainEntries.paths + if (inputs.newFilesTarget == "main") additions else emptySet()
            val expectedPatch = patchEntries.paths + if (inputs.newFilesTarget == "patch") additions else emptySet()
            require(mainCheck.paths == expectedMain) { "Main output verification failed." }
            require(patchCheck.paths == expectedPatch) { "Patch output verification failed." }
        } catch (error: Exception) {
            val cleanupFailures = mutableListOf<String>()
            listOfNotNull("main" to mainOut, patchOut?.let { "patch" to it }).forEach { (label, uri) ->
                try {
                    if (!DocumentsContract.deleteDocument(context.contentResolver, uri)) {
                        cleanupFailures += "$label output could not be deleted"
                    }
                } catch (cleanupError: Exception) {
                    cleanupFailures += "$label output cleanup failed: ${cleanupError.message ?: cleanupError.javaClass.simpleName}"
                }
            }
            if (cleanupFailures.isNotEmpty()) {
                throw IllegalStateException(
                    "${error.message}; incomplete files may remain: ${cleanupFailures.joinToString()}",
                    error,
                )
            }
            throw error
        }
        val warnings = mutableListOf<String>()
        val actualMainName = renameVerified(context, mainOut, mainName)
            ?: mainPartialName.also { warnings += "Storage provider could not rename the verified main output; it remains marked .partial." }
        val actualPatchName = renameVerified(context, patchOut!!, patchName)
            ?: patchPartialName.also { warnings += "Storage provider could not rename the verified patch output; it remains marked .partial." }
        return ObbResult(actualMainName, actualPatchName, preview, warnings)
    }

    private data class ArchiveListing(
        val paths: Set<String>,
        val files: Set<String>,
        val directories: Set<String>,
        val uncompressedBytes: Long,
    )

    private fun scanArchive(context: Context, uri: Uri): ArchiveListing {
        val paths = linkedSetOf<String>()
        val files = linkedSetOf<String>()
        val directories = linkedSetOf<String>()
        var totalBytes = 0L
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = safeRelativePath(entry.name.trimEnd('/'))
                    require(paths.add(name)) { "Duplicate path in archive: $name" }
                    if (entry.isDirectory) directories += name else files += name
                    var entryBytes = 0L
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = zip.read(buffer)
                        if (read < 0) break
                        entryBytes = Math.addExact(entryBytes, read.toLong())
                        totalBytes = Math.addExact(totalBytes, read.toLong())
                        require(entryBytes <= ZIP32_LIMIT && totalBytes <= ZIP32_LIMIT) {
                            "Archive exceeds this build's ZIP32 limit; ZIP64 output is not supported."
                        }
                    }
                    zip.closeEntry()
                }
            }
        } ?: error("Cannot open OBB archive.")
        require(paths.isNotEmpty()) { "Selected file is not a readable ZIP-compatible OBB archive." }
        return ArchiveListing(paths, files, directories, totalBytes)
    }

    private fun writeArchive(
        context: Context,
        source: Uri,
        destination: Uri,
        mods: Map<String, ModFile>,
        additions: Set<String>,
    ) {
        val written = hashSetOf<String>()
        context.contentResolver.openInputStream(source)?.use { input ->
            val rawOutput = context.contentResolver.openOutputStream(destination, "wt")
                ?: error("Cannot write output archive.")
            rawOutput.use { output ->
                ZipInputStream(input).use { zip ->
                    ZipOutputStream(output).use { out ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            val name = safeRelativePath(entry.name.trimEnd('/'))
                            require(written.add(name)) { "Duplicate path in archive: $name" }
                            val outputEntry = ZipEntry(if (entry.isDirectory) "$name/" else name)
                            if (entry.time >= 0) outputEntry.time = entry.time
                            if (entry.comment != null) outputEntry.comment = entry.comment
                            outputEntry.method = ZipEntry.DEFLATED
                            out.putNextEntry(outputEntry)
                            val replacement = mods[name]
                            if (!entry.isDirectory && replacement != null) {
                                while (zip.read(buffer) != -1) Unit
                                replacement.copyTo(context, out)
                            } else if (!entry.isDirectory) {
                                zip.copyTo(out, BUFFER_SIZE)
                            }
                            out.closeEntry()
                            zip.closeEntry()
                        }
                        additions.sorted().forEach { path ->
                            val mod = mods[path] ?: error("Missing mod file: $path")
                            require(written.add(path)) { "Duplicate output path: $path" }
                            out.putNextEntry(ZipEntry(path))
                            mod.copyTo(context, out)
                            out.closeEntry()
                        }
                        out.finish()
                    }
                }
            }
        } ?: error("Cannot open OBB archive.")
    }

    private fun createUnique(context: Context, tree: Uri, desiredName: String): Uri {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return DocumentsContract.createDocument(context.contentResolver, parent, "application/octet-stream", desiredName)
            ?: error("Cannot create output file $desiredName")
    }

    private fun renameVerified(context: Context, uri: Uri, name: String): String? =
        try {
            DocumentsContract.renameDocument(context.contentResolver, uri, name)?.let { name }
        } catch (_: Exception) {
            null
        }
}
