package com.kodastream.app.ui.settings

import androidx.compose.material.icons.Icons
import android.widget.Toast
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.kodastream.app.R
import com.kodastream.app.data.AppPrefs
import com.kodastream.app.fx.FxPlayResult
import com.kodastream.app.fx.FxSettings
import com.kodastream.app.ui.fx.FxSound

/**
 * The motion and sound page: one master switch over three effects that each
 * keep their own switch, so turning the master off and back on restores the
 * choices the user made rather than resetting them.
 */
@Composable
internal fun EffectsSettingsPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var fx by remember { mutableStateOf(AppPrefs.fx(context)) }
    val update: (FxSettings) -> Unit = { next ->
        AppPrefs.setFx(context, next)
        fx = next
    }

    SettingsPageScaffold(
        title = stringResource(R.string.settings_fx),
        onBack = onBack,
    ) {
        item(key = "effects") {
            SettingsGroup(null) {
                SwitchRow(
                    index = 0,
                    count = 4,
                    icon = Icons.Rounded.AutoAwesome,
                    title = stringResource(R.string.fx_master),
                    supporting = stringResource(R.string.fx_master_summary),
                    checked = fx.master,
                    onCheckedChange = { update(fx.copy(master = it)) },
                )
                SwitchRow(
                    index = 1,
                    count = 4,
                    icon = Icons.Rounded.TouchApp,
                    title = stringResource(R.string.fx_press),
                    supporting = stringResource(R.string.fx_press_summary),
                    checked = fx.press,
                    enabled = fx.master,
                    onCheckedChange = { update(fx.copy(press = it)) },
                )
                SwitchRow(
                    index = 2,
                    count = 4,
                    icon = Icons.Rounded.LightMode,
                    title = stringResource(R.string.fx_glow),
                    supporting = stringResource(R.string.fx_glow_summary),
                    checked = fx.glow,
                    enabled = fx.master,
                    onCheckedChange = { update(fx.copy(glow = it)) },
                )
                SwitchRow(
                    index = 3,
                    count = 4,
                    icon = Icons.Rounded.VolumeUp,
                    title = stringResource(R.string.fx_sound),
                    supporting = stringResource(R.string.fx_sound_summary),
                    checked = fx.sound,
                    enabled = fx.master,
                    // The one hint that needs a third line in Arabic: it names
                    // the default and the silent-mode rule in one sentence.
                    supportingMaxLines = 3,
                    onCheckedChange = { update(fx.copy(sound = it)) },
                )
            }
        }

        // A tap that plays the sound on demand, and says why when it stays
        // quiet: otherwise "the sound does nothing" has no visible reason.
        item(key = "preview") {
            SettingsGroup(null) {
                NavigationRow(
                    index = 0,
                    count = 1,
                    icon = Icons.Rounded.PlayCircle,
                    title = stringResource(R.string.fx_test),
                    supporting = stringResource(R.string.fx_test_summary),
                    onClick = {
                        val message = when (FxSound.play(context)) {
                            FxPlayResult.PLAYED -> null
                            FxPlayResult.OFF -> R.string.fx_test_off
                            FxPlayResult.SILENT -> R.string.fx_test_silent
                            FxPlayResult.NOT_READY -> R.string.fx_test_loading
                        }
                        if (message != null) {
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }
}
