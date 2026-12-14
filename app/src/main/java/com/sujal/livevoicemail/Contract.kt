package com.sujal.livevoicemail

import android.app.BroadcastOptions
import android.content.Intent
import android.content.SharedPreferences
import java.time.Duration

const val APP_ID = "com.sujal.livevoicemail"
const val REMOTE_PREFS = "voicemail_prefs"
const val ENABLED = "enabled"
const val TIMEOUT = "timeoutSeconds"
const val ACTION_PICKUP_CALL = "$APP_ID.action.PICKUP_CALL"
const val ACTION_SEND_NOW = "$APP_ID.action.SEND_TO_VOICEMAIL_NOW"
const val ACTION_SETTINGS = "$APP_ID.action.APPLY_SETTINGS"
const val CONTROL_PERMISSION = "$APP_ID.permission.CONTROL_VOICEMAIL"
const val CALL_ID = "telecomId"

fun telecomIntent(action: String) = Intent(action).setPackage("com.android.server.telecom")

fun controlOptions() = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()

data class Options(val enabled: Boolean, val timeout: Long) {
    val duration: Duration? get() = if (enabled) Duration.ofSeconds(timeout) else null
}

fun SharedPreferences.readOptions() = Options(getBoolean(ENABLED, true), getLong(TIMEOUT, 15).coerceIn(5, 30))
