package ai.opencode.feature.settings.engine

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.sharing.shared
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.feature.system.appupdate.AppUpdate
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.engine.EngineSource
import ai.opencode.server.engine.EngineSourceInfo
import ai.opencode.server.engine.EngineState
import ai.opencode.server.engine.EngineUpdateMode
import ai.opencode.server.engine.LocalEngineClient
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Settings › Local engine: install, start/stop, update and uninstall the embedded engine. */
class EngineSettingsFeature : Reducer<EngineSettingsFeature.State, EngineSettingsFeature.Action> {
    data class State(
        val engine: EngineState = EngineState.NotInstalled,
        val mode: EngineUpdateMode = EngineUpdateMode.NOTIFY,
        val source: EngineSource = EngineSource.OURS,
        val sourceInfos: List<EngineSourceInfo> = emptyList(),
        val allFilesAccess: Boolean = false,
        val updateAvailable: Boolean = false,
        val checkingUpdate: Boolean = false,
        val updateNone: Boolean = false,
        val appUpdateChecking: Boolean = false,
        val appUpdateNone: Boolean = false,
        val appUpdateTag: String? = null,
        val appUpdateUrl: String? = null,
        val progress: Progress? = null,
        val busy: Boolean = false,
    ) {
        data class Progress(val downloaded: Long, val total: Long?)
    }

