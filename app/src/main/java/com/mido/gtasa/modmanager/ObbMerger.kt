package com.mido.gtasa.modmanager

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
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
    val excludedFiles: List<String> = emptyList(),
)

data class ArchiveChange(
    val path: String,
    val replaceMain: Boolean,
    val replacePatch: Boolean,
    val additionTarget: String?,
)

data class ObbInputs(
    val main: Uri,
    val patch: Uri,
    val mod: ModSource,
    val outputTree: Uri,
    val newFilesTarget: String,
    val renameRules: List<RenameRule> = emptyList(),
    val progress: OperationProgress = NoOperationProgress,
    val textureVariant: TextureVariant? = null,
)
data class ObbResult(
    val mainName: String,
    val patchName: String,
    val preview: ArchivePreview,
    val warnings: List<String>,
)

object ObbMerger {
    private const val ZIP32_LIMIT = 0xffff_ffffL

    fun preview(context: Context, inputs: ObbInputs): ArchivePreview {
        return prepare(context, inputs).preview
    }

    private data class Plan(
        val main: ArchiveListing,
        val patch: ArchiveListing,
        val mods: List<ModFile>,
        val preview: ArchivePreview,
        val additions: Set<String>,
        val cacheDirectory: File?,
    )

    private fun prepare(context: Context, inputs: ObbInputs, materializeForWrite: Boolean = false): Plan {
        val progress = inputs.progress
        progress.update("Scanning main.obb", 0)
        val main = scanArchive(context, inputs.main, ProgressRange(progress, 0, 15), 0, 100, "Scanning main.obb")
        progress.update("Scanning patch.obb", 15)
        val patch = scanArchive(context, inputs.patch, ProgressRange(progress, 15, 30), 0, 100, "Scanning patch.obb")
        progress.update("Reading mod files", 30)
        val modReadProgress = ProgressRange(progress, 30, 45)
        val discovered = if (inputs.mod.isTree) {
            ModAnalyzer.listTree(context.contentResolver, inputs.mod.uri, modReadProgress)
        } else {
            ModAnalyzer.listArchive(context.contentResolver, inputs.mod.uri, modReadProgress)
        }
        require(discovered.isNotEmpty()) { "The selected mod contains no files." }
        val explicitlyRenamed = applyRenameRules(discovered, inputs.renameRules)
        val variantRenames = inputs.textureVariant?.let { textureVariantRenameRules(explicitlyRenamed, it) }.orEmpty()
        val renamed = applyRenameRules(explicitlyRenamed, variantRenames)
        val excluded = renamed.filter { ModDetector.classifyFile(it) != FileInstallKind.OBB_ASSET }
        val mods = renamed.filter { ModDetector.classifyFile(it) == FileInstallKind.OBB_ASSET }
        require(mods.isNotEmpty()) {
            if (excluded.any { ModDetector.classifyFile(it) == FileInstallKind.CLEO }) {
                "This mod contains CLEO scripts, not OBB files. Install those to the CLEO scripts folder instead."
            } else {
                "No OBB-compatible files were detected. The selected folder may be a CLEO, AML, or Mod Loader package."
            }
        }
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

        val all = main.paths + patch.paths
        val additions = mods.map { it.path }.filterNot(all::contains).toSet()
        val preview = ArchivePreview(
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
            excludedFiles = excluded.map { "${it.path} (${ModDetector.classifyFile(it).name})" },
        )
        progress.update("Mod structure analyzed", 48, "${mods.size} OBB files; ${excluded.size} routed elsewhere")
        val cacheId = if (materializeForWrite && !inputs.mod.isTree) java.util.UUID.randomUUID().toString() else null
        val filesForWrite = if (cacheId != null) {
            progress.update("Preparing mod files for OBB writing", 48)
            ModAnalyzer.materializeArchive(
                context, inputs.mod.uri, mods, cacheId, ProgressRange(progress, 48, 60),
            )
        } else mods
        if (materializeForWrite) progress.update("Mod files ready for OBB writing", 60)
        else progress.update("OBB preview ready", 100, "${mods.size} OBB files analyzed")
        return Plan(main, patch, filesForWrite, preview, additions,
            cacheId?.let { File(context.cacheDir, "mod-input-$it") })
    }

