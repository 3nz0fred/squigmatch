package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** A damaged saved EQ is kept before the next change overwrites it. */
class DamagedSaveTest {
    @TempDir lateinit var dir: File

    @Test
    fun eachDamagedFileGetsItsOwnCopy() {
        val f = File(dir, "manual-eq.json")
        f.writeText("{first"); keepDamaged(f)
        f.writeText("{second"); keepDamaged(f)
        assertEquals("{first", File(dir, "manual-eq.json.bad").readText())
        assertEquals("{second", File(dir, "manual-eq.json.bad2").readText())
    }

    @Test
    fun aGoodOrMissingFileIsLeftAlone() {
        val f = File(dir, "manual-eq.json")
        keepDamaged(f)
        saveEqState(f, EqState())
        keepDamaged(f)
        assertEquals(listOf("manual-eq.json"), dir.list()!!.toList())
    }
}
