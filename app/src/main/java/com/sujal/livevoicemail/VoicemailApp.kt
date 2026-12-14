package com.sujal.livevoicemail

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.sujal.livevoicemail.audio.GreetingGenerator
import com.sujal.livevoicemail.audio.OfflineModel
import io.github.libxposed.service.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class VoicemailApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val greeting by lazy { GreetingGenerator(this, scope) }
    val model by lazy { OfflineModel(this, scope) }
    val repository by lazy { VoicemailRepository(this) }
    val settings by lazy { VectorSettings(this) }

    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(settings)
        model
        scope.launch { repository.refresh() }
        scope.launch { greeting.initialize() }
    }
}

class VectorSettings(private val app: VoicemailApp) : XposedServiceHelper.OnServiceListener {
    private val cache = app.getSharedPreferences(REMOTE_PREFS, Context.MODE_PRIVATE)
    val options = MutableStateFlow(cache.readOptions())
    val status = MutableStateFlow("Waiting for Vector service")
    private val writes = Mutex()
    @Volatile private var service: XposedService? = null

    override fun onServiceBind(service: XposedService) {
        this.service = service
        refresh()
    }

    override fun onServiceDied(service: XposedService) {
        if (this.service === service) {
            this.service = null
            status.value = "Disconnected • changes saved locally"
        }
    }

    @Synchronized fun change(value: Options) {
        options.value = value
        save(value, true)
        refresh()
    }

    private fun save(value: Options, pending: Boolean) {
        cache.edit {
            putBoolean(ENABLED, value.enabled)
            putLong(TIMEOUT, value.timeout)
            putBoolean("pending", pending)
        }
    }

    fun refresh() {
        app.scope.launch { writes.withLock { synchronize() } }
    }

    private fun synchronize() {
        val bound = service ?: return
        try {
            // Never hold the UI lock across Binder calls. Edits during a sync
            // remain pending and are sent by the next serialized refresh.
            val (before, pending) = synchronized(this) {
                options.value to cache.getBoolean("pending", false)
            }
            val remote = bound.getRemotePreferences(REMOTE_PREFS)
            val result = if (pending) {
                // KTX edit discards the commit result. Keep failed writes pending.
                @android.annotation.SuppressLint("UseKtx")
                val editor = remote.edit()
                editor.putBoolean(ENABLED, before.enabled).putLong(TIMEOUT, before.timeout)
                check(editor.commit())
                before
            } else {
                remote.readOptions()
            }
            synchronized(this) {
                if (service !== bound || options.value != before || pending != cache.getBoolean("pending", false)) return
                options.value = result
                save(result, false)
            }
            // Vector may retain the boot snapshot in system_server after a successful commit.
            val update = telecomIntent(ACTION_SETTINGS)
                .putExtra(ENABLED, result.enabled).putExtra(TIMEOUT, result.timeout)
            app.sendBroadcast(update, null, controlOptions())
            val target = runCatching {
                if (bound.apiVersion >= 102) {
                    bound.runningTargets.firstOrNull {
                        it.uid == 1000 && it.processName in listOf("system", "system_server", "android")
                    }?.state?.name?.lowercase()?.replace('_', ' ') ?: "system inactive"
                } else "activity unknown"
            }.getOrDefault("activity unknown")
            if (service === bound) status.value = "${bound.frameworkName} • bound • $target"
        } catch (error: Exception) {
            Log.e("Vector", "Preference sync failed", error)
            if (service === bound) status.value = "Bound • preference sync failed"
        }
    }
}