    fun merge(context: Context, inputs: ObbInputs): ObbResult {
        val plan = prepare(context, inputs, materializeForWrite = true)
        val preview = plan.preview
        val mainEntries = plan.main
        val patchEntries = plan.patch
        val mods = plan.mods
        val replacementMap = mods.associateBy { it.path }
        val additions = plan.additions
        val suffix = "${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}"
        val mainName = "main_merged_$suffix.obb"
        val patchName = "patch_merged_$suffix.obb"
        val mainPartialName = "$mainName.partial"
        val patchPartialName = "$patchName.partial"
        var mainOut: Uri? = null
        var patchOut: Uri? = null
        try {
            val mainOutput = createUnique(context, inputs.outputTree, mainPartialName)
            mainOut = mainOutput
            val patchOutput = createUnique(context, inputs.outputTree, patchPartialName)
            patchOut = patchOutput
            val mainMods = replacementMap.filterKeys {
                it in mainEntries.files || inputs.newFilesTarget == "main" && it in additions
            }
            val patchMods = replacementMap.filterKeys {
                it in patchEntries.files || inputs.newFilesTarget == "patch" && it in additions
            }
            inputs.progress.update("Writing main OBB copy", 60)
            writeArchive(context, inputs.main, mainOutput, mainMods,
                if (inputs.newFilesTarget == "main") additions else emptySet(),
                mainEntries.uncompressedBytes, inputs.progress, 60, 75, "Writing main OBB")
            inputs.progress.update("Writing patch OBB copy", 75)
            writeArchive(context, inputs.patch, patchOutput, patchMods,
                if (inputs.newFilesTarget == "patch") additions else emptySet(),
                patchEntries.uncompressedBytes, inputs.progress, 75, 88, "Writing patch OBB")
            inputs.progress.update("Verifying generated OBB files", 88)
            val mainCheck = scanArchive(
                context, mainOutput, ProgressRange(inputs.progress, 88, 94), 0, 100, "Verifying main output",
            )
            val patchCheck = scanArchive(
                context, patchOutput, ProgressRange(inputs.progress, 94, 99), 0, 100, "Verifying patch output",
            )
            val expectedMain = mainEntries.paths + if (inputs.newFilesTarget == "main") additions else emptySet()
            val expectedPatch = patchEntries.paths + if (inputs.newFilesTarget == "patch") additions else emptySet()
            require(mainCheck.paths == expectedMain) { "Main output verification failed." }
            require(patchCheck.paths == expectedPatch) { "Patch output verification failed." }
            val warnings = mutableListOf<String>()
            val actualMainName = renameVerified(context, mainOutput, mainName)
                ?: mainPartialName.also { warnings += "Storage provider could not rename the verified main output; it remains marked .partial." }
            val actualPatchName = renameVerified(context, patchOutput, patchName)
                ?: patchPartialName.also { warnings += "Storage provider could not rename the verified patch output; it remains marked .partial." }
            plan.cacheDirectory?.let { cache ->
                if (cache.exists() && !cache.deleteRecursively()) {
                    warnings += "Temporary mod cache could not be removed: ${cache.name}"
                }
            }
            inputs.progress.update("OBB outputs verified", 100, "$actualMainName, $actualPatchName")
            return ObbResult(actualMainName, actualPatchName, preview, warnings)
        } catch (error: Exception) {
            val cleanupFailures = mutableListOf<String>()
            listOfNotNull(mainOut?.let { "main" to it }, patchOut?.let { "patch" to it }).forEach { (label, uri) ->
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
        } finally {
            plan.cacheDirectory?.takeIf(File::exists)?.deleteRecursively()
        }
    }

    private data class ArchiveListing(
        val paths: Set<String>,
        val files: Set<String>,
        val directories: Set<String>,
        val uncompressedBytes: Long,
    )

    private fun scanArchive(
        context: Context,
        uri: Uri,
        progress: OperationProgress = NoOperationProgress,
        startPercent: Int = 0,
        endPercent: Int = 100,
        stage: String = "Scanning archive",
    ): ArchiveListing {
        val paths = linkedSetOf<String>()
        val files = linkedSetOf<String>()
        val directories = linkedSetOf<String>()
        var totalBytes = 0L
        val expectedBytes = querySize(context, uri).coerceAtLeast(1L)
        context.contentResolver.openInputStream(uri)?.use { raw ->
            val counted = CountingInputStream(raw)
            ZipInputStream(counted).use { zip ->
                while (true) {
                    progress.checkpoint()
                    val entry = zip.nextEntry ?: break
                    val name = safeRelativePath(entry.name.trimEnd('/'))
                    require(paths.add(name)) { "Duplicate path in archive: $name" }
                    if (entry.isDirectory) directories += name else files += name
                    var entryBytes = 0L
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        progress.checkpoint()
                        val read = zip.read(buffer)
                        if (read < 0) break
                        entryBytes = Math.addExact(entryBytes, read.toLong())
                        totalBytes = Math.addExact(totalBytes, read.toLong())
                        require(entryBytes <= ZIP32_LIMIT && totalBytes <= ZIP32_LIMIT) {
                            "Archive exceeds this build's ZIP32 limit; ZIP64 output is not supported."
                        }
                        val fraction = (counted.bytesRead * 100 / expectedBytes).coerceIn(0, 99).toInt()
                        progress.update(stage, startPercent + (endPercent - startPercent) * fraction / 100,
                            "${paths.size} entries · ${formatBytes(counted.bytesRead)} of ${formatBytes(expectedBytes)} read")
                    }
                    zip.closeEntry()
                }
            }
        } ?: error("Cannot open OBB archive.")
        require(paths.isNotEmpty()) { "Selected file is not a readable ZIP-compatible OBB archive." }
        progress.update(stage, endPercent, "${paths.size} entries verified")
        return ArchiveListing(paths, files, directories, totalBytes)
    }

