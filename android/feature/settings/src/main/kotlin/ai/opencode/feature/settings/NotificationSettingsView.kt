package ai.opencode.feature.settings

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.sharing.SharedKeys
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeErrorText
import ai.opencode.feature.system.glyph.GlyphLightsClient
import ai.opencode.feature.system.glyph.GlyphSignal
import ai.opencode.feature.system.notifications.NotificationPermission
import ai.opencode.feature.system.notifications.PushLevel
import ai.opencode.feature.system.notifications.PushSetting
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource

/** This phone's notifications from the connected server, as Home keeps them and Settings shows them. */
data class NotificationsStatus(
    /** Null until read, and while this build offers no notifications (the row is hidden). */
    val permission: NotificationPermission? = null,
    val setting: PushSetting = PushSetting(),
    /** Whether the server sends notifications at all; null until it answers. */
    val isOffered: Boolean? = null,
    val isChanging: Boolean = false,
    val error: String? = null,
)

/** Settings → Notifications: whether the connected server notifies this phone and about what. */
@Composable
fun NotificationSettingsView(store: SettingsStore) {
    val status by store.observe { it.notifications }
    val serverName by store.observe { it.displayName }
    LaunchedEffect(store) {
        store.send(SettingsFeature.Action.Delegate(SettingsFeature.SettingsDelegate.NotificationSettingsRequested))
    }
    val blocked = status.permission == NotificationPermission.Disabled
    val unsupported = status.isOffered == false
    val isOn = status.setting.isOn && status.permission == NotificationPermission.Enabled && !unsupported
    val glyphLights = remember { dependency(GlyphLightsClient) }
    val glyphOn by remember { shared(SharedKeys.glyphLights).flow }.collectAsState()
    val glyphSection = stringResource(R.string.settings_glyph_lights_section)
    val glyphFooter = stringResource(
        when {
            Build.VERSION.SDK_INT in 34..35 && glyphLights.isVerified -> R.string.settings_glyph_lights_footer_android14_15
            Build.VERSION.SDK_INT in 34..35 -> R.string.settings_glyph_lights_footer_experimental_android14_15
            glyphLights.isVerified -> R.string.settings_glyph_lights_footer
            else -> R.string.settings_glyph_lights_footer_experimental
        },
    )
    val footer = when {
        unsupported -> stringResource(R.string.settings_notifications_unsupported_footer)
        blocked -> stringResource(R.string.settings_notifications_blocked_footer)
        isOn -> null
        else -> stringResource(R.string.settings_notifications_off_footer)
    }

    SettingsPageScaffold(title = stringResource(R.string.settings_notifications_title), store = store) {
        settingsSection(key = "server", header = serverName, footer = footer?.let { footerText(it) }) {
            SettingsToggleRow(
                stringResource(R.string.settings_notifications_title),
                checked = isOn,
                onCheckedChange = {
                    store.send(SettingsFeature.Action.Delegate(SettingsFeature.SettingsDelegate.NotificationsToggled(it)))
                },
                enabled = !unsupported && !blocked && !status.isChanging,
            )
            if (isOn) {
                SettingsDivider()
                val options = listOf(
                    SettingsMenuOption(PushLevel.All, stringResource(R.string.settings_notifications_level_all)),
                    SettingsMenuOption(PushLevel.Attention, stringResource(R.string.settings_notifications_level_attention)),
                )
                SettingsMenuRow(
                    title = stringResource(R.string.settings_notifications_notify_about),
                    value = options.first { it.value == status.setting.level }.title,
                    selection = status.setting.level,
                    options = options,
                    onSelect = {
                        store.send(SettingsFeature.Action.Delegate(SettingsFeature.SettingsDelegate.NotifyAboutPicked(it)))
                    },
                )
            }
            if (blocked && !unsupported) {
                SettingsDivider()
                SettingsButtonRow(
                    stringResource(R.string.settings_notifications_open_android_settings),
                    onClick = {
                        store.send(SettingsFeature.Action.Delegate(SettingsFeature.SettingsDelegate.AndroidNotificationSettingsTapped))
                    },
                )
            }
            status.error?.let { error ->
                SettingsDivider()
                SettingsRowFrame {
                    OpenCodeErrorText(error, style = SettingsText.summary)
                }
            }
        }
        if (glyphLights.isSupported) {
            settingsSection(
                key = "glyph",
                header = glyphSection,
                footer = footerText(glyphFooter),
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.settings_glyph_lights_toggle),
                    checked = glyphOn,
                    onCheckedChange = {
                        store.send(SettingsFeature.Action.Settings(HomeSettingsFeature.Action.GlyphLightsChanged(it)))
                    },
                )
                if (glyphOn) {
                    for ((signal, title) in listOf(
                        GlyphSignal.NeedsYou to stringResource(R.string.settings_glyph_lights_test_needs_you),
                        GlyphSignal.Finished to stringResource(R.string.settings_glyph_lights_test_finished),
                        GlyphSignal.Failed to stringResource(R.string.settings_glyph_lights_test_failed),
                        GlyphSignal.Test to stringResource(R.string.settings_glyph_lights_test_all),
                    )) {
                        SettingsDivider()
                        SettingsButtonRow(
                            title = title,
                            onClick = {
                                store.send(SettingsFeature.Action.Settings(HomeSettingsFeature.Action.GlyphLightsTestRequested(signal)))
                            },
                        )
                    }
                }
            }
        }
    }
}
