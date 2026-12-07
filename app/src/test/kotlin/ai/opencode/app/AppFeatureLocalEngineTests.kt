package ai.opencode.app

import ai.opencode.core.sharing.shared
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.settings.onboarding.ResonanceFeature
import ai.opencode.server.LocalNetworkPermission
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.ServerLinkClient
import ai.opencode.server.ServerSharedKeys
import ai.opencode.server.engine.EngineSource
import ai.opencode.server.engine.LocalEngineClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** First run with the embedded engine installed: launch lands on the local server, no pairing. */
class AppFeatureLocalEngineTests {
    @get:Rule val isolation = TestIsolationRule()

    private val shared = AppTestShared()
    private lateinit var effects: CoroutineScope

    private val local = OpenCodeServer(url = "http://127.0.0.1:4096", username = "opencode", password = "local-secret")

    private fun TestScope.store(
        client: OpenCodeClient = OpenCodeClient.testValue.copy(
            health = {},
            homeSnapshot = { emptySnapshot },
        ),
        engine: LocalEngineClient = LocalEngineClient.testValue.copy(ensureLocalServer = { local }),
    ): TestStore<AppFeature.State, AppFeature.Action> {
        effects = detachedScope(coroutineContext)
        return shared.appStore(shared.appState(), effects) {
            this[OpenCodeClient] = client
            this[LocalEngineClient] = engine
            this[ServerLinkClient] = ServerLinkClient.testValue.copy(probe = { it })
            this[LocalNetworkPermission] = LocalNetworkPermission.testValue
        }
    }

    @Test
    fun taskConnectsToTheLocalEngineWhenNothingIsSaved() = runTest {
        val store = store()
        store.exhaustive = false

        store.send(AppFeature.Action.Task)
        store.receiveCase<AppFeature.Action.LocalEngineReady> { state ->
            assertEquals(local.persistenceID, state.savedServer.value?.persistenceID)
            assertEquals(AppFeature.State.Connection.Connecting, state.connection)
            state
        }
        assertTrue(store.state.savedServers.value.any { it.persistenceID == local.persistenceID })

        effects.skipInFlightEffects()
        store.finish()
    }

    /** First run, nothing installed: Run on This Phone installs the engine and lands on it, no pairing. */
    @Test
    fun installLocalEngineFromOnboardingConnects() = runTest {
        val store = store(
            engine = LocalEngineClient.testValue.copy(
                ensureLocalServer = { local },
                install = { onProgress ->
                    onProgress(5, 10)
                    onProgress(10, 10)
                    Result.success(Unit)
                },
            ),
        )
        store.exhaustive = false

        store.send(
            AppFeature.Action.Resonance(
                ResonanceFeature.Action.Delegate(ResonanceFeature.Request.InstallLocalEngine),
            ),
        )
        store.receiveCase<AppFeature.Action.LocalEngineReady> { state ->
            assertEquals(local.persistenceID, state.savedServer.value?.persistenceID)
            assertEquals(AppFeature.State.Connection.Connecting, state.connection)
            assertTrue(state.localEngineProgress == null)
            state
        }
        assertTrue(store.state.savedServers.value.any { it.persistenceID == local.persistenceID })

        effects.skipInFlightEffects()
        store.finish()
    }

    /** First run: picking nemoobc on the onboarding persists the same preference Settings uses. */
    @Test
    fun onboardingSourceSelectionPersists() = runTest {
        val store = store()
        store.exhaustive = false

        store.send(
            AppFeature.Action.Resonance(
                ResonanceFeature.Action.Delegate(ResonanceFeature.Request.SelectLocalEngineSource(EngineSource.NEMOOBC)),
            ),
        )
        assertEquals(EngineSource.NEMOOBC, store.state.localEngineSource)
        assertEquals(EngineSource.NEMOOBC, store.withDependencies { shared(ServerSharedKeys.engineSource).value })

        effects.skipInFlightEffects()
        store.finish()
    }

    @Test
    fun taskWithoutEngineWaitsForPairing() = runTest {
        effects = detachedScope(coroutineContext)
        val store = shared.appStore(shared.appState(), effects) {
            this[OpenCodeClient] = OpenCodeClient.testValue
            this[LocalEngineClient] = LocalEngineClient.testValue.copy(ensureLocalServer = { null })
        }

        store.send(AppFeature.Action.Task)
        store.finish()
        assertEquals(AppFeature.State.Connection.Idle, store.state.connection)
        assertTrue(store.state.savedServers.value.isEmpty())

        effects.skipInFlightEffects()
        store.finish()
    }
}
