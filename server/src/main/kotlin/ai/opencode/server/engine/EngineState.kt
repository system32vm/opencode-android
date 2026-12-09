package ai.opencode.server.engine

import kotlinx.serialization.Serializable

/** Lifecycle of the embedded engine as the UI sees it. Messages never carry secrets. */
sealed interface EngineState {
    data object NotInstalled : EngineState
    data class Installed(val bundle: String) : EngineState
    data object Starting : EngineState
    data class Running(val bundle: String) : EngineState
    data class Failed(val kind: Failure) : EngineState

    enum class Failure { Download, Checksum, Layout, EngineStart, Unknown }
}

data class EngineUpdateInfo(val bundle: String, val sha256: String)

/** Whether updates are announced; [NOTIFY] is the default. An update never installs on its own: the user taps Update. */
@Serializable
enum class EngineUpdateMode { NOTIFY, OFF }

/** Which published bundle source is tried first; the other remains the fallback. */
@Serializable
enum class EngineSource { OURS, NEMOOBC }

/** A source's newest published bundle, as the source pickers show it. */
data class EngineSourceInfo(val source: EngineSource, val version: String, val updatedAtEpochMs: Long)
