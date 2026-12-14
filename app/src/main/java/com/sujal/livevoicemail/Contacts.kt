package com.sujal.livevoicemail

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup

internal fun callerName(contact: CharSequence?, display: CharSequence?, number: String): String =
    listOf(contact, display, number).firstOrNull { !it.isNullOrBlank() }?.toString()?.trim() ?: "Unknown caller"

internal fun Context.canReadContacts() =
    checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

/** Call on an IO dispatcher. Permission may change between the check and query. */
internal fun Context.contactName(number: String): String? {
    if (number.isBlank() || !canReadContacts()) return null
    return runCatching {
        val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()
}