    sealed interface Action {
        data object Task : Action
        data class EngineChanged(val engine: EngineState) : Action
        data class ModeChanged(val mode: EngineUpdateMode) : Action
        data class SourceChanged(val source: EngineSource) : Action
        data class FilesAccessChanged(val allowed: Boolean) : Action
        data class SourceInfosChanged(val infos: List<EngineSourceInfo>) : Action
        data class UpdateCheckFinished(val available: Boolean) : Action
        data object InstallTapped : Action
        data object UpdateTapped : Action
        data object CheckUpdateTapped : Action
        data class ManualUpdateCheckFinished(val available: Boolean) : Action
        data object AppUpdateCheckTapped : Action
        data class AppUpdateCheckFinished(val tag: String?, val url: String?) : Action
        data object AppUpdateOpenTapped : Action
        data object FilesAccessTapped : Action
        data object StartTapped : Action
        data object StopTapped : Action
        data object UninstallTapped : Action
        data class ModeSelected(val mode: EngineUpdateMode) : Action
        data class SourceSelected(val source: EngineSource) : Action
        data class DownloadProgress(val downloaded: Long, val total: Long?) : Action
        data object BusyFinished : Action
    }

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        val client = dependency(LocalEngineClient)
        return when (action) {
            Action.Task -> Reduced(
                state,
                Effect.merge(
                    Effect.run { send ->
                        var epoch = client.epoch()
                        send(Action.EngineChanged(client.state()))
                        while (true) {
                            client.changed(epoch)
                            epoch = client.epoch()
                            send(Action.EngineChanged(client.state()))
                        }
                    },
                    Effect.run { send ->
                        send(Action.ModeChanged(shared(ServerSharedKeys.engineUpdateMode).value))
                        send(Action.SourceChanged(shared(ServerSharedKeys.engineSource).value))
                        send(Action.FilesAccessChanged(client.hasAllFilesAccess()))
                        send(Action.SourceInfosChanged(client.sourceInfos()))
                        send(Action.UpdateCheckFinished(client.latestUpdate() != null))
                    },
                ),
            )

            is Action.EngineChanged -> Reduced(state.copy(engine = action.engine))
            is Action.ModeChanged -> Reduced(state.copy(mode = action.mode))
            is Action.SourceChanged -> Reduced(state.copy(source = action.source))
            is Action.FilesAccessChanged -> Reduced(state.copy(allFilesAccess = action.allowed))
            is Action.SourceInfosChanged -> Reduced(state.copy(sourceInfos = action.infos))
            Action.FilesAccessTapped -> Reduced(state, Effect.run { client.openAllFilesAccess() })
            is Action.UpdateCheckFinished -> Reduced(
                state.copy(
                    updateAvailable = action.available,
                    checkingUpdate = false,
                    updateNone = if (action.available) false else state.updateNone,
                ),
            )

            is Action.ManualUpdateCheckFinished -> Reduced(
                state.copy(checkingUpdate = false, updateAvailable = action.available, updateNone = !action.available),
            )

            Action.AppUpdateCheckTapped ->
                if (state.appUpdateChecking || state.busy) Reduced(state)
                else {
                    val appContext = dependency(AppContext).applicationContext
                    Reduced(
                        state.copy(
                            appUpdateChecking = true,
                            appUpdateNone = false,
                            appUpdateTag = null,
                            appUpdateUrl = null,
                        ),
                        Effect.run { send ->
                            val found = try {
                                AppUpdate.checkNow(appContext)
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Exception) {
                                null
                            }
                            send(Action.AppUpdateCheckFinished(found?.first, found?.second))
                        },
                    )
                }

            is Action.AppUpdateCheckFinished -> Reduced(
                state.copy(
                    appUpdateChecking = false,
                    appUpdateNone = action.tag == null,
                    appUpdateTag = action.tag,
                    appUpdateUrl = action.url,
                ),
            )

            Action.AppUpdateOpenTapped -> {
                val appContext = dependency(AppContext).applicationContext
                Reduced(
                    state,
                    Effect.run {
                        val url = state.appUpdateUrl ?: return@run
                        runCatching {
                            appContext.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
            }

            Action.CheckUpdateTapped ->
                if (state.checkingUpdate || state.busy) Reduced(state)
                else Reduced(
                    state.copy(checkingUpdate = true, updateNone = false),
                    Effect.run { send -> send(Action.ManualUpdateCheckFinished(client.latestUpdate() != null)) },
                )

            Action.InstallTapped -> install(state, client, update = false)
            Action.UpdateTapped -> install(state, client, update = true)
            Action.StartTapped -> Reduced(state, Effect.run { client.start() })
            Action.StopTapped -> Reduced(state, Effect.run { client.stop() })
            Action.UninstallTapped ->
                if (state.busy) Reduced(state)
                else Reduced(
                    state.copy(busy = true),
                    Effect.run { send ->
                        client.uninstall()
                        send(Action.BusyFinished)
                    },
                )

            is Action.ModeSelected -> {
                shared(ServerSharedKeys.engineUpdateMode).set(action.mode)
                Reduced(state.copy(mode = action.mode))
            }

            is Action.SourceSelected -> {
                shared(ServerSharedKeys.engineSource).set(action.source)
                Reduced(state.copy(source = action.source))
            }

            is Action.DownloadProgress ->
                Reduced(state.copy(progress = State.Progress(action.downloaded, action.total)))

            Action.BusyFinished -> Reduced(
                state.copy(busy = false, progress = null),
                Effect.run { send ->
                    send(Action.EngineChanged(client.state()))
                    send(Action.UpdateCheckFinished(client.latestUpdate() != null))
                },
            )
        }
    }

    private fun install(
        state: State,
        client: LocalEngineClient,
        update: Boolean,
    ): Reduced<State, Action> {
        if (state.busy) return Reduced(state)
        return Reduced(
            state.copy(busy = true, progress = State.Progress(0, null)),
            Effect.run { send ->
                coroutineScope {
                    val progress = Channel<Pair<Long, Long?>>(Channel.UNLIMITED)
                    val forward = launch {
                        for ((downloaded, total) in progress) {
                            send(Action.DownloadProgress(downloaded, total))
                        }
                    }
                    if (update) {
                        client.updateNow { downloaded, total -> progress.trySend(downloaded to total) }
                    } else {
                        client.install { downloaded, total -> progress.trySend(downloaded to total) }
                    }
                    progress.close()
                    forward.join()
                    send(Action.BusyFinished)
                }
            },
        )
    }
}
