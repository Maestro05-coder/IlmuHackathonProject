package com.ilmu.photocleaner.data

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.ilmu.photocleaner.domain.Photo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * MediaStore-backed repository. All queries run on [Dispatchers.IO].
 *
 * Privacy: photos never leave the device — this class only reads local
 * MediaStore rows and never transmits image data anywhere.
 */
class MediaStorePhotoRepository(context: Context) : PhotoRepository {

    private val resolver = context.contentResolver

    override suspend fun loadPhotos(): Result<List<Photo>> = withContext(Dispatchers.IO) {
        runCatching {
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.SIZE,
            )
            val photos = mutableListOf<Photo>()
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                SORT_NEWEST_FIRST,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    photos += Photo(
                        id = id,
                        uri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id,
                        ).toString(),
                        // Fall back to DATE_ADDED when DATE_TAKEN is unset (e.g. screenshots).
                        dateTakenMillis = when {
                            cursor.isNull(dateTakenColumn) ->
                                cursor.getLong(dateAddedColumn) * MILLIS_PER_SECOND
                            else -> cursor.getLong(dateTakenColumn)
                        },
                        displayName = cursor.getString(nameColumn),
                        sizeBytes = cursor.getLong(sizeColumn),
                    )
                }
            }
            photos
        }
    }

    override suspend fun trashPhotos(photos: List<Photo>): DeletionResult =
        withContext(Dispatchers.IO) {
            if (photos.isEmpty()) return@withContext DeletionResult.Success
            val uris = photos.map { Uri.parse(it.uri) }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Trash-first so the user can restore photos from their gallery app.
                runCatching {
                    val pendingIntent = MediaStore.createTrashRequest(resolver, uris, true)
                    DeletionResult.ConfirmationRequired(pendingIntent.intentSender)
                }.getOrElse { throwable -> DeletionResult.Failure(throwable) }
            } else {
                deleteDirectly(uris)
            }
        }

    /**
     * Pre-Android-11 path: delete each URI directly. On Android 10, deleting
     * media owned by another app throws [RecoverableSecurityException], whose
     * pending intent we surface for user approval.
     */
    private fun deleteDirectly(uris: List<Uri>): DeletionResult {
        var approval: IntentSender? = null
        var allDeleted = true
        for (uri in uris) {
            try {
                @Suppress("DEPRECATION")
                resolver.delete(uri, null, null)
            } catch (security: SecurityException) {
                approval = recoverableSecuritySender(security)
                allDeleted = false
            } catch (throwable: Exception) {
                return DeletionResult.Failure(throwable)
            }
        }
        val sender = approval
        return when {
            sender != null -> DeletionResult.ConfirmationRequired(sender)
            allDeleted -> DeletionResult.Success
            else -> DeletionResult.Failure(
                IllegalStateException("Could not delete requested photos")
            )
        }
    }

    private fun recoverableSecuritySender(exception: SecurityException): IntentSender? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // userAction is a RemoteAction; its PendingIntent carries the IntentSender.
            (exception as? RecoverableSecurityException)
                ?.userAction
                ?.actionIntent
                ?.intentSender
        } else {
            // Below Android 10 there is no recoverable flow for other apps' media.
            null
        }

    private companion object {
        const val SORT_NEWEST_FIRST = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        const val MILLIS_PER_SECOND = 1_000L
    }
}
