package dev.drishti.remote.audio

import dev.drishti.core.protocol.AudioRules
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeAudioPlayback : AudioPlayback {
    var startSucceeds: Boolean = true
    var startCalls: Int = 0
    var addCalls: Int = 0
    var stopCalls: Int = 0
    var disposeCalls: Int = 0
    val chunks = mutableListOf<ByteArray>()

    private var running: Boolean = false

    override val isRunning: Boolean
        get() = running

    override var volume: Int = AudioRules.DEFAULT_VOLUME

    override fun start(): Boolean {
        startCalls += 1
        if (!startSucceeds) {
            return false
        }
        running = true
        return true
    }

    override fun addPcm(pcm: ByteArray, offset: Int, count: Int) {
        addCalls += 1
        chunks += pcm.copyOfRange(offset, offset + count)
    }

    override fun stop() {
        stopCalls += 1
        running = false
    }

    override fun dispose() {
        disposeCalls += 1
        running = false
    }
}

private class FakeAudioFocusManager : AudioFocusManager {
    var grantFocus: Boolean = true
    var requestCalls: Int = 0
    var abandonCalls: Int = 0
    private var listener: ((AudioFocusChange) -> Unit)? = null

    override fun requestFocus(onChange: (AudioFocusChange) -> Unit): Boolean {
        requestCalls += 1
        if (!grantFocus) {
            return false
        }
        listener = onChange
        return true
    }

    override fun abandonFocus() {
        abandonCalls += 1
        listener = null
    }

