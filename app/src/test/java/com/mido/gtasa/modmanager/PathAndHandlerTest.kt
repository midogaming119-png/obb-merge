package com.mido.gtasa.modmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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
}
