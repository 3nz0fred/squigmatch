package app.squigmatch.android.ui

import android.content.Context
import app.squigmatch.android.platform.AndroidSettingsFiles
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.settings.appSettings

/**
 * The app settings over today's SharedPreferences file ("squigmatch_settings"): the one repository of the process. The
 * view models, Settings and the Match view models (via `androidPlatformServices(...).settings.appSettings()`, the same
 * object) all share it, so a profile saved anywhere is seen everywhere.
 */
fun SettingsRepository(context: Context): SettingsRepository = AndroidSettingsFiles.of(context).appSettings()
