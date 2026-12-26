package au.nastv.app.ui

import android.app.UiModeManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import au.nastv.app.MainActivity

/**
 * The new look. It sits beside the classic MainActivity and does not touch it: both read the same saved
 * progress and server, and the classic app is one tap away. Compose is used only in this package.
 */
class ModernActivity : ComponentActivity() {
    private val vm: HomeViewModel by viewModels()

    private fun isTelevision(): Boolean {
        val ui = getSystemService(UI_MODE_SERVICE) as? UiModeManager
        return ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature("android.software.leanback")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val realTv = isTelevision()
        setContent {
            var previewTv by rememberSaveable { mutableStateOf(false) }
            val state by vm.state.collectAsState()
            val tv = realTv || previewTv
            val dark = tv || isSystemInDarkTheme()
            val actions = remember {
                ShellActions(
                    onRefresh = { vm.refresh() },
                    onDemo = { vm.setDemo(it) },
                    onToggleLayout = { previewTv = !previewTv },
                    onOpenClassic = { startActivity(Intent(this@ModernActivity, MainActivity::class.java)) },
                    onNotice = { Toast.makeText(this@ModernActivity, it, Toast.LENGTH_SHORT).show() },
                )
            }
            NasTheme(dark = dark, form = if (tv) FormFactor.TV else FormFactor.PHONE) {
                val p = LocalNas.current
                SideEffect {
                    window.statusBarColor = p.bg.toArgb()
                    window.navigationBarColor = p.bg.toArgb()
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                NasShell(state, canToggleLayout = !realTv, actions = actions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refresh()
    }
}
