package com.musicparty.audio

import com.google.common.truth.Truth.assertThat
import com.musicparty.transport.AudioChunk
import com.musicparty.transport.AudioFormat
import com.musicparty.transport.ClientId
import com.musicparty.transport.ClientInfo
import com.musicparty.transport.InboundMessage
import com.musicparty.transport.OutboundMessage
import com.musicparty.transport.PlaybackCommand
import com.musicparty.transport.Role
import com.musicparty.transport.Transport
import com.musicparty.transport.TransportControl
import com.musicparty.transport.Welcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClientPlaybackEngineTest {
    @Test
    fun `same-format stream resumes after pause stop and seek`() = runTest {
        val transport = FakeTransport()
        val renderers = mutableListOf<FakeRenderer>()
        val engine = ClientPlaybackEngine(backgroundScope, transport, "test", rendererFactory = { _, _, _, _ ->
            FakeRenderer().also { renderers += it }
        })
        engine.start()
        runCurrent()
        val welcome = Welcome(true, 0, 1L, AudioFormat(), 300_000_000L, ClientId.HOST)
        transport.incoming.emit(InboundMessage(ClientId.HOST, welcome))
        runCurrent()
        for (command in listOf(PlaybackCommand.PAUSE, PlaybackCommand.STOP, PlaybackCommand.SEEK)) {
            val old = renderers.last()
            transport.incoming.emit(InboundMessage(ClientId.HOST, TransportControl(command, 0L, 0L)))
            runCurrent()
            assertThat(old.stopped).isTrue()
            transport.incoming.emit(InboundMessage(ClientId.HOST, welcome))
            runCurrent()
            assertThat(renderers.last()).isNotSameInstanceAs(old)
            assertThat(renderers.last().started).isTrue()
        }
        assertThat(renderers).hasSize(4)
        engine.shutdown()
    }

    @Test
    fun `same-format next track resets sequence and clears old chunks`() = runTest {
        val transport = FakeTransport()
        var buffer: JitterBuffer? = null
        val engine = ClientPlaybackEngine(backgroundScope, transport, "test", rendererFactory = { _, _, jitter, _ ->
            buffer = jitter
            FakeRenderer()
        })
        engine.start()
        runCurrent()
        val welcome = Welcome(true, 0, 1L, AudioFormat(), 300_000_000L, ClientId.HOST)
        transport.incoming.emit(InboundMessage(ClientId.HOST, welcome))
        runCurrent()
        transport.incoming.emit(InboundMessage(ClientId.HOST, AudioChunk(10L, 100L, 0, byteArrayOf(1))))
        runCurrent()
        assertThat(buffer!!.removeFirst()!!.seq).isEqualTo(10L)
        transport.incoming.emit(InboundMessage(ClientId.HOST, AudioChunk(11L, 200L, 0, byteArrayOf(2))))
        transport.incoming.emit(InboundMessage(ClientId.HOST, welcome))
        runCurrent()
        assertThat(buffer!!.size()).isEqualTo(0)
        transport.incoming.emit(InboundMessage(ClientId.HOST, AudioChunk(0L, 300L, 0, byteArrayOf(3))))
        runCurrent()
        assertThat(buffer!!.removeFirst()!!.seq).isEqualTo(0L)
        engine.shutdown()
    }

    private class FakeRenderer : PlaybackRenderer {
        var started = false
        var stopped = false
        override fun start() { started = true }
        override fun stop() { stopped = true }
    }

    private class FakeTransport : Transport {
        override val incoming = MutableSharedFlow<InboundMessage>()
        private val clients = MutableStateFlow<List<ClientInfo>>(emptyList())
        override suspend fun start(role: Role) = Unit
        override suspend fun send(to: ClientId, msg: OutboundMessage) = Unit
        override suspend fun broadcastUnicast(msg: OutboundMessage) = Unit
        override fun connectedClients() = clients
        override suspend fun stop() = Unit
    }
}
