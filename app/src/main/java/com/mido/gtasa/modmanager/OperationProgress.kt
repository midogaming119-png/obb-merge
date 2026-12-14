package com.mido.gtasa.modmanager

import java.io.FilterInputStream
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

class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var bytesRead = 0L
        private set

    override fun read(): Int {
        val result = super.read()
        if (result >= 0) bytesRead++
        return result
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count > 0) bytesRead += count
        return count
    }
}

class ProgressRange(
    private val parent: OperationProgress,
    private val start: Int,
    private val end: Int,
) : OperationProgress {
    init {
        require(start in 0..100 && end in start..100)
    }

    override fun checkpoint() = parent.checkpoint()

    override fun update(stage: String, percent: Int, detail: String) {
        val bounded = percent.coerceIn(0, 100)
        val scaled = start + (end - start) * bounded / 100
        parent.update(stage, scaled, detail)
    }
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
