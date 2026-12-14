package com.sakib.myphone.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject

class PhoneDataProvider(private val context: Context) {

    fun listRecentMedia(limit: Int = 60): JSONArray {
        val result = JSONArray()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED
        )
        val uri: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val sort = "${MediaStore.MediaColumns.DATE_ADDED} DESC"

        runCatching {
            context.contentResolver.query(uri, projection, null, null, sort)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)

                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    result.put(
                        JSONObject().apply {
                            put("id", cursor.getLong(idIdx))
                            put("name", cursor.getString(nameIdx) ?: "image")
                            put("mimeType", cursor.getString(mimeIdx) ?: "image/*")
                            put("sizeBytes", cursor.getLong(sizeIdx))
                            put("dateAdded", cursor.getLong(dateIdx))
                        }
                    )
                    count++
                }
            }
        }
        return result
    }

    @SuppressLint("MissingPermission")
    fun listRecentCalls(limit: Int = 60): JSONArray {
        val result = JSONArray()
        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        )
        val sort = "${CallLog.Calls.DATE} DESC"

        runCatching {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                null,
                null,
                sort
            )?.use { cursor ->
                val numIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val nameIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val typeIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val dateIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val durIdx = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)

                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    val callType = when (cursor.getInt(typeIdx)) {
                        CallLog.Calls.INCOMING_TYPE -> "incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        else -> "other"
                    }
                    result.put(
                        JSONObject().apply {
                            put("number", cursor.getString(numIdx) ?: "")
                            put("name", cursor.getString(nameIdx) ?: "")
                            put("type", callType)
                            put("date", cursor.getLong(dateIdx))
                            put("durationSec", cursor.getLong(durIdx))
                        }
                    )
                    count++
                }
            }
        }
        return result
    }

    @SuppressLint("MissingPermission")
    fun listContacts(query: String = "", limit: Int = 100): JSONArray {
        val result = JSONArray()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = if (query.isNotBlank()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?"
        } else {
            null
        }
        val selectionArgs = if (query.isNotBlank()) arrayOf("%$query%") else null

        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                var count = 0
                while (cursor.moveToNext() && count < limit) {
                    result.put(
                        JSONObject().apply {
                            put("name", cursor.getString(nameIdx) ?: "")
                            put("number", cursor.getString(numIdx) ?: "")
                        }
                    )
                    count++
                }
            }
        }
        return result
    }
}
