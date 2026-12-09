package ai.opencode.feature.settings.engine

import ai.opencode.core.sharing.SharedStore
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.settings.SettingsTestShared
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.engine.EngineSource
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
        store.finish()

        assertTrue(store.state.engine is EngineState.Installed)
        assertEquals(EngineUpdateMode.NOTIFY, store.state.mode)
        assertTrue(store.state.updateAvailable)
    }

    @Test
    fun installRunsAndClearsBusy() = runTest {
        val store = store(
            client(install = { onProgress ->
                onProgress(5, 10)
                onProgress(10, 10)
                Result.success(Unit)
            }),
        )

        store.send(EngineSettingsFeature.Action.InstallTapped)
        assertTrue(store.state.busy)

        store.finish()
        assertFalse(store.state.busy)
        assertTrue(store.state.progress == null)
    }

    @Test
    fun checkUpdateNowMarksAvailable() = runTest {
        val store = store(
            client(latest = EngineUpdateInfo("opencode-termux-1.20.27-aarch64.tar.gz", "def")),
        )

        store.send(EngineSettingsFeature.Action.CheckUpdateTapped)
        assertTrue(store.state.checkingUpdate)

        store.finish()
        assertTrue(store.state.updateAvailable)
        assertFalse(store.state.checkingUpdate)
    }

    @Test
    fun checkUpdateNowMarksNoneWhenUpToDate() = runTest {
        val store = store(client())

        store.send(EngineSettingsFeature.Action.CheckUpdateTapped)
        assertTrue(store.state.checkingUpdate)

        store.finish()
        assertFalse(store.state.checkingUpdate)
        assertFalse(store.state.updateAvailable)
        assertTrue(store.state.updateNone)
    }

    @Test
    fun modeSelectionPersists() = runTest {
        val store = store(client())

        store.send(EngineSettingsFeature.Action.ModeSelected(EngineUpdateMode.OFF))
        assertEquals(EngineUpdateMode.OFF, store.state.mode)
        assertEquals(EngineUpdateMode.OFF, shared.get(ServerSharedKeys.engineUpdateMode))
        assertFalse(store.state.busy)

        store.finish()
    }

    @Test
    fun sourceSelectionPersists() = runTest {
        val store = store(client())

        store.send(EngineSettingsFeature.Action.SourceSelected(EngineSource.NEMOOBC))
        assertEquals(EngineSource.NEMOOBC, store.state.source)
        assertEquals(EngineSource.NEMOOBC, shared.get(ServerSharedKeys.engineSource))

        store.finish()
    }
}
