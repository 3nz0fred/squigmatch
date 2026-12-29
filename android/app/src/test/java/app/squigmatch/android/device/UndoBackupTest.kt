package app.squigmatch.android.device

import app.squigmatch.android.hwRestore
import app.squigmatch.shared.Engine
import app.squigmatch.shared.EngineBridge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class UndoBackupTest {
    @Test
    fun eachWriteIsUndoneFromItsOwnBackup() {
        val first = undoForWrite("dev", "USER1", 160, "b/1.json")!!
        val second = undoForWrite("dev", "USER1", 160, "b/2.json")!!
        var stack = UndoStack().push(first).push(second)
        assertEquals("b/2.json", (stack.top("dev")!!.action as UndoAction.RestoreBackup).backupPath)
        stack = stack.without(stack.top("dev")!!)
        assertEquals("b/1.json", (stack.top("dev")!!.action as UndoAction.RestoreBackup).backupPath)
    }

    @Test
    fun noBackupNoUndo() = assertNull(undoForWrite("dev", "USER1", 160, ""))

    @Test
    fun restoreSendsTheBackupPath() {
        var sent: List<Any?> = emptyList()
        val engine = Engine(object : EngineBridge {
            override fun call(fn: String, args: List<Any?>): String { sent = listOf<Any?>(fn) + args.drop(1); return "{}" }
        })
        engine.hwRestore(Any(), "{}", 160, "b/1.json")
        assertEquals(listOf<Any?>("hw_restore", "{}", 160, "b/1.json"), sent)
    }

    @Test
    fun aChosenRestoreCanItselfBeUndone() {
        val entry = undoForRestore("dev", 161, "b/replaced.json")!!
        assertEquals(UndoAction.RestoreBackup(161, "b/replaced.json"), entry.action)
        assertNull(undoForRestore("dev", 161, ""))
    }
}
