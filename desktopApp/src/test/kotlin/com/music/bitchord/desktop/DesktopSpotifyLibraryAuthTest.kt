package com.music.bitchord.desktop

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopSpotifyLibraryAuthTest {

    @AfterTest
    fun restoreProviders() {
        DesktopSpotifyLibraryAuth.invalidate()
        DesktopSpotifyLibraryAuth.fxAvailableProvider = { DesktopPoTokenWebView.available }
        DesktopSpotifyLibraryAuth.fxStartedProvider = { DesktopPoTokenWebView.isStarted }
        DesktopSpotifyLibraryAuth.webEngineHarvester = { DesktopSpotifyLibraryAuth.harvestViaWebEngine(it) }
    }

    @Test
    fun harvestViaWebEngineChecksFxAvailabilityBeforePlatformRunLater() = runBlocking {
        val checked = AtomicBoolean(false)
        DesktopSpotifyLibraryAuth.fxAvailableProvider = {
            checked.set(true)
            false
        }

        val result = DesktopSpotifyLibraryAuth.harvestViaWebEngine("dummy-sp-dc")

        assertTrue(checked.get())
        assertNull(result)
    }

    @Test
    fun accessTokenHarvestSurvivesCallerCancellationAndCachesForNextCaller() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<DesktopSpotifyLibraryAuth.HarvestedToken>()
        val harvestCount = AtomicInteger(0)
        DesktopSpotifyLibraryAuth.webEngineHarvester = {
            harvestCount.incrementAndGet()
            started.complete(Unit)
            release.await()
        }

        val firstCaller = launch {
            DesktopSpotifyLibraryAuth.accessToken("sp-dc-cancel-test")
        }
        started.await()
        // Simulate Now Playing Details LaunchedEffect cancelling mid-harvest.
        firstCaller.cancel()
        firstCaller.join()

        release.complete(
            DesktopSpotifyLibraryAuth.HarvestedToken("tok-survived", System.currentTimeMillis() + 600_000L, "cid"),
        )

        val secondCallerToken = DesktopSpotifyLibraryAuth.accessToken("sp-dc-cancel-test")
        assertEquals("tok-survived", secondCallerToken)
        assertEquals(1, harvestCount.get(), "Cancelled caller must not force a duplicate harvest")
    }

    @Test
    fun concurrentAccessTokenCallersShareSingleFlightHarvest() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<DesktopSpotifyLibraryAuth.HarvestedToken>()
        val harvestCount = AtomicInteger(0)
        DesktopSpotifyLibraryAuth.webEngineHarvester = {
            harvestCount.incrementAndGet()
            started.complete(Unit)
            release.await()
        }

        val callerA = async { DesktopSpotifyLibraryAuth.accessToken("sp-dc-shared-test") }
        started.await()
        val callerB = async { DesktopSpotifyLibraryAuth.accessToken("sp-dc-shared-test") }

        release.complete(
            DesktopSpotifyLibraryAuth.HarvestedToken("tok-shared", System.currentTimeMillis() + 600_000L, "cid"),
        )

        assertEquals("tok-shared", callerA.await())
        assertEquals("tok-shared", callerB.await())
        assertEquals(1, harvestCount.get())
    }

}
