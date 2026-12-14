package com.sujal.livevoicemail.xposed

import com.sujal.livevoicemail.APP_ID
import java.util.concurrent.atomic.AtomicReference

/** Permission checks may run under AudioService, AMS or package manager locks. */
internal class AudioPermissionPolicy {
    private val granted = setOf(
        "android.permission.CAPTURE_AUDIO_OUTPUT",
        "android.permission.MODIFY_AUDIO_ROUTING",
        "android.permission.CALL_AUDIO_INTERCEPTION",
        "android.permission.MODIFY_PHONE_STATE",
        "android.permission.MODIFY_AUDIO_SETTINGS_PRIVILEGED",
        "android.permission.BYPASS_CONCURRENT_RECORD_AUDIO_RESTRICTION",
        "android.permission.RECORD_AUDIO"
    )

    // Equivalent to UserHandle.getAppId (hidden in SDK 35). Never match a sentinel,
    // a system service, an SDK sandbox or an isolated process.
    private fun appId(uid: Int): Int = uid % 100_000
    private fun applicationId(uid: Int): Int? = appId(uid).takeIf { it in 10_000..19_999 }

    private class Identity(val id: Int?)
    private val identity = AtomicReference<Identity?>()
    private val resolving = ThreadLocal<Boolean>()

    // Seed before audioserver's first permission snapshot, even if Telecom starts later.
    // The Android 17 provider receives Map<appId, Map<packageName, PackageState>>.
    fun seedFromPackages(packages: Map<*, *>) {
        for ((id, names) in packages) {
            if (id is Int && id in 10_000..19_999 && names is Map<*, *> && APP_ID in names) {
                identity.compareAndSet(null, Identity(id))
                return
            }
        }
    }

    fun invalidate() {
        identity.set(Identity(null))
    }

    // Called only from a background task with a live system context. A removal or
    // newer refresh invalidates in-flight results, even across an uninstall/reinstall.
    fun refresh(lookup: () -> Int?) {
        if (resolving.get() == true) return
        resolving.set(true)
        try {
            val previous = identity.get()
            val updated = Identity(lookup()?.let(::applicationId))
            identity.compareAndSet(previous, updated)
        } finally {
            resolving.remove()
        }
    }

    // No lookups, logging, locks, or IPC on any of the permission paths.
    fun isTargetUid(uid: Int): Boolean {
        val cached = identity.get()?.id ?: return false
        return appId(uid) == cached && resolving.get() != true
    }

    fun grantsUid(uid: Int, permission: String?): Boolean =
        permission in granted && isTargetUid(uid)

    fun grantsPackage(name: String?, permission: String?): Boolean =
        name == APP_ID && permission in granted && resolving.get() != true

    fun grantsAudio(uid: Int, index: Byte, monitored: Array<*>): Boolean =
        isTargetUid(uid) && (monitored.getOrNull(index.toInt()) as? String) in granted
}
