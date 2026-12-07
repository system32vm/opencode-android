package ai.opencode.server.engine

import kotlinx.serialization.Serializable

/** Lifecycle of the embedded engine as the UI sees it. Messages never carry secrets. */
sealed interface EngineState {
    data object NotInstalled : EngineState
    data class Installed(val bundle: String) : EngineState
    data object Starting : EngineState
    data object Running : EngineState
    data class Failed(val kind: Failure) : EngineState

    enum class Failure { Download, Checksum, Layout, EngineStart, Unknown }
}

data class EngineUpdateInfo(val bundle: String, val sha256: String)

/** How the embedded engine gets its updates; [NOTIFY] is the default. */
@Serializable
enum class EngineUpdateMode { AUTO, NOTIFY, OFF }
