package app.squigmatch.shared.chart

import androidx.compose.ui.graphics.Color
import app.squigmatch.shared.platform.InMemorySettingsStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChartColorStoreTest {
    @Test
    fun aValueSavedByTheOldAndroidAppStillLoads() {
        val store = InMemorySettingsStore().apply { putString("graph_colours", "src=#FF112233;eq=#80FF0000") }
        val loaded = ChartColorStore(store).load()
        assertEquals(Color(0xFF112233), loaded[SeriesKey.SOURCE])
        assertEquals(Color(0x80FF0000), loaded[SeriesKey.EQ])
    }

    @Test
    fun saveWritesTheSameFormatAndLoadReadsItBack() {
        val store = InMemorySettingsStore()
        ChartColorStore(store).save(mapOf(SeriesKey.TARGET to Color(0xFFE07B00)))
        assertEquals("tgt=#FFE07B00", store.getString("graph_colours"))
        assertEquals(Color(0xFFE07B00), ChartColorStore(store).load()[SeriesKey.TARGET])
    }

    @Test
    fun damagedEntriesAreSkippedAndNothingSavedIsEmpty() {
        assertTrue(ChartColorStore(InMemorySettingsStore()).load().isEmpty())
        val store = InMemorySettingsStore().apply { putString("graph_colours", "bogus=#FF000000;src=zz;tgt=#FF0000FF") }
        assertEquals(mapOf(SeriesKey.TARGET to Color(0xFF0000FF)), ChartColorStore(store).load())
    }

    @Test
    fun theColoursLiveInTheFileAndroidAlwaysUsed() = assertEquals("squigmatch_ui", ChartColorStore.FILE)

    @Test
    fun theSaveRunsOnTheWriterAndAFailedWriteIsDropped() {
        val store = InMemorySettingsStore()
        val queued = mutableListOf<Runnable>()
        val colours = ChartColorStore(store, java.util.concurrent.Executor { queued += it })
        colours.save(mapOf(SeriesKey.TARGET to Color(0xFFE07B00)))
        assertTrue(store.getString("graph_colours") == null, "nothing is written on the caller's thread")
        queued.single().run()
        assertEquals(Color(0xFFE07B00), ChartColorStore(store).load()[SeriesKey.TARGET])
        val failing = object : app.squigmatch.shared.platform.SettingsStore by store {
            override fun putString(key: String, value: String?) = throw java.io.UncheckedIOException(java.io.IOException("disk full"))
        }
        ChartColorStore(failing).save(mapOf(SeriesKey.TARGET to Color(0xFF0000FF)))   // does not throw
    }
}
