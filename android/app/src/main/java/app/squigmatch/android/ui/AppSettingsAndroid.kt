package app.squigmatch.android.ui

import android.content.Context
import app.squigmatch.android.platform.AndroidSettingsStore
import app.squigmatch.shared.settings.SettingsRepository

/** The app settings over today's SharedPreferences file ("squigmatch_settings"); the logic is shared (see [SettingsRepository]). */
fun SettingsRepository(context: Context): SettingsRepository = SettingsRepository(
    AndroidSettingsStore(context.applicationContext.getSharedPreferences(SettingsRepository.PREFS, Context.MODE_PRIVATE)),
)
