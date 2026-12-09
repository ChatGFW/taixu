package top.wkbin.taixu.harness.audio

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.runtime.audio.PcmWavEncoder

class OpenAiAudioTranscriptionClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `transcribe uploads multipart wav and parses text`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"text":"你好太墟"}"""),
        )
        server.start()
        try {
            val client = OpenAiAudioTranscriptionClient(OkHttpClient(), json)
            val wav = PcmWavEncoder.encodeMono16Bit(ShortArray(4_000) { 100 }, 16_000)
            val cfg = SttEndpointConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "FunAudioLLM/SenseVoiceSmall",
                apiKey = "sk-voice",
            )
            val outcome = client.transcribe(wav, cfg)
            assertTrue(outcome is TranscriptionOutcome.Success)
            assertEquals("你好太墟", (outcome as TranscriptionOutcome.Success).text)

            val recorded = server.takeRequest()
            assertEquals("Bearer sk-voice", recorded.getHeader("Authorization"))
            assertTrue(recorded.path!!.endsWith("/v1/audio/transcriptions"))
            val multipartText = recorded.body.readUtf8()
            assertTrue(multipartText.contains("FunAudioLLM/SenseVoiceSmall"))
            assertTrue(multipartText.contains("voice.wav"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `transcribe surfaces auth error cleanly`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        server.start()
        try {
            val client = OpenAiAudioTranscriptionClient(OkHttpClient(), json)
            val wav = PcmWavEncoder.encodeMono16Bit(ShortArray(4_000) { 100 }, 16_000)
            val cfg = SttEndpointConfig(
                baseUrl = server.url("/v1").toString().trimEnd('/'),
                model = "whisper-1",
                apiKey = "bad",
            )
            val outcome = client.transcribe(wav, cfg)
            assertTrue(outcome is TranscriptionOutcome.Failure)
            assertTrue((outcome as TranscriptionOutcome.Failure).message.contains("401"))
        } finally {
            server.shutdown()
        }
    }
}
