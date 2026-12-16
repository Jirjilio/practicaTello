package com.tello.hub.util

import java.io.PrintWriter
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object Log {
    private val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val lock = Any()
    private val logFile: Path = Paths.get("logs", "tello-hub.log")

    init {
        runCatching {
            Files.createDirectories(logFile.parent)
        }
    }

    fun info(tag: String, message: String) = write("INFO", tag, message, null)

    fun warn(tag: String, message: String) = write("WARN", tag, message, null)

    fun error(tag: String, message: String, throwable: Throwable? = null) =
        write("ERROR", tag, message, throwable)

    private fun write(level: String, tag: String, message: String, throwable: Throwable?) {
        val timestamp = LocalDateTime.now().format(formatter)
        val line = "[$timestamp] [$level] [$tag] $message"

        synchronized(lock) {
            println(line)

            if (throwable != null) {
                val buffer = StringWriter()
                throwable.printStackTrace(PrintWriter(buffer))
                println(buffer.toString())
            }

            runCatching {
                Files.createDirectories(logFile.parent)
                Files.writeString(
                    logFile,
                    line + System.lineSeparator() +
                        (throwable?.let { stackTrace(it) } ?: ""),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
                )
            }
        }
    }

    private fun stackTrace(throwable: Throwable): String {
        val buffer = StringWriter()
        throwable.printStackTrace(PrintWriter(buffer))
        return buffer.toString()
    }
}