    fun emit(change: AudioFocusChange) {
        val current = listener ?: return
        current(change)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SessionAudioControllerTests {
    private fun chunk(marker: Int, size: Int = AudioRules.CHUNK_BYTES): ByteArray =
        ByteArray(size) { marker.toByte() }

    @Test
    fun supportedHostStartsPlaybackAndMuteToggles() {
        val playback = FakeAudioPlayback()
        val controller = SessionAudioController(playback)
        controller.onConnected(supportsAudio = true)

        assertTrue(controller.state.value.isSupported)
        assertEquals("Mute", controller.state.value.buttonText)
        assertEquals("Mute the remote PC's system audio", controller.state.value.buttonDescription)

        val first = chunk(0x11)
        controller.onAudio(first)
        assertTrue(playback.isRunning)
        assertEquals(1, playback.startCalls)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
        assertEquals(1, playback.addCalls)
        assertArrayEquals(first, playback.chunks.last())

        controller.toggleMute()
        assertTrue(controller.state.value.isMuted)
        assertEquals("Unmute", controller.state.value.buttonText)
        assertEquals("Unmute the remote PC's system audio", controller.state.value.buttonDescription)
        assertEquals(AudioRules.MIN_VOLUME, playback.volume)

        controller.onAudio(chunk(0x22))
        assertEquals(1, playback.addCalls)

        controller.toggleMute()
        assertFalse(controller.state.value.isMuted)
        assertEquals("Mute", controller.state.value.buttonText)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)

        controller.onAudio(chunk(0x33))
        assertEquals(2, playback.addCalls)
        assertEquals(0x33.toByte(), playback.chunks.last()[0])
        assertEquals(1, playback.startCalls)

        controller.dispose()
        assertEquals(1, playback.stopCalls)
        assertEquals(1, playback.disposeCalls)
        assertFalse(playback.isRunning)
    }

    @Test
    fun unsupportedHostIgnoresChunksAndToggle() {
        val playback = FakeAudioPlayback()
        val controller = SessionAudioController(playback)
        controller.onConnected(supportsAudio = false)

        assertFalse(controller.state.value.isSupported)
        controller.toggleMute()
        assertFalse(controller.state.value.isMuted)
        controller.onAudio(chunk(0x55))

        assertEquals(0, playback.startCalls)
        assertEquals(0, playback.addCalls)
        assertFalse(playback.isRunning)
    }

    @Test
    fun invalidChunksAreIgnored() {
        val playback = FakeAudioPlayback()
        val controller = SessionAudioController(playback)
        controller.onConnected(supportsAudio = true)

        controller.onAudio(ByteArray(0))
        controller.onAudio(ByteArray(3))
        controller.onAudio(ByteArray(6))
        controller.onAudio(ByteArray(AudioRules.MAX_CHUNK_BYTES + AudioRules.FRAME_BYTES))
        assertEquals(0, playback.startCalls)
        assertEquals(0, playback.addCalls)

        controller.onAudio(chunk(0x44, AudioRules.FRAME_BYTES))
        assertEquals(1, playback.startCalls)
        assertEquals(1, playback.addCalls)
        assertEquals(0x44.toByte(), playback.chunks.single()[0])
    }

    @Test
    fun playbackUnavailableShowsNoticeOnce(): Unit = runTest {
        val playback = FakeAudioPlayback().apply { startSucceeds = false }
        val controller = SessionAudioController(playback)
        val notices = mutableListOf<String>()
        backgroundScope.launch { controller.messages.collect { notices += it } }
        runCurrent()
        controller.onConnected(supportsAudio = true)

        controller.onAudio(chunk(0x55))
        runCurrent()
        assertEquals(listOf(SessionAudioController.UNAVAILABLE_MESSAGE), notices)
        assertEquals(1, playback.startCalls)
        assertFalse(playback.isRunning)

        controller.onAudio(chunk(0x66))
        runCurrent()
        assertEquals(1, playback.startCalls)
        assertEquals(0, playback.addCalls)
        assertEquals(1, notices.size)
    }

    @Test
    fun muteBeforeFirstChunkSkipsPlaybackUntilUnmuted() {
        val playback = FakeAudioPlayback()
        val controller = SessionAudioController(playback)
        controller.onConnected(supportsAudio = true)

        controller.toggleMute()
        assertEquals(AudioRules.MIN_VOLUME, playback.volume)
        controller.onAudio(chunk(0x77))
        assertEquals(0, playback.startCalls)
        assertEquals(0, playback.addCalls)

        controller.toggleMute()
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
        controller.onAudio(chunk(0x88))
        assertEquals(1, playback.startCalls)
        assertEquals(1, playback.addCalls)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
    }

    @Test
    fun sessionCloseStopsStartedPlaybackOnly() {
        val playback = FakeAudioPlayback()
        val controller = SessionAudioController(playback)
        controller.onConnected(supportsAudio = true)
        controller.onAudio(chunk(0x5A))
        controller.toggleMute()
        controller.toggleMute()
        assertTrue(playback.isRunning)

        controller.onSessionClosed()
        assertEquals(1, playback.stopCalls)
        assertFalse(playback.isRunning)
        assertFalse(controller.state.value.isSupported)
        assertFalse(controller.state.value.isMuted)

        val neverStarted = FakeAudioPlayback()
        val idleController = SessionAudioController(neverStarted)
        idleController.onConnected(supportsAudio = true)
        idleController.onSessionClosed()
        assertEquals(0, neverStarted.stopCalls)

        controller.onConnected(supportsAudio = true)
        assertTrue(controller.state.value.isSupported)
        assertFalse(controller.state.value.isMuted)
        controller.onAudio(chunk(0x6B))
        assertTrue(playback.isRunning)
        assertEquals(2, playback.startCalls)
    }

    @Test
    fun requestsFocusBeforePlaybackAndHandlesTransientLossDuckAndGain() {
        val playback = FakeAudioPlayback()
        val focus = FakeAudioFocusManager()
        val controller = SessionAudioController(playback, focus)
        controller.onConnected(supportsAudio = true)

        controller.onAudio(chunk(0x11))
        assertEquals(1, focus.requestCalls)
        assertTrue(playback.isRunning)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)

        focus.emit(AudioFocusChange.LossTransientCanDuck)
        assertEquals(SessionAudioController.DUCK_VOLUME, playback.volume)
        assertTrue(playback.isRunning)
        focus.emit(AudioFocusChange.Gain)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)

        focus.emit(AudioFocusChange.LossTransient)
        assertFalse(playback.isRunning)
        assertEquals(AudioRules.MIN_VOLUME, playback.volume)
        assertEquals(1, playback.stopCalls)
        val addsBeforePause = playback.addCalls
        controller.onAudio(chunk(0x22))
        assertEquals(addsBeforePause, playback.addCalls)
        assertEquals(1, playback.startCalls)

