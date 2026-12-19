package app.squigmatch.android

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.CompositionLocalProvider
import app.squigmatch.android.match.MatchModels
import app.squigmatch.android.platform.SwitchingServices
import app.squigmatch.android.platform.androidPlatformServices
import app.squigmatch.shared.platform.LocalPlatformServices
import app.squigmatch.shared.platform.PlatformServices
import app.squigmatch.android.ui.SquigMatchApp
import app.squigmatch.android.ui.SquigMatchTheme
import app.squigmatch.shared.ui.theme.ThemeSpecs
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val usbAttachedEvents = MutableStateFlow(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The file picker's launchers must be registered before the Activity starts; the Match view models (which outlive a
        // rotation) reach them through SwitchingServices.
        val switching = SwitchingServices.of(application)
        val services = androidPlatformServices(this, switching.pending)
        platformServices = services
        switching.attach(services)
        val models = MatchModels.of(this, application)
        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val themes by viewModel.themes.state.collectAsStateWithLifecycle()
            val usbAttached by usbAttachedEvents.collectAsStateWithLifecycle()
            val spec = themes.find(settings.themeId)
            SystemBarIcons(ThemeSpecs.resolveDark(spec, settings.theme, isSystemInDarkTheme()))
            SquigMatchTheme(theme = settings.theme, dynamicColour = settings.dynamicColour, spec = spec,
                style = settings.style, glass = viewModel.glassValues) {
                CompositionLocalProvider(LocalPlatformServices provides services) {
                    SquigMatchApp(viewModel, models, usbAttachedEvent = usbAttached)
                }
            }
        }
    }

    private var platformServices: PlatformServices? = null

    override fun onDestroy() {
        // Finishing for good (not a rotation): answer a waiting pick as cancelled and let go of this Activity.
        if (isFinishing && !isChangingConfigurations) platformServices?.let { SwitchingServices.of(application).detach(it) }
        platformServices = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            usbAttachedEvents.value += 1
        }
    }
}

/** Status and navigation bar icons: light on dark screens, dark on light ones. */
@Composable
private fun SystemBarIcons(dark: Boolean) {
    val activity = LocalContext.current as ComponentActivity
    DisposableEffect(dark) {
        val style = if (dark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        activity.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        onDispose { }
    }
}
