package app.squigmatch.desktop

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

private const val LOCK_FILE = "window.lock"
private const val SHOW_FILE = "window.show"

/**
 * Holds [home] for one window: two would overwrite each other's presets and settings. The lock goes with the process,
 * however it ends. A second launch drops a request file that the first window picks up and comes to the front.
 */
class SingleInstance private constructor(private val home: File, private val channel: FileChannel, private val lock: FileLock) : AutoCloseable {
    /** True once after another launch asked this window to show itself. */
    fun showWasRequested(): Boolean = File(home, SHOW_FILE).delete()

    override fun close() {
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    companion object {
        /** Null when another window holds [home]; an [IOException] when the folder can't be used at all. */
        fun acquire(home: File): SingleInstance? {
            home.mkdirs()
            val channel = RandomAccessFile(File(home, LOCK_FILE), "rw").channel
            val lock = try {
                channel.tryLock()
            } catch (e: OverlappingFileLockException) {
                null
            } catch (e: IOException) {
                channel.close()
                throw e
            }
            if (lock == null) {
                channel.close()
                return null
            }
            File(home, SHOW_FILE).delete()   // left over from a launch nobody answered
            return SingleInstance(home, channel, lock)
        }

        /** Asks the window holding [home] to come forward; false when it didn't answer within [waitMs]. */
        fun askToShow(home: File, waitMs: Long = 3_000, onPoll: () -> Unit = {}): Boolean {
            val request = File(home, SHOW_FILE)
            runCatching { request.createNewFile() }
            if (!request.exists()) return false
            val end = System.currentTimeMillis() + waitMs
            while (System.currentTimeMillis() < end) {
                onPoll()
                if (!request.exists()) return true
                Thread.sleep(50)
            }
            return !request.delete()
        }
    }
}

/**
 * The hold on [home] for this launch, or null when this launch should end: another window has it (asked to come
 * forward; [say] only if it doesn't answer), or the folder can't be used, which [say] explains.
 */
fun openHome(home: File, waitMs: Long = 3_000, say: (String) -> Unit): SingleInstance? {
    val instance = try {
        SingleInstance.acquire(home)
    } catch (e: IOException) {
        say("SquigMatch can't use its data folder ${home.path}. Check that it is a folder you can write to.")
        return null
    }
    if (instance == null && !SingleInstance.askToShow(home, waitMs)) say("SquigMatch is already running.")
    return instance
}
