package com.sujal.livevoicemail.audio

// Keep complete alternatives, so switching engines never duplicates a phrase.
internal class Transcript(private val update: (List<String>, String) -> Unit) {
    private var offline = emptyList<String>()
    private var partial = ""
    private var online = emptyList<String>()
    private var usingGoogle = false
    private var failed = false

    @Synchronized fun vosk(words: String, final: Boolean) {
        if (final && words.isNotBlank()) offline = offline + words
        partial = if (final) "" else words
        if (!usingGoogle) update(offline, partial)
    }

    @Synchronized fun google(words: String, final: Boolean) {
        if (failed) return
        usingGoogle = true
        if (final) online = online + words
        update(online, if (final) "" else words)
    }

    @Synchronized fun fallback() {
        failed = true
        usingGoogle = false
        update(offline, partial)
    }

    @Synchronized fun finish() {
        if (online.isEmpty()) fallback()
    }
}
