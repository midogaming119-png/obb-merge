package com.mido.gtasa.modmanager

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PathAndHandlerTest {
    @Test
    fun keepsNestedRelativePaths() {
        assertEquals("data/vehicles.ide", safeRelativePath("data/vehicles.ide"))
    }

    @Test
    fun rejectsTraversalAndAbsolutePaths() {
        assertThrows(IllegalArgumentException::class.java) { safeRelativePath("../outside.dff") }
        assertThrows(IllegalArgumentException::class.java) { safeRelativePath("/absolute/file") }
        assertThrows(IllegalArgumentException::class.java) { safeRelativePath("C:\\outside\\file") }
    }

    @Test
    fun registersSeparateHandlersForSpecializedFormats() {
        assertEquals("Models / textures / collision", ModHandlerRegistry.describe("dff"))
        assertEquals("CLEO scripts", ModHandlerRegistry.describe("csa"))
        assertEquals("IMG archives", ModHandlerRegistry.describe("img"))
        assertNull(ModHandlerRegistry.handler("mystery"))
    }

    @Test
    fun detectsInstallRoutesFromFilesAndPackagePaths() {
        assertEquals(
            FileInstallKind.CLEO,
            ModDetector.classifyFile(ModFile("cleo/scripts/traffic.csa")),
        )
        assertEquals(
            FileInstallKind.OBB_ASSET,
            ModDetector.classifyFile(ModFile("models/vehicles/car.dff")),
        )
        assertEquals(
            FileInstallKind.MOD_LOADER,
            ModDetector.classifyFile(ModFile("modloader/cars/car.dff")),
        )
        assertEquals(
            InstallMethod.MIXED,
            ModDetector.detectMethod(listOf(ModFile("cleo/traffic.csa"), ModFile("models/car.dff"))),
        )
    }

    @Test
    fun appliesExplicitRenamesWithoutChangingArchiveSourcePath() {
        val source = ModFile("models/old.dff")
        val renamed = applyRenameRules(listOf(source), parseRenameRules("models/old.dff -> models/new.dff")).single()

        assertEquals("models/new.dff", renamed.path)
        assertEquals("models/old.dff", renamed.sourcePath)
    }

    @Test
    fun createsExplicitGpuTextureVariantFilenameRulesWithoutChangingContentSource() {
        val source = ModFile("texdb/gta3.rename.dat")
        val rules = textureVariantRenameRules(listOf(source), TextureVariant.PVR)
        val renamed = applyRenameRules(listOf(source), rules).single()

        assertEquals("texdb/gta3.pvr.dat", renamed.path)
        assertEquals("texdb/gta3.rename.dat", renamed.sourcePath)
        assertEquals(
            "texdb/gta3.etc.dat",
            applyRenameRules(listOf(source), textureVariantRenameRules(listOf(source), TextureVariant.ETC)).single().path,
        )
        assertEquals(
            "texdb/gta3.dxt.dat",
            applyRenameRules(listOf(source), textureVariantRenameRules(listOf(source), TextureVariant.DXT)).single().path,
        )
        assertEquals(
            emptyList<RenameRule>(),
            textureVariantRenameRules(listOf(ModFile("texdb/gta3.dat")), TextureVariant.ETC),
        )
    }

    @Test
    fun rejectsRenameCollisionsAndUnsafeDestinations() {
        assertThrows(IllegalArgumentException::class.java) {
            parseRenameRules("models/a.dff -> models/x.dff\nmodels/b.dff -> models/x.dff")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseRenameRules("models/a.dff -> ../outside.dff")
        }
        assertThrows(IllegalArgumentException::class.java) {
            applyRenameRules(
                listOf(ModFile("folder"), ModFile("folder/file.txd")),
                emptyList(),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            applyRenameRules(
                listOf(ModFile("models/a.dff")),
                parseRenameRules("models/missing.dff -> models/new.dff"),
            )
        }
    }

    @Test
    fun streamsContentAndReportsCopiedBytes() {
        val source = ByteArray(BUFFER_SIZE + 17) { (it % 251).toByte() }
        val output = ByteArrayOutputStream()
        var callbacks = 0L
        var checkpoints = 0
        val progress = object : OperationProgress {
            override fun checkpoint() {
                checkpoints++
            }

            override fun update(stage: String, percent: Int, detail: String) = Unit
        }

        val copied = copyWithProgress(ByteArrayInputStream(source), output, progress) { callbacks += it }

        assertEquals(source.size.toLong(), copied)
        assertEquals(copied, callbacks)
        assertArrayEquals(source, output.toByteArray())
        assertTrue(checkpoints > 0)
    }

    @Test
    fun mapsProgressRangesAndPreservesCheckpoints() {
        val updates = mutableListOf<Int>()
        var checkpoints = 0
        val parent = object : OperationProgress {
            override fun checkpoint() {
                checkpoints++
            }

            override fun update(stage: String, percent: Int, detail: String) {
                updates += percent
            }
        }
        val range = ProgressRange(parent, 30, 45)

        range.update("reading", 0)
        range.update("reading", 50)
        range.update("reading", 100)
        range.checkpoint()

        assertEquals(listOf(30, 37, 45), updates)
        assertEquals(1, checkpoints)
    }
}
