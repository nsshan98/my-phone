package com.sakib.myphone.data

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap 
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.MediaStore
import android.util.Base64
import android.util.Size
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class PhoneDataProvider(private val context: Context) {

    fun listRecentMedia(limit: Int = 100, offset: Int = 0): Pair<JSONArray, Boolean> {
        val result = JSONArray()
        var hasMore = false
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

                if (cursor.moveToPosition(offset)) {
                    var count = 0
                    do {
                        if (count >= limit) {
                            hasMore = true
                            break
                        }
                        val id = cursor.getLong(idIdx)
                        val thumb = getThumbnailDataUrl(id)
                        result.put(
                            JSONObject().apply {
                                put("id", id)
                                put("name", cursor.getString(nameIdx) ?: "image")
                                put("mimeType", cursor.getString(mimeIdx) ?: "image/*")
                                put("sizeBytes", cursor.getLong(sizeIdx))
                                put("dateAdded", cursor.getLong(dateIdx))
                                if (thumb != null) put("thumb", thumb)
                            }
                        )
                        count++
                    } while (cursor.moveToNext())
                }
            }
        }
        return result to hasMore
    }

    fun getThumbnailDataUrl(id: Long): String? {
        return runCatching {
            val contentUri = ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                id
            )
            val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(contentUri, Size(320, 320), null)
            } else {
                loadDownsampledBitmap(contentUri, 320)
            }
            bitmap?.let { encodeJpegDataUrl(it, 72) }
        }.getOrNull()
    }

    fun getFullImageDataUrl(id: Long, maxDim: Int = 1600): String? {
        return runCatching {
            val contentUri = ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                id
            )
            val bitmap = loadDownsampledBitmap(contentUri, maxDim) ?: return null
            encodeJpegDataUrl(bitmap, 85)
        }.getOrNull()
    }

    private fun loadDownsampledBitmap(uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }

    private fun encodeJpegDataUrl(bitmap: Bitmap, quality: Int): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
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
    fun listContacts(query: String = "", limit: Int = 1000): JSONArray {
        val result = JSONArray()
        val seen = HashSet<String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = if (query.isNotBlank()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        } else {
            null
        }
        val selectionArgs = if (query.isNotBlank()) arrayOf("%$query%", "%$query%") else null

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
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val number = cursor.getString(numIdx)?.trim().orEmpty()
                    val key = "${name.lowercase()}|${number.replace(Regex("[\\s-]"), "")}"
                    if (number.isBlank() || !seen.add(key)) continue
                    result.put(
                        JSONObject().apply {
                            put("name", name)
                            put("number", number)
                        }
                    )
                    count++
                }
            }
        }
        return result
    }

    fun listInstalledApps(): JSONArray {
        val result = JSONArray()
        val seen = HashSet<String>()
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = context.packageManager.queryIntentActivities(intent, 0)
            val apps = resolved.mapNotNull { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (!seen.add(pkg)) return@mapNotNull null
                val label = ri.loadLabel(context.packageManager)?.toString()?.trim().orEmpty()
                if (label.isEmpty()) pkg else label
                (if (label.isEmpty()) pkg else label) to pkg
            }.sortedBy { it.first.lowercase() }

            for ((name, pkg) in apps) {
                result.put(
                    JSONObject().apply {
                        put("name", name)
                        put("pkg", pkg)
                    }
                )
            }
        }
        return result
    }
}
