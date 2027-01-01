package ai.opencode.feature.settings

import ai.opencode.core.store.observe
import ai.opencode.core.ui.OpenCodeErrorText
import ai.opencode.feature.system.updates.UpdateFailure
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

/** Settings › Updates: check the fork's stable release, download it, verify SHA-256 and open Android's installer. */
@Composable
fun UpdatesSettingsView(store: SettingsStore) {
    val state by store.observe { it.update }
    LaunchedEffect(store) {
        store.send(SettingsFeature.Action.Update(UpdateFeature.Action.Task))
    }
    val phase = state.phase
    val footer = stringResource(R.string.settings_updates_footer)
    SettingsPageScaffold(title = stringResource(R.string.settings_updates_title), store = store) {
        settingsSection(
            key = "updates",
            footer = footerText(footer),
        ) {
            SettingsRow(
                title = stringResource(R.string.settings_updates_current_version),
                symbol = null,
                value = AppVersion.current.displayLabel,
            )
            SettingsDivider()
            when (phase) {
                UpdateFeature.Phase.Checking -> {
                    SettingsRowFrame {
                        SettingsRowText(stringResource(R.string.settings_updates_checking), null, Modifier.weight(1f))
                    }
                    SettingsDivider()
                }
                UpdateFeature.Phase.UpToDate -> {
                    SettingsRowFrame {
                        SettingsRowText(stringResource(R.string.settings_updates_up_to_date), null, Modifier.weight(1f))
                    }
                    SettingsDivider()
                }
                UpdateFeature.Phase.Available, UpdateFeature.Phase.Downloading, UpdateFeature.Phase.Ready -> {
                    state.manifest?.let { manifest ->
                        SettingsRow(
                            title = stringResource(R.string.settings_updates_available, manifest.versionName),
                            symbol = null,
                            value = if (phase == UpdateFeature.Phase.Ready) stringResource(R.string.settings_updates_ready) else null,
                        )
                        SettingsDivider()
                    }
                    when (phase) {
                        UpdateFeature.Phase.Available -> SettingsButtonRow(
                            title = stringResource(R.string.settings_updates_download),
                            onClick = { store.send(SettingsFeature.Action.Update(UpdateFeature.Action.DownloadTapped)) },
                        )
                        UpdateFeature.Phase.Downloading -> SettingsRowFrame {
                            SettingsRowText(
                                stringResource(R.string.settings_updates_downloading, state.progress),
                                null,
                                Modifier.weight(1f),
                            )
                        }
                        UpdateFeature.Phase.Ready -> SettingsButtonRow(
                            title = stringResource(R.string.settings_updates_install),
                            onClick = { store.send(SettingsFeature.Action.Update(UpdateFeature.Action.InstallTapped)) },
                        )
                        else -> Unit
                    }
                    SettingsDivider()
                }
                else -> Unit
            }
            SettingsButtonRow(
                title = if (phase == UpdateFeature.Phase.Checking) {
                    stringResource(R.string.settings_updates_checking)
                } else {
                    stringResource(R.string.settings_updates_check)
                },
                enabled = !state.isBusy,
                onClick = { store.send(SettingsFeature.Action.Update(UpdateFeature.Action.CheckTapped)) },
            )
            state.failure?.let { failure ->
                SettingsDivider()
                SettingsRowFrame {
                    OpenCodeErrorText(stringResource(failure.messageRes()), style = SettingsText.summary)
                }
            }
            if (state.installPermissionNeeded) {
                SettingsDivider()
                SettingsRowFrame {
                    SettingsFooterText(stringResource(R.string.settings_updates_permission_hint), Modifier.weight(1f))
                }
            }
        }
    }
}

@StringRes
private fun UpdateFailure.messageRes(): Int = when (this) {
    UpdateFailure.CheckFailed -> R.string.settings_updates_error_check
    UpdateFailure.DownloadFailed -> R.string.settings_updates_error_download
    UpdateFailure.ChecksumMismatch -> R.string.settings_updates_error_checksum
    UpdateFailure.InstallFailed -> R.string.settings_updates_error_install
}
