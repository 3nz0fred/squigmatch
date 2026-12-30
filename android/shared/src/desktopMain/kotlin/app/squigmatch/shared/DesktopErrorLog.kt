package app.squigmatch.shared

import java.io.File
import java.time.Instant
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** Record only code locations. Exception messages, process output and request data can all contain private text. */
object DesktopErrorLog {
    enum class Stage { Startup, WorkerStart, WorkerLost, Recovery, Application }
    const val LIMIT = 256 * 1024

    @Synchronized
    fun record(home: File, stage: Stage, error: Throwable) {
        runCatching {
            val path = home.toPath().resolve("error.log")
            val entry = buildString {
                appendLine("${Instant.now()} $stage ${error.javaClass.name}")
                error.stackTrace.filter { it.className.startsWith("app.squigmatch.") }.take(8).forEach {
                    appendLine("  ${it.className}.${it.methodName}(${it.lineNumber})")
                }
            }.take(4095).plus("\n").toByteArray()
            java.nio.file.Files.newByteChannel(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS).use { channel ->
                if (channel.size() + entry.size > LIMIT) channel.truncate(0)
                channel.position(channel.size())
                val data = java.nio.ByteBuffer.wrap(entry)
                while (data.hasRemaining()) channel.write(data)
            }
        }
    }
}
