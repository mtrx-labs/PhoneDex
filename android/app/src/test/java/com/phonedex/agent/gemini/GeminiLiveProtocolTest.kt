package com.phonedex.agent.gemini

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GeminiLiveProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `setup message builds live v1beta configuration`() {
        val tools = """[{"name":"screen.observe","description":"Observe","parameters":{"type":"OBJECT"}}]"""
        val raw = GeminiLiveProtocol.buildSetupMessage(
            model = "gemini-live-1",
            voiceName = "Fola",
            thinkingLevel = "low",
            customSystemPrompt = "  Keep answers short.  ",
            toolsDeclarationsJson = tools,
            resumptionHandle = "resume-123",
            json = json
        )
        val setup = json.parseToJsonElement(raw).jsonObject["setup"]!!.jsonObject

        assertEquals("models/gemini-live-1", setup["model"]!!.jsonPrimitive.content)

        val gen = setup["generationConfig"]!!.jsonObject
        assertEquals(
            "AUDIO",
            gen["responseModalities"]!!.jsonArray.single().jsonPrimitive.content
        )
        assertEquals(
            "LOW",
            gen["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content
        )
        assertEquals(
            "Fola",
            gen["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!
                .jsonObject["voiceName"]!!.jsonPrimitive.content
        )

        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertEquals(
            "resume-123",
            setup["sessionResumption"]!!.jsonObject["handle"]!!.jsonPrimitive.content
        )

        val systemText = setup["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray.single()
            .jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(systemText.startsWith(GeminiLiveProtocol.DEFAULT_SYSTEM_PROMPT))
        assertTrue(systemText.endsWith("Additional user preferences:\nKeep answers short."))

        val decl = setup["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals("screen.observe", decl.single().jsonObject["name"]!!.jsonPrimitive.content)
    }

    @Test
    fun `setup message handles model prefix thinking omission and invalid tools`() {
        val raw = GeminiLiveProtocol.buildSetupMessage(
            model = "models/gemini-2.0-flash-exp",
            voiceName = " ",
            thinkingLevel = "HIGH",
            customSystemPrompt = "   ",
            toolsDeclarationsJson = "not-json",
            resumptionHandle = null,
            json = json
        )
        val setup = json.parseToJsonElement(raw).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-2.0-flash-exp", setup["model"]!!.jsonPrimitive.content)

        val gen = setup["generationConfig"]!!.jsonObject
        assertFalse(gen.containsKey("thinkingConfig"))
        assertEquals(
            "Fola",
            gen["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!
                .jsonObject["voiceName"]!!.jsonPrimitive.content
        )
        assertFalse(setup.containsKey("sessionResumption"))
        assertEquals(JsonArray(emptyList()), setup["tools"]!!.jsonArray.single().jsonObject["functionDeclarations"])
        assertFalse(
            setup["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray.single()
                .jsonObject["text"]!!.jsonPrimitive.content.contains("Additional user preferences")
        )
    }

    @Test
    fun `audio and video messages encode base64 realtime input`() {
        val pcm = byteArrayOf(1, 2, 3, 4, -128, 127)
        val audio = json.parseToJsonElement(GeminiLiveProtocol.buildAudioMessage(pcm)).jsonObject
        val audioInput = audio["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audioInput["mimeType"]!!.jsonPrimitive.content)
        assertArrayEquals(
            pcm,
            Base64.getDecoder().decode(audioInput["data"]!!.jsonPrimitive.content)
        )

        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02)
        val video = json.parseToJsonElement(GeminiLiveProtocol.buildVideoFrameMessage(jpeg)).jsonObject
        val videoInput = video["realtimeInput"]!!.jsonObject["video"]!!.jsonObject
        assertEquals("image/jpeg", videoInput["mimeType"]!!.jsonPrimitive.content)
        assertArrayEquals(
            jpeg,
            Base64.getDecoder().decode(videoInput["data"]!!.jsonPrimitive.content)
        )
    }

    @Test
    fun `text and screen context messages match live API schema`() {
        val text = json.parseToJsonElement(GeminiLiveProtocol.buildTextMessage("Open WhatsApp"))
            .jsonObject["clientContent"]!!.jsonObject
        assertEquals("true", text["turnComplete"]!!.jsonPrimitive.content)
        val turn = text["turns"]!!.jsonArray.single().jsonObject
        assertEquals("user", turn["role"]!!.jsonPrimitive.content)
        assertEquals(
            "Open WhatsApp",
            turn["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        )

        val contextMsg = json.parseToJsonElement(
            GeminiLiveProtocol.buildScreenContextMessage("""{"screen_version":2}""")
        ).jsonObject["realtimeInput"]!!.jsonObject
        assertEquals(
            "[SCREEN_STATE_UPDATE]\n{\"screen_version\":2}",
            contextMsg["text"]!!.jsonPrimitive.content
        )
    }

    @Test
    fun `tool response wraps objects directly and non-objects under result`() {
        val objectResponse = json.parseToJsonElement(
            GeminiLiveProtocol.buildToolResponseMessage(
                callId = "call-1",
                toolName = "screen.observe",
                responseElement = buildJsonObject { put("status", "ok") }
            )
        ).jsonObject["toolResponse"]!!.jsonObject
        val first = objectResponse["functionResponses"]!!.jsonArray.single().jsonObject
        assertEquals("call-1", first["id"]!!.jsonPrimitive.content)
        assertEquals("screen.observe", first["name"]!!.jsonPrimitive.content)
        assertEquals("ok", first["response"]!!.jsonObject["status"]!!.jsonPrimitive.content)

        val primitiveResponse = json.parseToJsonElement(
            GeminiLiveProtocol.buildToolResponseMessage(
                callId = "call-2",
                toolName = "device.get_info",
                responseElement = JsonPrimitive("denied")
            )
        ).jsonObject["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray.single()
            .jsonObject["response"]!!.jsonObject
        assertEquals("denied", primitiveResponse["result"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parses setup complete and session resumption handle`() {
        val frame = GeminiLiveProtocol.parseServerFrame(
            """{"setupComplete":{},"sessionResumptionUpdate":{"newHandle":"handle-xyz"}}""",
            json
        )
        assertEquals(listOf(GeminiLiveEvent.SetupComplete), frame.events)
        assertEquals("handle-xyz", frame.resumptionHandle)
    }

    @Test
    fun `parses audio chunks incremental transcripts interrupted and turn complete in server content`() {
        val pcm = byteArrayOf(9, 8, 7, 6)
        val b64 = Base64.getEncoder().encodeToString(pcm)
        val raw = """
            {
              "serverContent": {
                "interrupted": true,
                "inputTranscription": {"text": "send it"},
                "outputTranscription": {"text": "Sending"},
                "modelTurn": {
                  "parts": [
                    {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$b64"}},
                    {"inlineData": {"mimeType": "image/jpeg", "data": "$b64"}},
                    {"text": "ignored text part"}
                  ]
                },
                "generationComplete": true,
                "turnComplete": true
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.parseServerFrame(raw, json).events
        assertEquals(6, events.size)
        assertEquals(GeminiLiveEvent.Interrupted, events[0])
        assertEquals(GeminiLiveEvent.InputTranscript("send it", false), events[1])
        assertEquals(GeminiLiveEvent.OutputTranscript("Sending", false), events[2])
        val audio = events[3] as GeminiLiveEvent.AudioChunk24k
        assertArrayEquals(pcm, audio.pcmBytes)
        assertEquals(GeminiLiveEvent.GenerationComplete, events[4])
        assertEquals(GeminiLiveEvent.TurnComplete, events[5])
    }

    @Test
    fun `v1beta transcription frames remain incremental deltas and ignore nonexistent finished field`() {
        val first = GeminiLiveProtocol.parseServerFrame(
            """{"serverContent":{"outputTranscription":{"text":"Hello"}}}""",
            json
        ).events.single() as GeminiLiveEvent.OutputTranscript
        assertEquals("Hello", first.text)
        assertFalse(first.isFinal)

        // `finished` is not part of BidiGenerateContentTranscription in v1beta;
        // a stray field must not turn a delta fragment into a final snapshot.
        val second = GeminiLiveProtocol.parseServerFrame(
            """{"serverContent":{"inputTranscription":{"text":" world","finished":true},"outputTranscription":{"text":" there","finished":true}}}""",
            json
        ).events
        assertEquals(
            listOf(
                GeminiLiveEvent.InputTranscript(" world", false),
                GeminiLiveEvent.OutputTranscript(" there", false)
            ),
            second
        )
        val boundary = GeminiLiveProtocol.parseServerFrame(
            """{"serverContent":{"generationComplete":true}}""",
            json
        ).events
        assertEquals(listOf(GeminiLiveEvent.GenerationComplete), boundary)
    }

    @Test
    fun `parses tool calls cancellations and errors`() {
        val raw = """
            {
              "toolCall": {
                "functionCalls": [
                  {"id": "c1", "name": "ui.tap", "args": {"element_id": "el-1"}},
                  {"id": "c2", "name": "", "args": {}},
                  {"id": "c3", "name": "screen.observe"}
                ]
              },
              "toolCallCancellation": {"ids": ["c1", "c2"]},
              "error": {"code": 429, "message": "Resource exhausted"}
            }
        """.trimIndent()

        val events = GeminiLiveProtocol.parseServerFrame(raw, json).events
        assertEquals(4, events.size)
        val first = events[0] as GeminiLiveEvent.ToolCallRequested
        assertEquals("c1", first.callId)
        assertEquals("ui.tap", first.name)
        assertEquals("el-1", json.parseToJsonElement(first.argsJson).jsonObject["element_id"]!!.jsonPrimitive.content)
        val second = events[1] as GeminiLiveEvent.ToolCallRequested
        assertEquals("c3", second.callId)
        assertEquals("{}", second.argsJson)
        assertEquals(GeminiLiveEvent.ToolCallsCancelled(listOf("c1", "c2")), events[2])
        assertEquals(GeminiLiveEvent.Error("Resource exhausted", fatal = false), events[3])
    }

    @Test
    fun `text-only setup disables audio input transcription and speech output`() {
        val raw = GeminiLiveProtocol.buildSetupMessage(
            model = "gemini-live-1",
            voiceName = "Fola",
            thinkingLevel = "LOW",
            customSystemPrompt = "",
            toolsDeclarationsJson = "[]",
            inputVoiceEnabled = false,
            outputVoiceEnabled = false,
            json = json
        )
        val setup = json.parseToJsonElement(raw).jsonObject["setup"]!!.jsonObject
        val gen = setup["generationConfig"]!!.jsonObject
        assertEquals(
            "TEXT",
            gen["responseModalities"]!!.jsonArray.single().jsonPrimitive.content
        )
        assertFalse(gen.containsKey("speechConfig"))
        assertFalse(setup.containsKey("inputAudioTranscription"))
        assertFalse(setup.containsKey("outputAudioTranscription"))
    }

    @Test
    fun `websocket authentication uses header and never puts the key in the url`() {
        val request = GeminiLiveClient.buildWebSocketRequest("test-secret-key")
        assertEquals("test-secret-key", request.header(GeminiLiveProtocol.API_KEY_HEADER))
        assertFalse(request.url.toString().contains("test-secret-key"))
        assertFalse(request.url.toString().contains("key="))
    }

    @Test
    fun `malformed members are tolerated and invalid json fails cleanly`() {
        val tolerant = """
            {
              "serverContent": {
                "interrupted": "not-a-bool",
                "inputTranscription": {"finished": true},
                "modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm", "data": "!!!"}}]},
                "turnComplete": false
              }
            }
        """.trimIndent()
        assertTrue(GeminiLiveProtocol.parseServerFrame(tolerant, json).events.isEmpty())

        assertThrows(Exception::class.java) {
            GeminiLiveProtocol.parseServerFrame("not json", json)
        }
        assertNull(GeminiLiveProtocol.parseServerFrame("{}", json).resumptionHandle)
        assertNotNull(GeminiLiveProtocol.parseServerFrame("{}", json).events)
    }

    @Test
    fun `quota and billing disconnects are treated as non-retryable`() {
        assertTrue(
            GeminiLiveClient.isNonRetryableDisconnect(
                "Socket closed (1011): You exceeded your current quota, please check your plan and billing details."
            )
        )
        assertTrue(GeminiLiveClient.isNonRetryableDisconnect("RESOURCE_EXHAUSTED"))
        assertTrue(GeminiLiveClient.isNonRetryableDisconnect("API key not valid"))
        assertFalse(GeminiLiveClient.isNonRetryableDisconnect("Socket closed (1006): Connection reset"))
    }
}
