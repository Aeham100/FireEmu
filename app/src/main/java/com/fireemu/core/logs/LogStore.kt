package com.fireemu.core.logs

import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

enum class LogLevel { DEBUG, INFO, WARNING, ERROR }

data class LogEntry(
    val timestampMillis: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
) {
    fun formattedTime(): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(timestampMillis))

    fun toExportLine(): String =
        "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(timestampMillis))} ${level.name}/$tag: $message"
}

/**
 * Bounded in-memory log with ring-buffer eviction.
 *
 * FireEmu logs its own actions (imports, backend decisions, state changes).
 * Guest/kernel logs are only ever added when a real backend produces them;
 * they are never synthesised.
 */
class LogStore(private val capacity: Int = 2000) {

    private val entries = ArrayDeque<LogEntry>()
    private val lock = Any()

    fun append(level: LogLevel, tag: String, message: String, timestampMillis: Long = System.currentTimeMillis()) {
        val entry = LogEntry(timestampMillis, level, tag, message)
        synchronized(lock) {
            entries.addLast(entry)
            while (entries.size > capacity) {
                entries.removeFirst()
            }
        }
    }

    fun debug(tag: String, message: String) = append(LogLevel.DEBUG, tag, message)
    fun info(tag: String, message: String) = append(LogLevel.INFO, tag, message)
    fun warning(tag: String, message: String) = append(LogLevel.WARNING, tag, message)
    fun error(tag: String, message: String) = append(LogLevel.ERROR, tag, message)

    fun snapshot(): List<LogEntry> = synchronized(lock) { entries.toList() }

    fun clear() = synchronized(lock) { entries.clear() }

    val size: Int get() = synchronized(lock) { entries.size }

    fun exportTo(file: File) {
        file.parentFile?.mkdirs()
        PrintWriter(file, "UTF-8").use { writer ->
            writer.println("FireEmu log export")
            writer.println("Entries: $size (capacity $capacity)")
            writer.println()
            for (entry in snapshot()) {
                writer.println(entry.toExportLine())
            }
        }
    }

    fun exportLines(): List<String> = snapshot().map { it.toExportLine() }
}
