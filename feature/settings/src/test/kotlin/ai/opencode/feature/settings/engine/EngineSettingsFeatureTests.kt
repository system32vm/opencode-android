package ai.opencode.feature.settings.engine

import ai.opencode.core.sharing.SharedStore
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.core.testing.eventually
import ai.opencode.feature.settings.SettingsTestShared
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.engine.EngineState
import ai.opencode.server.engine.EngineUpdateInfo
import ai.opencode.server.engine.EngineUpdateMode
import ai.opencode.server.engine.LocalEngineClient
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class EngineSettingsFeatureTests {
    @get:Rule val isolation = TestIsolationRule()

    private val shared = SettingsTestShared()

    private fun client(
        state: EngineState = EngineState.NotInstalled,
        install: suspend ((Long, Long?) -> Unit) -> Result<Unit> = { Result.success(Unit) },
        latest: EngineUpdateInfo? = null,
    ): LocalEngineClient = LocalEngineClient.testValue.copy(
        state = { state },
        epoch = { 0 },
        changed = { awaitCancellation() },
        install = install,
        latestUpdate = { latest },
    )

    private fun TestScope.store(
        client: LocalEngineClient,
    ): TestStore<EngineSettingsFeature.State, EngineSettingsFeature.Action> {
        val store = TestStore(EngineSettingsFeature.State(), EngineSettingsFeature(), this) {
            this[SharedStore] = shared.store
            this[LocalEngineClient] = client
        }
        store.exhaustive = false
        return store
    }

    @Test
    fun taskReadsStateModeAndUpdate() = runTest {
        val store = store(
            client(
                state = EngineState.Installed("opencode-termux-1.20.23-aarch64.tar.gz abc"),
                latest = EngineUpdateInfo("opencode-termux-1.20.24-aarch64.tar.gz", "def"),
            ),
        )

        store.send(EngineSettingsFeature.Action.Task)
        assertTrue(eventually { store.state.engine is EngineState.Installed && store.state.updateAvailable })
        assertEquals(EngineUpdateMode.NOTIFY, store.state.mode)
        assertTrue(store.state.updateAvailable)

        store.finish()
    }

    @Test
    fun installRunsAndClearsBusy() = runTest {
        val progress = mutableListOf<Pair<Long, Long?>>()
        val store = store(
            client(install = { onProgress ->
                onProgress(5, 10)
                onProgress(10, 10)
                Result.success(Unit)
            }),
        )

        store.send(EngineSettingsFeature.Action.InstallTapped)
        assertTrue(eventually { !store.state.busy && store.state.progress == null })

        store.finish()
    }

    @Test
    fun modeSelectionPersists() = runTest {
        val store = store(client())

        store.send(EngineSettingsFeature.Action.ModeSelected(EngineUpdateMode.AUTO))
        assertEquals(EngineUpdateMode.AUTO, store.state.mode)
        assertEquals(EngineUpdateMode.AUTO, shared.get(ServerSharedKeys.engineUpdateMode))
        assertFalse(store.state.busy)

        store.finish()
    }
}
