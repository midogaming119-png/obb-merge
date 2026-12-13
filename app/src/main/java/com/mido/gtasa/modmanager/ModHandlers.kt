package com.mido.gtasa.modmanager

interface ModFormatHandler {
    val label: String
    val extensions: Set<String>
    val note: String
}

object ModHandlerRegistry {
    private val handlers = listOf(
        FormatHandler("Models / textures / collision", setOf("dff", "txd", "col"),
            "Copied to the chosen destination with relative paths preserved."),
        FormatHandler("Game data", setOf("dat", "ide", "ipl"),
            "Copied as data files; syntax and game semantics are not parsed."),
        FormatHandler("IMG archives", setOf("img"),
            "IMG contents are not parsed or rewritten; the archive is copied as-is."),
        FormatHandler("Audio", setOf("wav", "mp3", "ogg", "adf"),
            "Copied as audio assets; codec compatibility is not validated."),
        FormatHandler("Animations", setOf("ifp", "anm"),
            "Copied as animation assets; internal animation data is not parsed."),
        FormatHandler("CLEO scripts", setOf("cs", "csa", "cleo"),
            "Requires a compatible CLEO Android installation; scripts are not executed or validated."),
        FormatHandler("AML / native plugins", setOf("asi", "so", "dll"),
            "Requires a matching AML version and device ABI; native code is not inspected."),
        FormatHandler("Configuration / metadata", setOf("ini", "cfg", "xml", "txt", "json", "fxt"),
            "Copied as ordinary files; configuration semantics are not validated."),
        FormatHandler("Nested ZIP", setOf("zip"),
            "A selected ZIP is inspected as a package; a ZIP inside a folder is copied without extraction."),
        FormatHandler("Images / assets", setOf("png", "jpg", "jpeg", "bmp", "fxp", "lua"),
            "Copied as assets; the game-specific interpretation is not validated."),
    )

    fun handler(extension: String): ModFormatHandler? = handlers.firstOrNull {
        extension.lowercase() in it.extensions
    }

    fun describe(extension: String): String = handler(extension)?.label ?: "Unknown file type"

    private data class FormatHandler(
        override val label: String,
        override val extensions: Set<String>,
        override val note: String,
    ) : ModFormatHandler
}