    private fun writeArchive(
        context: Context,
        source: Uri,
        destination: Uri,
        mods: Map<String, ModFile>,
        additions: Set<String>,
        totalBytes: Long,
        progress: OperationProgress,
        startPercent: Int,
        endPercent: Int,
        stage: String,
    ) {
        val written = hashSetOf<String>()
        var copiedBytes = 0L
        val workBytes = Math.addExact(totalBytes, mods.values.sumOf { it.size }).coerceAtLeast(1L)
        context.contentResolver.openInputStream(source)?.use { input ->
            val rawOutput = context.contentResolver.openOutputStream(destination, "wt")
                ?: error("Cannot write output archive.")
            rawOutput.use { output ->
                ZipInputStream(input).use { zip ->
                    ZipOutputStream(output).use { out ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            progress.checkpoint()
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
                                copyWithProgress(zip, DiscardOutputStream, progress) { bytes ->
                                    copiedBytes = Math.addExact(copiedBytes, bytes)
                                    reportWriteProgress(progress, stage, copiedBytes, workBytes, startPercent, endPercent)
                                }
                                replacement.copyTo(context, out, progress) { bytes ->
                                    copiedBytes = Math.addExact(copiedBytes, bytes)
                                    reportWriteProgress(progress, stage, copiedBytes, workBytes, startPercent, endPercent)
                                }
                            } else if (!entry.isDirectory) {
                                copyWithProgress(zip, out, progress) { bytes ->
                                    copiedBytes = Math.addExact(copiedBytes, bytes)
                                    reportWriteProgress(progress, stage, copiedBytes, workBytes, startPercent, endPercent)
                                }
                            }
                            out.closeEntry()
                            zip.closeEntry()
                        }
                        additions.sorted().forEach { path ->
                            val mod = mods[path] ?: error("Missing mod file: $path")
                            require(written.add(path)) { "Duplicate output path: $path" }
                            out.putNextEntry(ZipEntry(path))
                            mod.copyTo(context, out, progress) { bytes ->
                                copiedBytes = Math.addExact(copiedBytes, bytes)
                                reportWriteProgress(progress, stage, copiedBytes, workBytes, startPercent, endPercent)
                            }
                            out.closeEntry()
                        }
                        out.finish()
                    }
                }
            }
        } ?: error("Cannot open OBB archive.")
        progress.update(stage, endPercent, "${formatBytes(copiedBytes)} processed")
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

    private fun hasPathParent(path: String, candidates: Set<String>): Boolean {
        var separator = path.indexOf('/')
        while (separator >= 0) {
            if (path.substring(0, separator) in candidates) return true
            separator = path.indexOf('/', separator + 1)
        }
        return false
    }

    private fun reportWriteProgress(
        progress: OperationProgress,
        stage: String,
        copiedBytes: Long,
        totalBytes: Long,
        startPercent: Int,
        endPercent: Int,
    ) {
        val fraction = if (totalBytes > 0) (copiedBytes * 100 / totalBytes).coerceIn(0, 100).toInt() else 0
        progress.update(stage, startPercent + (endPercent - startPercent) * fraction / 100,
            formatBytes(copiedBytes))
    }

    private fun querySize(context: Context, uri: Uri): Long = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L
        } ?: 0L
    }.getOrDefault(0L)
}
