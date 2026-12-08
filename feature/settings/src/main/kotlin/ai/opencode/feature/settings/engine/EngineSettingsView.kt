package ai.opencode.feature.settings.engine

import ai.opencode.core.store.collectState
import ai.opencode.core.store.scope
import ai.opencode.feature.settings.R
import ai.opencode.feature.settings.SettingsButtonRow
import ai.opencode.feature.settings.SettingsDivider
import ai.opencode.feature.settings.SettingsFeature
import ai.opencode.feature.settings.SettingsPageScaffold
import ai.opencode.feature.settings.SettingsSegmentedControl
import ai.opencode.feature.settings.SettingsStore
import ai.opencode.feature.settings.SettingsValueRow
import ai.opencode.feature.settings.footerText
import ai.opencode.feature.settings.settingsSection
import ai.opencode.server.engine.EngineState
import ai.opencode.server.engine.EngineUpdateMode
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** Settings › Local engine: the embedded engine's status and controls. */
@Composable
fun EngineSettingsView(store: SettingsStore) {
    val engine = remember(store) {
        store.scope(
            state = { it.engine },
            action = { action: EngineSettingsFeature.Action -> SettingsFeature.Action.Engine(action) },
        )
    }
    val stateOrNull by engine.collectState()
    LaunchedEffect(engine) { engine.send(EngineSettingsFeature.Action.Task) }
    val send = engine::send

    val statusHeader = stringResource(R.string.settings_engine_status_header)
    val updatesHeader = stringResource(R.string.settings_engine_mode_title)
    val updatesFooter = stringResource(R.string.settings_engine_mode_footer)
    val modeTitles = EngineUpdateMode.entries.associateWith { modeTitle(it) }
    val filesHeader = stringResource(R.string.settings_engine_files_title)
    val filesFooter = stringResource(R.string.settings_engine_files_footer)
    val status = stateOrNull?.engine?.let { statusText(it) }

    SettingsPageScaffold(title = stringResource(R.string.settings_engine_title), store = store) {
        val state = stateOrNull ?: return@SettingsPageScaffold
        val current = state.engine
        val installed = current !is EngineState.NotInstalled
        val (statusTitle, statusSummary) = status ?: ("" to "")

        settingsSection(key = "status", header = statusHeader) {
            SettingsValueRow(title = statusTitle, value = statusSummary)
            if (state.busy) {
                SettingsDivider(inset = true)
                val progress = state.progress
                SettingsValueRow(
                    title = stringResource(R.string.settings_engine_downloading),
                    value = progress?.let { progressText(it) } ?: "",
                )
            }
            if (!installed && !state.busy) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(R.string.settings_engine_install),
                    onClick = { send(EngineSettingsFeature.Action.InstallTapped) },
                )
            }
            if (installed && !state.busy) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(
                        if (state.checkingUpdate) R.string.settings_engine_checking_update else R.string.settings_engine_check_update,
                    ),
                    enabled = !state.checkingUpdate,
                    onClick = { send(EngineSettingsFeature.Action.CheckUpdateTapped) },
                )
            }
            if (installed && state.updateAvailable && !state.busy) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(R.string.settings_engine_update),
                    onClick = { send(EngineSettingsFeature.Action.UpdateTapped) },
                )
            }
            if (installed && current !is EngineState.Running && !state.busy) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(R.string.settings_engine_start),
                    onClick = { send(EngineSettingsFeature.Action.StartTapped) },
                )
            }
            if (current is EngineState.Running && !state.busy) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(R.string.settings_engine_stop),
                    onClick = { send(EngineSettingsFeature.Action.StopTapped) },
                )
            }
            if (installed && !state.busy) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(R.string.settings_engine_uninstall),
                    destructive = true,
                    onClick = { send(EngineSettingsFeature.Action.UninstallTapped) },
                )
            }
        }

        settingsSection(
            key = "updates",
            header = updatesHeader,
            footer = footerText(updatesFooter),
        ) {
            SettingsSegmentedControl(
                options = EngineUpdateMode.entries,
                selected = state.mode,
                title = { modeTitles.getValue(it) },
                onSelect = { send(EngineSettingsFeature.Action.ModeSelected(it)) },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        settingsSection(
            key = "files",
            header = filesHeader,
            footer = footerText(filesFooter),
        ) {
            SettingsValueRow(
                title = stringResource(R.string.settings_engine_files_title),
                value = stringResource(
                    if (state.allFilesAccess) R.string.settings_engine_files_granted else R.string.settings_engine_files_not_granted,
                ),
            )
            if (!state.allFilesAccess) {
                SettingsDivider(inset = true)
                SettingsButtonRow(
                    title = stringResource(R.string.settings_engine_files_allow),
                    onClick = { send(EngineSettingsFeature.Action.FilesAccessTapped) },
                )
            }
        }
    }
}

@Composable
private fun statusText(engine: EngineState): Pair<String, String> = when (engine) {
    EngineState.NotInstalled -> stringResource(R.string.settings_engine_status_not_installed) to
        stringResource(R.string.settings_engine_status_not_installed_summary)
    is EngineState.Installed -> stringResource(R.string.settings_engine_status_installed) to
        (bundleVersion(engine.bundle)?.let { stringResource(R.string.settings_engine_status_version, it) }
            ?: stringResource(R.string.settings_engine_status_installed_summary))
    EngineState.Starting -> stringResource(R.string.settings_engine_status_starting) to
        stringResource(R.string.settings_engine_status_installed_summary)
    is EngineState.Running -> stringResource(R.string.settings_engine_status_running) to
        (bundleVersion(engine.bundle)?.let { stringResource(R.string.settings_engine_status_version, it) }
            ?: stringResource(R.string.settings_engine_status_running_summary))
    is EngineState.Failed -> stringResource(R.string.settings_engine_status_failed) to failureText(engine.kind)
}

private fun bundleVersion(bundle: String): String? =
    Regex("""opencode-termux-(.+?)-[^\s]+\.tar\.gz""").find(bundle)?.groupValues?.get(1)

@Composable
private fun failureText(kind: EngineState.Failure): String = stringResource(
    when (kind) {
        EngineState.Failure.Download -> R.string.settings_engine_failure_download
        EngineState.Failure.Checksum -> R.string.settings_engine_failure_checksum
        EngineState.Failure.Layout -> R.string.settings_engine_failure_layout
        EngineState.Failure.EngineStart -> R.string.settings_engine_failure_start
        EngineState.Failure.Unknown -> R.string.settings_engine_failure_unknown
    },
)

@Composable
private fun modeTitle(mode: EngineUpdateMode): String = stringResource(
    when (mode) {
        EngineUpdateMode.NOTIFY -> R.string.settings_engine_mode_notify
        EngineUpdateMode.OFF -> R.string.settings_engine_mode_off
    },
)

@Composable
private fun progressText(progress: EngineSettingsFeature.State.Progress): String {
    val total = progress.total
    return if (total != null && total > 0) {
        stringResource(R.string.settings_engine_progress_percent, (progress.downloaded * 100 / total).toInt())
    } else {
        stringResource(R.string.settings_engine_progress_size, progress.downloaded / 1_000_000)
    }
}
