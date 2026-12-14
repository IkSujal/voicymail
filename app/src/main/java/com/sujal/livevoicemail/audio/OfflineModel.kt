package com.sujal.livevoicemail.audio

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.vosk.Model
import java.io.File

enum class Transcription(val label: String, val asset: String) {
    HINDI("Hindi", "model-hi"),
    ENGLISH("Indian English", "model-en-in"),
    HINGLISH("Hinglish", "model-hi")
}

class OfflineModel(private val context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("transcription", Context.MODE_PRIVATE)
    val choices = Transcription.entries.filter { it != Transcription.HINGLISH || GoogleSpeech.available(context) }
    val language = MutableStateFlow(choices.find { it.name == prefs.getString("language", null) }
        ?: Transcription.HINDI)
    val status = MutableStateFlow("")
    private val models = mutableMapOf<String, Deferred<Model?>>()

    init { select(language.value) }

    fun select(value: Transcription) {
        require(value in choices)
        prefs.edit { putString("language", value.name) }
        language.value = value
        status.value = "Loading ${value.asset}…"
        val model = load(value)
        scope.launch {
            val ready = model.await() != null
            if (language.value == value) {
                status.value = if (ready) "${value.asset} • ready offline" else "Offline model unavailable"
            }
        }
    }

    @Synchronized
    fun load(value: Transcription): Deferred<Model?> = models.getOrPut(value.asset) {
        scope.async(Dispatchers.IO) { unpack(value.asset) }
    }

    private fun unpack(asset: String): Model? {
        val root = File(context.filesDir, "vosk-$asset")
        val marker = File(root, ".ready")
        return try {
            fun copy(path: String, dest: File) {
                val children = checkNotNull(context.assets.list(path))
                if (children.isEmpty()) {
                    context.assets.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
                } else {
                    dest.mkdirs()
                    for (name in children) copy("$path/$name", File(dest, name))
                }
            }
            if (!marker.exists()) {
                copy(asset, root)
                marker.createNewFile()
            }
            Model(root.path)
        } catch (failure: Throwable) {
            marker.delete()
            Log.e("Voicemail", "Could not load $asset", failure)
            null
        }
    }
}
