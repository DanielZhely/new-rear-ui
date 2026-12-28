package com.newrearui.launcher.service

import com.newrearui.launcher.data.PanelConfig
import com.newrearui.launcher.data.WeatherReading
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric only for run()'s exception guard below: it calls android.util.Log, which
// the plain JVM's android.jar stub throws on ("not mocked") — Robolectric's shadow is
// what lets a bad tick actually get logged instead of the test itself blowing up.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherPollTest {
    private val typed = PanelConfig.DEFAULT.copy(
        weatherPlace = "bucharest", weatherPlaceLabel = "Bucharest, Romania",
        weatherLat = 44.4, weatherLon = 26.1,
    )
    private val reading = WeatherReading(14f, 61, true, "Bucharest, Romania", 1L)

    @Before fun awake() { PanelAwake.setDozing(false); WeatherPoll.remember(typed, null) }
    @After fun restore() { PanelAwake.setDozing(false); WeatherPoll.remember(typed, null) }

    @Test fun `the typed place is the target when the phone is not asked`() {
        val t = WeatherPoll.target(typed, fix = null)!!
        assertEquals(44.4, t.latitude, 1e-9); assertEquals(26.1, t.longitude, 1e-9)
        assertEquals("Bucharest, Romania", t.label)
    }

    @Test fun `a device fix wins, labelled Here, or unlabelled when a place is also typed`() {
        val alone = WeatherPoll.target(PanelConfig.DEFAULT.copy(weatherUseDevice = true), fix = 51.5 to -0.1)!!
        assertEquals("Here", alone.label); assertEquals(51.5, alone.latitude, 1e-9)
        val both = WeatherPoll.target(typed.copy(weatherUseDevice = true), fix = 51.5 to -0.1)!!
        assertEquals("", both.label); assertEquals(-0.1, both.longitude, 1e-9)
    }

    @Test fun `no fix falls back to the typed place, and no place at all is no target`() {
        assertEquals("Bucharest, Romania", WeatherPoll.target(typed.copy(weatherUseDevice = true), fix = null)!!.label)
        assertNull(WeatherPoll.target(PanelConfig.DEFAULT, fix = null))
        assertNull(WeatherPoll.target(typed.copy(weatherLat = null), fix = null))   // typed but unresolved
    }

    @Test fun `a tick fetches for the target, keeps the reading, and tells the service`() = runBlocking {
        var told: WeatherReading? = null
        val poll = WeatherPoll(fetch = { reading }, fix = { null }, configNow = { typed }, onReading = { told = it })
        poll.tick()
        assertEquals(reading, WeatherPoll.readingFor(typed)); assertEquals(reading, told)
    }

    @Test fun `a failed fetch keeps the last reading and says nothing`() = runBlocking {
        WeatherPoll.remember(typed, reading)
        var told = 0
        WeatherPoll(fetch = { null }, fix = { null }, configNow = { typed }, onReading = { told++ }).tick()
        assertEquals(reading, WeatherPoll.readingFor(typed)); assertEquals(0, told)
    }

    @Test fun `cached weather never crosses cities or location modes in a rear payload`() {
        WeatherPoll.remember(typed, reading)
        fun sentToRear(config: PanelConfig) = com.newrearui.launcher.data.StatePayload.decode(
            WeatherPoll.payload(com.newrearui.launcher.data.PanelState.EMPTY, config),
        ).weather
        assertNull(sentToRear(typed.copy(weatherPlace = "Sofia")))
        assertNull(sentToRear(typed.copy(weatherUseDevice = true)))
        assertNull(sentToRear(typed.copy(weatherLat = 43.0)))
        assertEquals(reading, sentToRear(typed.copy(showDate = !typed.showDate)))
    }

    @Test fun `clearing an unresolved query allows the local fallback again`() {
        val empty = PanelConfig.DEFAULT.copy(showWeatherLine = true)
        org.junit.Assert.assertTrue(WeatherPoll.needsRefresh(empty.copy(weatherPlace = "bad query"), empty))
    }

    @Test fun `no target is no fetch`() = runBlocking {
        var fetched = 0
        WeatherPoll(fetch = { fetched++; reading }, fix = { null }, configNow = { PanelConfig.DEFAULT }, onReading = {}).tick()
        assertEquals(0, fetched)
    }

    @Test fun `while the panel is dark the loop parks before fetching`() = runBlocking {
        PanelAwake.setDozing(true)
        var fetched = 0
        val poll = WeatherPoll(fetch = { fetched++; reading }, fix = { null }, configNow = { typed }, onReading = {})
        assertNull(withTimeoutOrNull(300) { poll.run() })
        assertEquals(0, fetched)
    }

    @Test fun `a tick that throws is logged and skipped, not fatal to the loop`() = runBlocking {
        var calls = 0
        val poll = WeatherPoll(
            fetch = { calls++; if (calls == 1) throw RuntimeException("boom") else reading },
            fix = { null }, configNow = { typed }, onReading = {},
        )
        // Bypasses the five-minute wait so the second (surviving) tick runs inside the
        // test's own timeout rather than the real Cadence.WEATHER_MS.
        WeatherPoll.nudge()
        withTimeoutOrNull(300) { poll.run() }
        assertEquals(reading, WeatherPoll.readingFor(typed))
    }

    @Test fun `a nudge buffered while dark does not also fire the moment the panel wakes`() = runBlocking {
        PanelAwake.setDozing(true)
        WeatherPoll.nudge()
        var fetched = 0
        val poll = WeatherPoll(fetch = { fetched++; reading }, fix = { null }, configNow = { typed }, onReading = {})
        launch { delay(100); PanelAwake.setDozing(false) }
        withTimeoutOrNull(400) { poll.run() }
        assertEquals(1, fetched)
    }
    @Test fun `a changed place discards the previous locations in-flight response`() = runBlocking {
        var config = typed
        var told = 0
        val poll = WeatherPoll(fetch = {
            config = typed.copy(weatherLat = 51.5, weatherLon = -0.1, weatherPlaceLabel = "London")
            reading
        }, fix = { null }, configNow = { config }, onReading = { told++ })
        poll.tick()
        assertEquals(0, told)
        assertNull(WeatherPoll.readingFor(typed))
    }

    @Test fun `changing place while waiting for device location does not fetch the old target`() = runBlocking {
        var config = typed.copy(weatherUseDevice = true)
        var fetched = 0
        val poll = WeatherPoll(fetch = { fetched++; reading }, fix = {
            config = typed.copy(weatherLat = 51.5, weatherLon = -0.1, weatherPlaceLabel = "London")
            44.4 to 26.1
        }, configNow = { config }, onReading = {})
        poll.tick()
        assertEquals(0, fetched)
    }

    @Test fun `an unrelated settings change does not discard a valid reading`() = runBlocking {
        var config = typed
        var told: WeatherReading? = null
        WeatherPoll(fetch = { config = typed.copy(showDate = !typed.showDate); reading },
            fix = { null }, configNow = { config }, onReading = { told = it }).tick()
        assertEquals(reading, told)
    }

    @Test fun `disabling device location immediately refreshes the typed place`() {
        org.junit.Assert.assertTrue(WeatherPoll.needsRefresh(typed.copy(weatherUseDevice = true), typed))
    }

    @Test fun `clearing the resolved place immediately refreshes the fallback`() {
        org.junit.Assert.assertTrue(WeatherPoll.needsRefresh(typed, typed.copy(weatherLat = null, weatherLon = null, weatherPlaceLabel = "")))
    }

    @Test fun `enabling the weather line immediately requests a reading`() {
        org.junit.Assert.assertTrue(WeatherPoll.needsRefresh(typed.copy(showWeatherLine = false), typed.copy(showWeatherLine = true)))
    }

    @Test fun `typing an unresolved query alone does not fetch with previous coordinates`() {
        org.junit.Assert.assertFalse(WeatherPoll.needsRefresh(typed, typed.copy(weatherPlace = "London")))
    }

    @Test fun `canceling the weather job during a blocking fetch prevents publication`() = runBlocking {
        var told = 0
        lateinit var worker: kotlinx.coroutines.Job
        val poll = WeatherPoll(fetch = { worker.cancel(); reading }, fix = { null }, configNow = { typed }, onReading = { told++ })
        worker = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { poll.tick() }
        worker.start(); worker.join()
        assertEquals(0, told)
        assertNull(WeatherPoll.readingFor(typed))
    }

    @Test fun `a place selected during IP lookup bypasses the stale fallback fetch`() = runBlocking {
        var config = PanelConfig.DEFAULT.copy(showWeatherLine = true)
        var fetched = 0
        val poll = WeatherPoll(fetch = { fetched++; reading }, fix = { null }, configNow = { config }, onReading = {},
            ipFallback = { config = typed; Triple(51.5, -0.1, "London") })
        poll.tick()
        assertEquals(0, fetched)
    }

}
