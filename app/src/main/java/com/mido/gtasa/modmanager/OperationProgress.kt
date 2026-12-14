package com.mido.gtasa.modmanager

import java.io.InputStream
import java.io.OutputStream

interface OperationProgress {
    fun checkpoint()
    fun update(stage: String, percent: Int, detail: String = "")
}

object NoOperationProgress : OperationProgress {
    override fun checkpoint() = Unit
    override fun update(stage: String, percent: Int, detail: String) = Unit
}

object DiscardOutputStream : OutputStream() {
    override fun write(value: Int) = Unit
    override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
}

fun copyWithProgress(
    input: InputStream,
    output: OutputStream,
    progress: OperationProgress,
    onBytes: (Long) -> Unit = {},
): Long {
    val buffer = ByteArray(BUFFER_SIZE)
    var total = 0L
    while (true) {
        progress.checkpoint()
        val count = input.read(buffer)
        if (count < 0) return total
        output.write(buffer, 0, count)
        total = Math.addExact(total, count.toLong())
        onBytes(count.toLong())
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = units.first()
    for (next in units) {
        value /= 1024.0
        unit = next
        if (value < 1024 || next == units.last()) break
    }
    return "%.1f %s".format(value, unit)
}
