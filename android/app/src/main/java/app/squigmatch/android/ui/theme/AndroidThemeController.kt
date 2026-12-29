package app.squigmatch.android.ui.theme

import android.app.Application
import app.squigmatch.shared.initBundledAssets
import app.squigmatch.shared.settings.SettingsRepository
import app.squigmatch.shared.ui.theme.ThemeController
import app.squigmatch.shared.ui.theme.ThemeStore
import java.io.File

/** The shared themes controller over the app's own "themes.json". Presets are packed into the app's assets. */
fun androidThemeController(app: Application, settings: SettingsRepository): ThemeController {
    initBundledAssets(app)
    return ThemeController(ThemeStore(File(app.filesDir, "themes.json")), settings)
}
