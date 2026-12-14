package com.mido.gtasa.modmanager

import android.content.Context
import java.util.Locale

enum class InstallMethod {
    CLEO, AML_NATIVE, MOD_LOADER, OBB_ASSETS, MIXED, UNKNOWN
}

enum class FileInstallKind {
    CLEO, AML_NATIVE, MOD_LOADER, OBB_ASSET, OTHER
}

enum class TextureVariant(val fileSuffix: String) {
    ETC(".etc.dat"),
    PVR(".pvr.dat"),
    DXT(".dxt.dat"),
}

object ModDetector {
    private val obbExtensions = setOf(
        "dff", "txd", "col", "dat", "ide", "ipl", "img", "ifp", "anm", "wav", "mp3", "ogg", "adf",
    )
    private val cleoExtensions = setOf("csa", "cs", "cleo", "fxt")

    fun classifyFile(file: ModFile): FileInstallKind {
        val path = file.path.lowercase(Locale.ROOT)
        val extension = path.substringAfterLast('.', "")
        val segments = path.split('/')
        return when {
            segments.any { it == "cleo" } || extension in cleoExtensions -> FileInstallKind.CLEO
            segments.any { it == "aml" } || extension in setOf("asi", "so", "dll") -> FileInstallKind.AML_NATIVE
            segments.any { it == "modloader" } || extension == "modloader" -> FileInstallKind.MOD_LOADER
            extension in obbExtensions -> FileInstallKind.OBB_ASSET
            else -> FileInstallKind.OTHER
        }
    }

    fun detectMethod(files: List<ModFile>, metadata: String = ""): InstallMethod {
        val kinds = files.map(::classifyFile).toSet().toMutableSet()
        if ("mod loader" in metadata) kinds += FileInstallKind.MOD_LOADER
        if ("aml" in metadata && kinds.any { it == FileInstallKind.AML_NATIVE }) kinds += FileInstallKind.AML_NATIVE
        val supported = kinds.filter { it != FileInstallKind.OTHER }.toSet()
        if (supported.isEmpty()) return InstallMethod.UNKNOWN
        if (supported.size > 1) return InstallMethod.MIXED
        return when (supported.single()) {
            FileInstallKind.CLEO -> InstallMethod.CLEO
            FileInstallKind.AML_NATIVE -> InstallMethod.AML_NATIVE
            FileInstallKind.MOD_LOADER -> InstallMethod.MOD_LOADER
            FileInstallKind.OBB_ASSET -> InstallMethod.OBB_ASSETS
            FileInstallKind.OTHER -> InstallMethod.UNKNOWN
        }
    }

    fun filesForMethod(files: List<ModFile>, method: InstallMethod): List<ModFile> = when (method) {
        InstallMethod.CLEO -> files.filter { classifyFile(it) == FileInstallKind.CLEO }
        InstallMethod.AML_NATIVE -> files.filter { classifyFile(it) == FileInstallKind.AML_NATIVE }
        InstallMethod.MOD_LOADER -> files.filter { classifyFile(it) == FileInstallKind.MOD_LOADER }
        InstallMethod.OBB_ASSETS -> files.filter { classifyFile(it) == FileInstallKind.OBB_ASSET }
        InstallMethod.MIXED -> files.filter { classifyFile(it) != FileInstallKind.OTHER }
        InstallMethod.UNKNOWN -> files
    }

