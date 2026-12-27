package com.airbridge.app.net

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.OutputStream

object MediaSaver {

    data class SavedFileHandle(
        val outputStream: OutputStream,
        val displayName: String,
        val contentUri: Uri?,
        val filePath: String?,
        val finalizeBlock: (success: Boolean) -> Unit
    )

    /**
     * Opens a streaming destination straight into Android Gallery (Pictures/AirBridge or Movies/AirBridge)
     * for images/videos, or Downloads/AirBridge for generic files, using zero intermediate RAM buffering.
     */
    fun openDestination(
        context: Context,
        rawFileName: String,
        mimeType: String,
        saveMediaToGallery: Boolean
    ): SavedFileHandle {
        val cleanName = rawFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[<>:\"|?*]"), "_")
            .ifBlank { "airbridge_${System.currentTimeMillis()}" }

        val isImage = mimeType.startsWith("image/", ignoreCase = true)
        val isVideo = mimeType.startsWith("video/", ignoreCase = true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val (collection, relativePath) = when {
                saveMediaToGallery && isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to
                    "${Environment.DIRECTORY_PICTURES}/AirBridge"
                saveMediaToGallery && isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to
                    "${Environment.DIRECTORY_MOVIES}/AirBridge"
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to
                    "${Environment.DIRECTORY_DOWNLOADS}/AirBridge"
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(collection, values)
            if (uri != null) {
                val out = resolver.openOutputStream(uri)
                if (out != null) {
                    return SavedFileHandle(
                        outputStream = out,
                        displayName = cleanName,
                        contentUri = uri,
                        filePath = "$relativePath/$cleanName",
                        finalizeBlock = { success ->
                            runCatching { out.flush() }
                            runCatching { out.close() }
                            if (success) {
                                val done = ContentValues().apply {
                                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                                }
                                resolver.update(uri, done, null, null)
                            } else {
                                resolver.delete(uri, null, null)
                            }
                        }
                    )
                }
            }
        }

        // Legacy API 26-28 or fallback into app external Downloads directory
        val baseDir = when {
            saveMediaToGallery && isImage -> File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                "AirBridge"
            )
            saveMediaToGallery && isVideo -> File(
                context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir,
                "AirBridge"
            )
            else -> File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "AirBridge"
            )
        }.apply { mkdirs() }

        val target = uniqueFile(baseDir, cleanName)
        val out = target.outputStream()
        return SavedFileHandle(
            outputStream = out,
            displayName = target.name,
            contentUri = null,
            filePath = target.absolutePath,
            finalizeBlock = { success ->
                runCatching { out.flush() }
                runCatching { out.close() }
                if (success) {
                    if (isImage || isVideo) {
                        MediaScannerConnection.scanFile(
                            context,
                            arrayOf(target.absolutePath),
                            arrayOf(mimeType),
                            null
                        )
                    }
                } else {
                    target.delete()
                }
            }
        )
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$counter$ext")
            counter++
        }
        return candidate
    }
}
