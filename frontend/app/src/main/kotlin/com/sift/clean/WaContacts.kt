package com.sift.clean

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract

/**
 * The phone's contacts, read only to show names instead of numbers in the WhatsApp lists, and only
 * when the user allows Contacts. Kept in memory for a minute; never saved or uploaded.
 */
object WaContacts {

    private val PROFILES = arrayOf(
        "vnd.android.cursor.item/vnd.com.whatsapp.profile",
        "vnd.android.cursor.item/vnd.com.whatsapp.w4b.profile",
    )

    @Volatile private var cached: WaNames? = null
    @Volatile private var readAt = 0L

    fun allowed(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** The names, or null without the permission. Outside the main thread. */
    @Synchronized
    fun names(ctx: Context): WaNames? {
        if (!allowed(ctx)) { cached = null; return null }
        cached?.let { if (System.currentTimeMillis() - readAt < 60_000) return it }
        return try {
            val profiles = ArrayList<Pair<String, String>>()
            ctx.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.DATA1, ContactsContract.Data.DISPLAY_NAME_PRIMARY),
                "${ContactsContract.Data.MIMETYPE} IN (?, ?)", PROFILES, null,
            )?.use { c -> while (c.moveToNext()) profiles.add((c.getString(0) ?: continue) to (c.getString(1) ?: continue)) }
            val phones = ArrayList<Pair<String, String>>()
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                ),
                null, null, null,
            )?.use { c -> while (c.moveToNext()) phones.add((c.getString(1) ?: c.getString(0) ?: continue) to (c.getString(2) ?: continue)) }
            WaNames(profiles, phones).also { cached = it; readAt = System.currentTimeMillis() }
        } catch (e: Exception) {
            CleanLog.add("WHATSAPP: contacts not readable (${e.javaClass.simpleName})")
            null
        }
    }
}
