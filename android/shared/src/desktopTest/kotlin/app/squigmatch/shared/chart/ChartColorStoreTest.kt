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
}
