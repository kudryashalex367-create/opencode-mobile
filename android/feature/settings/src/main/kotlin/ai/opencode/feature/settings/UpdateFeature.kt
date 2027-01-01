package ai.opencode.feature.settings

import ai.opencode.core.dependencies.Dependency
import ai.opencode.core.store.Effect
import ai.opencode.core.store.Reduced
import ai.opencode.core.store.Reducer
import ai.opencode.core.store.cancellable
import ai.opencode.feature.system.updates.UpdateCheck
import ai.opencode.feature.system.updates.UpdateClient
import ai.opencode.feature.system.updates.UpdateDownload
import ai.opencode.feature.system.updates.UpdateFailure
import ai.opencode.feature.system.updates.UpdateManifest

/** Settings › Updates: checks the fork's stable GitHub release, downloads it and opens Android's installer. */
class UpdateFeature : Reducer<UpdateFeature.State, UpdateFeature.Action> {
    enum class Phase { Idle, Checking, UpToDate, Available, Downloading, Ready }

    data class State(
        val phase: Phase = Phase.Idle,
        val manifest: UpdateManifest? = null,
        val progress: Int = 0,
        val downloadedPath: String? = null,
        val failure: UpdateFailure? = null,
        val installPermissionNeeded: Boolean = false,
    ) {
        val isBusy: Boolean get() = phase == Phase.Checking || phase == Phase.Downloading
    }

    sealed interface Action {
        data object Task : Action
        data object CheckTapped : Action
        data object DownloadTapped : Action
        data object InstallTapped : Action
        data class CheckFinished(val result: UpdateCheck) : Action
        data class DownloadProgress(val percent: Int) : Action
        data class DownloadFinished(val result: UpdateDownload) : Action
        data class InstallLaunched(val ok: Boolean) : Action
        data object InstallPermissionRequested : Action
    }

    private val updates by Dependency(UpdateClient)

    override fun reduce(state: State, action: Action): Reduced<State, Action> {
        return when (action) {
        Action.Task -> if (state.phase == Phase.Idle) check(state) else Reduced(state)
        Action.CheckTapped ->
            if (state.phase == Phase.Checking || state.phase == Phase.Downloading) Reduced(state) else check(state)
        Action.DownloadTapped -> {
            val manifest = state.manifest
            if (manifest == null || state.phase != Phase.Available) return Reduced(state)
            val client = updates
            Reduced(
                state.copy(phase = Phase.Downloading, progress = 0, failure = null, installPermissionNeeded = false),
                Effect.run(
                    onError = { _, send -> send(Action.DownloadFinished(UpdateDownload.Failed(UpdateFailure.DownloadFailed))) },
                ) { send ->
                    val result = client.download(manifest) { percent -> send(Action.DownloadProgress(percent)) }
                    send(Action.DownloadFinished(result))
                }.cancellable(DOWNLOAD_ID, cancelInFlight = true),
            )
        }
        Action.InstallTapped -> {
            val path = state.downloadedPath
            if (path == null || state.phase != Phase.Ready) return Reduced(state)
            val client = updates
            if (!client.canInstall()) {
                Reduced(
                    state,
                    Effect.run { send ->
                        client.openInstallPermission()
                        send(Action.InstallPermissionRequested)
                    },
                )
            } else {
                Reduced(
                    state.copy(installPermissionNeeded = false, failure = null),
                    Effect.run(
                        onError = { _, send -> send(Action.InstallLaunched(false)) },
                    ) { send ->
                        send(Action.InstallLaunched(client.install(path)))
                    },
                )
            }
        }
        is Action.CheckFinished -> when (val result = action.result) {
            is UpdateCheck.Available -> {
                val same = state.manifest == result.manifest
                val path = state.downloadedPath.takeIf { same }
                Reduced(
                    state.copy(
                        phase = if (path != null) Phase.Ready else Phase.Available,
                        manifest = result.manifest,
                        progress = if (path != null) 100 else 0,
                        downloadedPath = path,
                        failure = null,
                        installPermissionNeeded = false,
                    ),
                )
            }
            UpdateCheck.UpToDate -> Reduced(
                state.copy(
                    phase = Phase.UpToDate,
                    manifest = null,
                    progress = 0,
                    downloadedPath = null,
                    failure = null,
                    installPermissionNeeded = false,
                ),
            )
            is UpdateCheck.Failed -> Reduced(
                state.copy(
                    phase = when {
                        state.downloadedPath != null && state.manifest != null -> Phase.Ready
                        state.manifest != null -> Phase.Available
                        else -> Phase.Idle
                    },
                    failure = UpdateFailure.CheckFailed,
                ),
            )
        }
        is Action.DownloadProgress -> Reduced(state.copy(progress = action.percent.coerceIn(0, 100)))
        is Action.DownloadFinished -> when (val result = action.result) {
            is UpdateDownload.Ready -> Reduced(
                state.copy(phase = Phase.Ready, progress = 100, downloadedPath = result.path, failure = null),
            )
            is UpdateDownload.Failed -> Reduced(
                state.copy(phase = Phase.Available, progress = 0, downloadedPath = null, failure = result.failure),
            )
        }
        Action.InstallPermissionRequested -> Reduced(state.copy(installPermissionNeeded = true, failure = null))
        is Action.InstallLaunched ->
            if (action.ok) {
                Reduced(state.copy(failure = null, installPermissionNeeded = false))
            } else {
                Reduced(state.copy(failure = UpdateFailure.InstallFailed))
            }
        }
    }

    private fun check(state: State): Reduced<State, Action> {
        val client = updates
        return Reduced(
            state.copy(phase = Phase.Checking, failure = null, installPermissionNeeded = false),
            Effect.run(
                onError = { _, send -> send(Action.CheckFinished(UpdateCheck.Failed(UpdateFailure.CheckFailed))) },
            ) { send ->
                send(Action.CheckFinished(client.check()))
            }.cancellable(CHECK_ID, cancelInFlight = true),
        )
    }

    private companion object {
        const val CHECK_ID = "app-update-check"
        const val DOWNLOAD_ID = "app-update-download"
    }
}
