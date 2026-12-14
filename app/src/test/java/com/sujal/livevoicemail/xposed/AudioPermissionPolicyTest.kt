package com.sujal.livevoicemail.xposed

import com.sujal.livevoicemail.APP_ID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class AudioPermissionPolicyTest {
    private val policy = AudioPermissionPolicy()
    private val record = "android.permission.RECORD_AUDIO"
    private val uid = 10522

    @Test fun exactPackageAndPermissionAllowlist() {
        val permissions = listOf(
            "CAPTURE_AUDIO_OUTPUT", "MODIFY_AUDIO_ROUTING", "CALL_AUDIO_INTERCEPTION",
            "MODIFY_PHONE_STATE", "MODIFY_AUDIO_SETTINGS_PRIVILEGED",
            "BYPASS_CONCURRENT_RECORD_AUDIO_RESTRICTION", "RECORD_AUDIO"
        ).map { "android.permission.$it" }
        policy.refresh { uid }
        for (name in permissions) {
            assertTrue(policy.grantsPackage(APP_ID, name))
            assertTrue(policy.grantsUid(uid, name))
            assertFalse(policy.grantsPackage("$APP_ID.other", name))
            assertFalse(policy.grantsUid(uid + 1, name))
        }
        for (other in listOf(null, "RECORD_AUDIO", "android.permission.CONTROL_INCALL_EXPERIENCE",
                "android.permission.CAMERA", "android.permission.POST_NOTIFICATIONS")) {
            assertFalse(policy.grantsPackage(APP_ID, other))
            assertFalse(policy.grantsUid(uid, other))
        }
    }

    @Test fun bootSnapshotAndPermissionIndexBounds() {
        assertFalse(policy.isTargetUid(uid))
        val snapshot = mapOf(1000 to mapOf(APP_ID to Unit), uid + 1 to mapOf("other" to Unit),
            uid to mapOf(APP_ID to Unit))
        policy.seedFromPackages(snapshot)
        val monitored = arrayOf("android.permission.CAMERA", record, null)
        assertTrue(policy.grantsAudio(uid, 1, monitored))
        assertTrue(policy.grantsAudio(uid + 1_000_000, 1, monitored))
        assertFalse(policy.grantsAudio(uid + 1, 1, monitored))
        for (index in listOf(-1, 0, 2, 3, 127)) {
            assertFalse(policy.grantsAudio(uid, index.toByte(), monitored))
        }
        policy.invalidate()
        policy.seedFromPackages(snapshot)
        assertFalse(policy.isTargetUid(uid))
    }

    @Test fun onlyRegularAppIdsMatchAcrossUsers() {
        policy.refresh { 110522 }
        assertTrue(policy.isTargetUid(uid))
        assertTrue(policy.isTargetUid(210522))
        assertFalse(policy.isTargetUid(-89478))
        for (invalid in listOf(-1, 0, 1000, 9999, 20000, 99000)) {
            policy.refresh { invalid }
            assertFalse(policy.isTargetUid(invalid))
            assertFalse(policy.isTargetUid(uid))
        }
        policy.refresh { uid }
        policy.refresh { null }
        assertFalse(policy.isTargetUid(uid))
    }

    @Test fun recursiveLookupFallsThroughAndGuardClearsEvenAfterThrowable() {
        policy.refresh { uid }
        assertThrows(LinkageError::class.java) {
            policy.refresh {
                policy.refresh { error("nested lookup executed") }
                assertFalse(policy.grantsPackage(APP_ID, record))
                assertFalse(policy.grantsUid(uid, record))
                assertFalse(policy.grantsAudio(uid, 0, arrayOf(record)))
                throw LinkageError("service unavailable")
            }
        }
        policy.refresh { uid + 1 }
        assertTrue(policy.grantsPackage(APP_ID, record))
        assertTrue(policy.isTargetUid(uid + 1))
        assertFalse(policy.isTargetUid(uid))
    }

    @Test(timeout = 5000) fun blockedLookupCannotBlockChecksOrRestoreRemovedUid() {
        policy.refresh { uid }
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val task = FutureTask {
            policy.refresh {
                started.countDown()
                release.await()
                uid
            }
        }
        Thread(task).apply { isDaemon = true }.start()
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(policy.grantsUid(uid, record))
            policy.invalidate()
            assertFalse(policy.grantsUid(uid, record))
            policy.refresh { uid + 1 }
        } finally {
            release.countDown()
        }
        task.get(2, TimeUnit.SECONDS)
        assertFalse(policy.isTargetUid(uid))
        assertTrue(policy.isTargetUid(uid + 1))
    }
}
