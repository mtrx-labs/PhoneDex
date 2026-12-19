package com.phonedex.agent.gemini

import com.phonedex.agent.data.GeminiSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class GeminiLiveClientTest {

    private class FakeWebSocket(
        private val request: Request,
        private val listener: WebSocketListener
    ) : WebSocket {
        val sentTexts = mutableListOf<String>()
        val closeCalls = mutableListOf<Pair<Int, String?>>()
        var cancelled = false

        override fun request(): Request = request
        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            sentTexts += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = true

        override fun close(code: Int, reason: String?): Boolean {
            closeCalls += code to reason
            return true
        }

        override fun cancel() {
            cancelled = true
        }

        fun open() {
            listener.onOpen(this, response())
        }

        fun message(text: String) {
            listener.onMessage(this, text)
        }

        fun closing(code: Int = 1000, reason: String = "closing") {
            listener.onClosing(this, code, reason)
        }

        fun closed(code: Int = 1000, reason: String = "closed") {
            listener.onClosed(this, code, reason)
        }

        fun fail(t: Throwable = IOException("socket failure"), response: Response? = null) {
            listener.onFailure(this, t, response)
        }

        private fun response(): Response =
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
    }

    private class FakeSocketFactory : GeminiWebSocketFactory {
        val sockets = mutableListOf<FakeWebSocket>()

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val socket = FakeWebSocket(request, listener)
            sockets += socket
            return socket
        }
    }

    private fun TestScope.createClient(
        factory: FakeSocketFactory,
        events: MutableList<GeminiLiveEvent>
    ): GeminiLiveClient {
        val client = GeminiLiveClient(
            okHttpClient = OkHttpClient(),
            json = Json { ignoreUnknownKeys = true },
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )
        client.webSocketFactory = factory
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            client.events.collect { events += it }
        }
        return client
    }

    private fun connect(client: GeminiLiveClient) {
        client.connect(
            apiKey = "test-key",
            settings = GeminiSettings(),
            toolsDeclarationsJson = "[]"
        )
    }

    @Test
    fun `replaced socket late callbacks cannot alter active socket emit events or reconnect`() = runTest {
        val factory = FakeSocketFactory()
        val events = mutableListOf<GeminiLiveEvent>()
        val client = createClient(factory, events)

        connect(client)
        val socketA = factory.sockets.single()
        socketA.open()
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertEquals(1, socketA.sentTexts.size)

        connect(client)
        val socketB = factory.sockets[1]
        assertEquals(ConnectionState.CONNECTING, client.connectionState.value)
        socketB.open()
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        val setupCountB = socketB.sentTexts.size
        val setupCountA = socketA.sentTexts.size
        runCurrent()
        events.clear()

        // Late callbacks from the replaced socket A must be complete no-ops.
        socketA.closed(1006, "stale closed")
        socketA.fail(IOException("stale failure"))
        socketA.message("""{"serverContent":{"outputTranscription":{"text":"stale late text"}}}""")
        socketA.open()
        runCurrent()
        advanceUntilIdle()
        runCurrent()

        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertEquals(2, factory.sockets.size)
        assertTrue("stale socket callbacks emitted events: $events", events.isEmpty())
        assertEquals(setupCountA, socketA.sentTexts.size)
        assertEquals(setupCountB, socketB.sentTexts.size)

        // Active socket B still sends normally; setup message went only to B.
        client.sendTextInstruction("hello active socket")
        assertTrue(socketB.sentTexts.last().contains("hello active socket"))
        assertEquals(setupCountA, socketA.sentTexts.size)

        // Socket B's own message is delivered.
        socketB.message("""{"serverContent":{"outputTranscription":{"text":"active"}}}""")
        runCurrent()
        assertEquals(
            listOf<GeminiLiveEvent>(GeminiLiveEvent.OutputTranscript("active", false)),
            events
        )
    }

    @Test
    fun `stale socket onOpen cannot mark connection connected or send setup`() = runTest {
        val factory = FakeSocketFactory()
        val events = mutableListOf<GeminiLiveEvent>()
        val client = createClient(factory, events)

        connect(client)
        val socketA = factory.sockets[0]
        connect(client)
        val socketB = factory.sockets[1]
        assertEquals(ConnectionState.CONNECTING, client.connectionState.value)

        socketA.open()
        runCurrent()
        assertEquals(ConnectionState.CONNECTING, client.connectionState.value)
        assertTrue(events.isEmpty())
        assertTrue(socketA.sentTexts.isEmpty())

        socketB.open()
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
        assertEquals(listOf<GeminiLiveEvent>(GeminiLiveEvent.Connected), events)
        assertEquals(1, socketB.sentTexts.size)
        assertTrue(socketA.sentTexts.isEmpty())
    }

    @Test
    fun `manual disconnect stays authoritative against delayed callbacks`() = runTest {
        val factory = FakeSocketFactory()
        val events = mutableListOf<GeminiLiveEvent>()
        val client = createClient(factory, events)

        connect(client)
        val socketA = factory.sockets.single()
        socketA.open()
        runCurrent()
        events.clear()

        client.disconnect()
        runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
        assertEquals(listOf<GeminiLiveEvent>(GeminiLiveEvent.Disconnected), events)
        events.clear()

        socketA.closed(1000, "late closed")
        socketA.fail(IOException("late failure"))
        socketA.message("""{"serverContent":{"outputTranscription":{"text":"late"}}}""")
        socketA.open()
        runCurrent()
        advanceUntilIdle()

        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
        assertEquals(1, factory.sockets.size)
        assertTrue("late callbacks emitted events: $events", events.isEmpty())
    }

    @Test
    fun `manual disconnect cancels scheduled reconnect and ignores stale failure callbacks`() = runTest {
        val factory = FakeSocketFactory()
        val events = mutableListOf<GeminiLiveEvent>()
        val client = createClient(factory, events)

        connect(client)
        val socketA = factory.sockets.single()
        socketA.open()
        runCurrent()
        events.clear()

        socketA.fail(IOException("network dropped"))
        runCurrent()
        assertEquals(ConnectionState.RECONNECTING, client.connectionState.value)
        assertEquals(
            listOf<GeminiLiveEvent>(GeminiLiveEvent.Reconnecting(1, "network dropped")),
            events
        )
        events.clear()

        client.disconnect()
        runCurrent()
        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
        assertEquals(listOf<GeminiLiveEvent>(GeminiLiveEvent.Disconnected), events)
        events.clear()

        socketA.closed(1006, "stale after disconnect")
        advanceUntilIdle()
        runCurrent()

        assertEquals(ConnectionState.DISCONNECTED, client.connectionState.value)
        assertEquals(1, factory.sockets.size)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `duplicate failure and close callbacks schedule only one reconnect`() = runTest {
        val factory = FakeSocketFactory()
        val events = mutableListOf<GeminiLiveEvent>()
        val client = createClient(factory, events)

        connect(client)
        val socketA = factory.sockets.single()
        socketA.open()
        runCurrent()
        events.clear()

        socketA.fail(IOException("network dropped"))
        socketA.fail(IOException("duplicate failure"))
        socketA.closed(1006, "late close")
        runCurrent()

        assertEquals(ConnectionState.RECONNECTING, client.connectionState.value)
        assertEquals(
            listOf<GeminiLiveEvent>(GeminiLiveEvent.Reconnecting(1, "network dropped")),
            events
        )

        advanceTimeBy(999L)
        runCurrent()
        assertEquals(1, factory.sockets.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, factory.sockets.size)
        val socketB = factory.sockets[1]
        assertEquals(ConnectionState.RECONNECTING, client.connectionState.value)
        socketB.open()
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)

        // The retry count resets after a successful reconnect.
        events.clear()
        socketB.fail(IOException("second network drop"))
        runCurrent()
        assertEquals(
            listOf<GeminiLiveEvent>(GeminiLiveEvent.Reconnecting(1, "second network drop")),
            events
        )
    }

    @Test
    fun `new connect invalidates prior reconnect job and socket callbacks`() = runTest {
        val factory = FakeSocketFactory()
        val events = mutableListOf<GeminiLiveEvent>()
        val client = createClient(factory, events)

        connect(client)
        val socketA = factory.sockets.single()
        socketA.open()
        runCurrent()
        socketA.fail(IOException("first failure"))
        runCurrent()
        assertEquals(ConnectionState.RECONNECTING, client.connectionState.value)

        connect(client)
        val socketB = factory.sockets[1]
        runCurrent()
        advanceUntilIdle()
        runCurrent()
        assertEquals("old reconnect job must not create another socket", 2, factory.sockets.size)
        assertEquals(ConnectionState.CONNECTING, client.connectionState.value)

        val sentBeforeStaleCallbacks = socketA.sentTexts.size
        socketA.open()
        socketA.closed(1006, "stale after reconnect")
        runCurrent()
        assertEquals(ConnectionState.CONNECTING, client.connectionState.value)
        assertEquals(sentBeforeStaleCallbacks, socketA.sentTexts.size)

        socketB.open()
        runCurrent()
        assertEquals(ConnectionState.CONNECTED, client.connectionState.value)
    }
}
