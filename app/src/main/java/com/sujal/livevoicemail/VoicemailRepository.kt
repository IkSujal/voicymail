package com.sujal.livevoicemail

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow

data class Voicemail(
    val id: String,
    val name: String,
    val number: String,
    val created: Long,
    val transcript: String,
    val audio: File
)

class VoicemailRepository(private val context: Context) {
    private val dir = File(context.filesDir, "voicemails").apply { mkdirs() }
    val messages = MutableStateFlow<List<Voicemail>>(emptyList())
    fun audio(id: String) = File(dir, "$id.wav")

    @Synchronized fun refresh() {
        val names = mutableMapOf<String, String?>()
        messages.value = dir.listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { file ->
            runCatching {
                val id = file.nameWithoutExtension
                val json = JSONObject(file.readText())
                val number = json.getString("number")
                if (number !in names) names[number] = context.contactName(number)
                Voicemail(id, callerName(names[number], json.getString("name"), number), number, json.getLong("created"),
                    json.getString("transcript"), audio(id)).takeIf { it.audio.length() > 44 }
            }.onFailure { Log.w("Voicemail", "Unreadable metadata", it) }.getOrNull()
        }.sortedByDescending { it.created }
    }

    @Synchronized fun save(message: Voicemail) {
        val temp = File(dir, "${message.id}.tmp")
        temp.writeText(JSONObject().put("name", message.name).put("number", message.number)
            .put("created", message.created).put("transcript", message.transcript).toString())
        check(temp.renameTo(File(dir, "${message.id}.json")))
        refresh()
    }

    @Synchronized fun delete(message: Voicemail) {
        val metadata = File(dir, "${message.id}.json")
        check(!message.audio.exists() || message.audio.delete())
        check(!metadata.exists() || metadata.delete())
        refresh()
    }
}
