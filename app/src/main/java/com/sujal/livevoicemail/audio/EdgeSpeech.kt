package com.sujal.livevoicemail.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import okhttp3.*
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.ZonedDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

internal object EdgeSpeech {
    private val client = OkHttpClient()
    private const val URL = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    private val timestamp = DateTimeFormatter.ofPattern(
        "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
    private fun id() = UUID.randomUUID().toString().replace("-", "")

    suspend fun synthesize(text: String, settings: VoiceSettings): ByteArray {
        require(settings.studio)
        val now = ZonedDateTime.now(ZoneOffset.UTC)
        val request = Request.Builder()
            .url("$URL?TrustedClientToken=${EdgeToken.CLIENT}&ConnectionId=${id()}" +
                "&Sec-MS-GEC=${EdgeToken.generate(now.toEpochSecond())}&Sec-MS-GEC-Version=2-143.0.3650.75")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
            .header("Cookie", "muid=${id().uppercase()};")
            .build()
        val result = CompletableDeferred<ByteArray>()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            private val audio = ByteArrayOutputStream()

            override fun onOpen(webSocket: WebSocket, response: Response) {
                val date = timestamp.format(now)
                webSocket.send("X-Timestamp:$date\r\nContent-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" +
                    """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"true","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}""" + "\r\n")
                webSocket.send("X-RequestId:${id()}\r\nContent-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:${date}Z\r\nPath:ssml\r\n\r\n" + ssml(text, settings))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size < 2) return
                val start = 2 + (bytes[0].toInt() and 255) * 256 + (bytes[1].toInt() and 255)
                if (start >= bytes.size || !bytes.substring(2, start).utf8().contains("Path:audio")) return
                if (audio.size() + bytes.size - start > 300_000) {
                    result.completeExceptionally(IOException("Speech too long"))
                } else audio.write(bytes.substring(start).toByteArray())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.lineSequence().any { it == "Path:turn.end" }) {
                    if (audio.size() > 0) result.complete(audio.toByteArray())
                    else result.completeExceptionally(IOException("No speech received"))
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                result.completeExceptionally(t)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                result.completeExceptionally(IOException("Incomplete speech"))
            }
        })
        try {
            return withTimeout(25_000) { result.await() }
        } finally {
            socket.cancel()
        }
    }

    internal fun ssml(text: String, settings: VoiceSettings): String {
        val voice = settings.voiceName
        val name = "Microsoft Server Speech Text to Speech Voice (${voice.take(5)}, ${voice.drop(6)})"
        val escaped = text.filter { it >= ' ' || it == '\n' }.replace("&", "&amp;")
            .replace("<", "&lt;").replace(">", "&gt;")
        fun delta(value: Float) = "%+d".format(Locale.US, ((value - 1) * 100).roundToInt())
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$name'><prosody pitch='${delta(settings.pitch)}Hz' rate='${delta(settings.speed)}%' " +
            "volume='+0%'>$escaped</prosody></voice></speak>"
    }
}
