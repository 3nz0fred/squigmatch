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
import app.squigmatch.android.ui.SquigMatchApp
import app.squigmatch.android.ui.SquigMatchTheme
import app.squigmatch.android.ui.theme.ThemeSpecs
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val usbAttachedEvents = MutableStateFlow(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val themes by viewModel.themes.state.collectAsStateWithLifecycle()
            val usbAttached by usbAttachedEvents.collectAsStateWithLifecycle()
            val spec = themes.find(settings.themeId)
            SystemBarIcons(ThemeSpecs.resolveDark(spec, settings.theme, isSystemInDarkTheme()))
            SquigMatchTheme(theme = settings.theme, dynamicColour = settings.dynamicColour, spec = spec,
                style = settings.style, glass = viewModel.glassValues) {
                SquigMatchApp(viewModel, usbAttachedEvent = usbAttached)
            }
        }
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