        focus.emit(AudioFocusChange.Gain)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
        controller.onAudio(chunk(0x33))
        assertEquals(2, playback.startCalls)
        assertEquals(addsBeforePause + 1, playback.addCalls)

        controller.dispose()
        assertTrue(focus.abandonCalls >= 1)
        assertFalse(playback.isRunning)
    }

    @Test
    fun muteAbandonsFocusAndUnmuteRequestsItAgain() {
        val playback = FakeAudioPlayback()
        val focus = FakeAudioFocusManager()
        val controller = SessionAudioController(playback, focus)
        controller.onConnected(supportsAudio = true)

        controller.onAudio(chunk(0x11))
        assertEquals(1, focus.requestCalls)
        val abandonBeforeMute = focus.abandonCalls

        controller.toggleMute()
        assertEquals(1, focus.abandonCalls - abandonBeforeMute)
        assertEquals(AudioRules.MIN_VOLUME, playback.volume)
        controller.onAudio(chunk(0x22))
        assertEquals(1, playback.addCalls)

        controller.toggleMute()
        assertEquals(2, focus.requestCalls)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
        controller.onAudio(chunk(0x33))
        assertEquals(2, playback.addCalls)
        assertEquals(1, playback.startCalls)

        controller.dispose()
    }

    @Test
    fun permanentFocusLossPausesUntilUserUnmutes() {
        val playback = FakeAudioPlayback()
        val focus = FakeAudioFocusManager()
        val controller = SessionAudioController(playback, focus)
        controller.onConnected(supportsAudio = true)
        controller.onAudio(chunk(0x11))
        assertEquals(1, focus.requestCalls)

        focus.emit(AudioFocusChange.Loss)
        assertFalse(playback.isRunning)
        assertEquals(AudioRules.MIN_VOLUME, playback.volume)
        focus.emit(AudioFocusChange.Gain)
        controller.onAudio(chunk(0x22))
        assertEquals(1, playback.addCalls)
        assertEquals(1, playback.startCalls)

        controller.toggleMute()
        assertEquals(AudioRules.MIN_VOLUME, playback.volume)
        controller.toggleMute()
        assertEquals(2, focus.requestCalls)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
        controller.onAudio(chunk(0x33))
        assertEquals(2, playback.startCalls)
        assertEquals(2, playback.addCalls)

        controller.dispose()
    }

    @Test
    fun deniedFocusDropsChunksWithoutHammeringAndRetriesAfterUserUnmute() {
        val playback = FakeAudioPlayback()
        val focus = FakeAudioFocusManager().apply { grantFocus = false }
        val controller = SessionAudioController(playback, focus)
        controller.onConnected(supportsAudio = true)

        controller.onAudio(chunk(0x11))
        controller.onAudio(chunk(0x22))
        assertEquals(1, focus.requestCalls)
        assertEquals(0, playback.startCalls)
        assertEquals(0, playback.addCalls)

        focus.grantFocus = true
        controller.toggleMute()
        controller.toggleMute()
        assertEquals(2, focus.requestCalls)
        assertEquals(AudioRules.DEFAULT_VOLUME, playback.volume)
        controller.onAudio(chunk(0x33))
        assertEquals(1, playback.startCalls)
        assertEquals(1, playback.addCalls)

        controller.dispose()
    }

    @Test
    fun disposeStopsPlaybackOnceAndIgnoresLaterInput() {
        val playback = FakeAudioPlayback()
        val controller = SessionAudioController(playback)
        controller.onConnected(supportsAudio = true)
        controller.onAudio(chunk(0x99))

        controller.dispose()
        controller.dispose()
        controller.onAudio(chunk(0xAA))
        controller.toggleMute()

        assertEquals(1, playback.stopCalls)
        assertEquals(1, playback.disposeCalls)
        assertEquals(1, playback.addCalls)
        assertFalse(playback.isRunning)
        assertFalse(controller.state.value.isSupported)
        assertFalse(controller.state.value.isMuted)
    }
}
