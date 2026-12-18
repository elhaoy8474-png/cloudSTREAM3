package com.kodastream.app.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.LightMode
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
import com.kodastream.app.fx.FxSettings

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
    }
}