    fun detectArchitecture(
        context: Context,
        files: List<ModFile>,
        progress: OperationProgress = NoOperationProgress,
    ): List<String> {
        val evidence = linkedSetOf<String>()
        files.forEachIndexed { index, file ->
            if (index % (files.size / 10).coerceAtLeast(1) == 0) {
                progress.update("Checking architecture evidence", 30 + index * 15 / files.size.coerceAtLeast(1),
                    "${index + 1}/${files.size} files checked")
            }
            val lowerPath = file.path.lowercase(Locale.ROOT)
            when {
                lowerPath.contains("/arm64-v8a/") || lowerPath.startsWith("arm64-v8a/") ->
                    evidence += "64-bit Android ABI path: arm64-v8a (${file.path})"
                lowerPath.contains("/armeabi-v7a/") || lowerPath.startsWith("armeabi-v7a/") ->
                    evidence += "32-bit Android ABI path: armeabi-v7a (${file.path})"
                lowerPath.contains("/x86_64/") || lowerPath.startsWith("x86_64/") ->
                    evidence += "64-bit Android ABI path: x86_64 (${file.path})"
                lowerPath.contains("/x86/") || lowerPath.startsWith("x86/") ->
                    evidence += "32-bit Android ABI path: x86 (${file.path})"
            }
            if (file.path.substringAfterLast('.').lowercase(Locale.ROOT) !in setOf("so", "asi", "dll")) return@forEachIndexed
            val header = try {
                file.open(context, progress).use { input ->
                    ByteArray(4096).also { buffer ->
                        var offset = 0
                        while (offset < buffer.size) {
                            val count = input.read(buffer, offset, buffer.size - offset)
                            if (count < 0) break
                            offset += count
                        }
                    }
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            } ?: return@forEachIndexed
            if (header.size >= 20 && header[0] == 0x7f.toByte() &&
                header[1] == 'E'.code.toByte() && header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
            ) {
                val bits = when (header[4].toInt() and 0xff) {
                    1 -> "32-bit"
                    2 -> "64-bit"
                    else -> "unknown-width"
                }
                val machine = (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
                val cpu = when (machine) {
                    40 -> "ARM"
                    183 -> "AArch64"
                    3 -> "x86"
                    62 -> "x86-64"
                    else -> "machine $machine"
                }
                evidence += "$bits ELF native binary ($cpu): ${file.path}"
            } else if (header.size >= 0x40 && header[0] == 'M'.code.toByte() && header[1] == 'Z'.code.toByte()) {
                val peOffset = (header[0x3c].toInt() and 0xff) or
                    ((header[0x3d].toInt() and 0xff) shl 8) or
                    ((header[0x3e].toInt() and 0xff) shl 16) or
                    ((header[0x3f].toInt() and 0xff) shl 24)
                if (peOffset in 0..(header.size - 6) && header.copyOfRange(peOffset, peOffset + 4)
                        .contentEquals(byteArrayOf('P'.code.toByte(), 'E'.code.toByte(), 0, 0))
                ) {
                    val machine = (header[peOffset + 4].toInt() and 0xff) or ((header[peOffset + 5].toInt() and 0xff) shl 8)
                    val bits = when (machine) {
                        0x14c -> "32-bit Windows PE"
                        0x8664, 0xaa64 -> "64-bit Windows PE"
                        else -> "Windows PE (machine 0x${machine.toString(16)})"
                    }
                    evidence += "$bits, not an Android ELF library: ${file.path}"
                } else {
                    evidence += "Windows-style MZ binary detected; ABI could not be verified: ${file.path}"
                }
            } else {
                evidence += "Native/plugin extension but no recognized ELF/PE header: ${file.path}"
            }
        }
        if (evidence.isEmpty()) evidence += "No ABI-specific binary found; 32-bit/64-bit compatibility is unknown."
        return evidence.toList()
    }
}

data class RenameRule(val from: String, val to: String)

fun textureVariantRenameRules(files: List<ModFile>, variant: TextureVariant): List<RenameRule> =
    files.mapNotNull { file ->
        if (file.path.endsWith(".rename.dat", ignoreCase = true)) {
            RenameRule(file.path, file.path.dropLast(".rename.dat".length) + variant.fileSuffix)
        } else {
            null
        }
    }

fun parseRenameRules(text: String): List<RenameRule> {
    if (text.isBlank()) return emptyList()
    val rules = text.lineSequence().filter { it.isNotBlank() }.map { line ->
        val pieces = line.split("->", limit = 2)
        require(pieces.size == 2) { "Use one mapping per line: old/path.ext -> new/path.ext" }
        RenameRule(safeRelativePath(pieces[0].trim()), safeRelativePath(pieces[1].trim()))
    }.toList()
    require(rules.map { it.from }.distinct().size == rules.size) { "A source path has more than one rename rule." }
    require(rules.map { it.to.lowercase(Locale.ROOT) }.distinct().size == rules.size) {
        "Multiple files cannot be renamed to the same destination."
    }
    return rules
}

fun applyRenameRules(files: List<ModFile>, rules: List<RenameRule>): List<ModFile> {
    val availablePaths = files.map { it.path }.toSet()
    val missingSources = rules.map { it.from }.filterNot(availablePaths::contains)
    require(missingSources.isEmpty()) {
        "Rename source not found in the selected mod: ${missingSources.take(8).joinToString()}"
    }
    val mapping = rules.associate { it.from to it.to }
    val paths = files.map { mapping[it.path] ?: it.path }
    require(paths.map { it.lowercase(Locale.ROOT) }.distinct().size == paths.size) {
        "Rename rules create duplicate destination paths."
    }
    val pathSet = paths.map { it.lowercase(Locale.ROOT) }.toSet()
    require(paths.none { path ->
        var index = path.indexOf('/')
        var conflict = false
        while (index >= 0) {
            if (path.substring(0, index).lowercase(Locale.ROOT) in pathSet) {
                conflict = true
                break
            }
            index = path.indexOf('/', index + 1)
        }
        conflict
    }) { "Rename rules create a file/folder path conflict." }
    return files.mapIndexed { index, file -> file.copy(path = paths[index]) }
}
