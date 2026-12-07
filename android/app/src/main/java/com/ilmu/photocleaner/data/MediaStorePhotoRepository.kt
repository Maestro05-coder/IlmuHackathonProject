package com.ilmu.photocleaner.data

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.ilmu.photocleaner.domain.Album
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

    override suspend fun loadPhotos(albumId: Long?): Result<List<Photo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_ADDED,
                    MediaStore.Images.Media.DATE_MODIFIED,
                    MediaStore.Images.Media.SIZE,
                )
                // WHY: filter by BUCKET_ID in the query rather than in memory —
                // MediaStore can answer bucket-filtered scans straight from its index.
                val selection = albumId?.let { "${MediaStore.Images.Media.BUCKET_ID} = ?" }
                val selectionArgs = albumId?.let { arrayOf(it.toString()) }
                val photos = mutableListOf<Photo>()
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    SORT_NEWEST_FIRST,
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                    val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                    val dateModifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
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
                            // DATE_MODIFIED is in seconds, convert to milliseconds.
                            dateModifiedMillis = cursor.getLong(dateModifiedColumn) * MILLIS_PER_SECOND,
                            displayName = cursor.getString(nameColumn),
                            sizeBytes = cursor.getLong(sizeColumn),
                        )
                    }
                }
                photos
            }
        }

    override suspend fun loadAlbums(): Result<List<Album>> = withContext(Dispatchers.IO) {
        runCatching {
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.BUCKET_ID,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            )
            // Rows arrive newest-first, so the first photo seen per bucket is the cover.
            data class AlbumAggregate(
                var displayName: String,
                var photoCount: Int,
                var coverPhotoUri: String?,
            )
            val byBucket = HashMap<Long, AlbumAggregate>()
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                SORT_NEWEST_FIRST,
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val bucketIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
                val bucketNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val bucketId = cursor.getLong(bucketIdColumn)
                    val id = cursor.getLong(idColumn)
                    val aggregate = byBucket.getOrPut(bucketId) {
                        AlbumAggregate(
                            displayName = cursor.getString(bucketNameColumn)
                                ?: FALLBACK_ALBUM_NAME,
                            photoCount = 0,
                            coverPhotoUri = null,
                        )
                    }
                    aggregate.photoCount++
                    if (aggregate.coverPhotoUri == null) {
                        aggregate.coverPhotoUri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id,
                        ).toString()
                    }
                }
            }
            byBucket.map { (bucketId, aggregate) ->
                Album(
                    id = bucketId,
                    displayName = aggregate.displayName,
                    photoCount = aggregate.photoCount,
                    coverPhotoUri = aggregate.coverPhotoUri,
                )
            }.sortedByDescending { it.photoCount }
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

    override suspend fun loadRgbThumbnail(photo: Photo, maxEdgePx: Int): RgbThumbnail? =
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(photo.uri)
                val bitmap = decodeThumbnail(uri, maxEdgePx)
                // loadThumbnail (Q+) may hand back a hardware bitmap,
                // which getPixels cannot read — one copy makes it
                // software (the sampled path already is).
                val software = if (bitmap.config == Bitmap.Config.HARDWARE) {
                    bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        ?: throw IllegalStateException("hardware bitmap copy failed for $uri")
                } else {
                    bitmap
                }
                val w = software.width
                val h = software.height
                val stride = w
                val pixels = IntArray(stride * h)
                software.getPixels(pixels, 0, stride, 0, 0, w, h)
                RgbThumbnail(w, h, pixels)
            }.getOrNull()
        }

    /**
     * The one decode step: MediaStore's OS-managed thumbnail on
     * Android 10+, the two-pass sampled decode below that.
     *
     * WHY loadThumbnail (Q+): ONE provider call replaces the old
     * three-stream dance (bounds pass, sampled decode, EXIF rotation) —
     * on-device (Dec 2026) the old path crawled at ~4 minutes for 7% of
     * a mid-range gallery. MediaStore serves upright, provider-cached
     * thumbnails. The pixel provenance differs from the sampled decode,
     * which shifts the dHash: ANY change here must bump
     * [com.ilmu.photocleaner.data.mlkit.CategoryMappingConfig.MODEL_VERSION]
     * in the same commit so cached rows re-derive consistently.
     */
    private fun decodeThumbnail(uri: Uri, maxEdgePx: Int): Bitmap =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.loadThumbnail(uri, Size(maxEdgePx, maxEdgePx), null)
        } else {
            decodeSampledUpright(uri, maxEdgePx)
        }

    /**
     * Pre-Android-10 decode: bounds pass → power-of-two sampled decode →
     * EXIF rotation. The decode parameters are FROZEN: the grayscale
     * bytes derived from this thumbnail feed the Rust dHash, which keys
     * the Room cache — any change to the bounds pass, the
     * sampleSizeFor(…, maxEdgePx) call, the decodeStream,
     * applyExifRotation or the getPixels stride changes the hash and
     * silently invalidates every cached row (full-gallery re-analysis)
     * unless MODEL_VERSION is bumped in the same commit.
     */
    private fun decodeSampledUpright(uri: Uri, maxEdgePx: Int): Bitmap {
        // Pass 1: bounds only, to compute the sample size.
        // WHY the decodeStream result is ignored: with inJustDecodeBounds
        // the decoder returns null BY DESIGN — only the populated
        // outWidth/outHeight matter. (An earlier elvis here treated that
        // null as a failed stream-open, so EVERY readable photo degraded
        // to the fallback signal: hash 0, no flags, no labels — every
        // smart album counted zero.) A stream that fails to open leaves
        // outWidth at -1, which the check below catches.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "could not decode bounds for $uri" }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxEdgePx)
        }
        val stream = resolver.openInputStream(uri)
            ?: throw IllegalStateException("could not open $uri")
        val bitmap = stream.use { input ->
            BitmapFactory.decodeStream(input, null, options)
        } ?: throw IllegalStateException("could not decode $uri")
        return applyExifRotation(uri, bitmap)
    }

    /**
     * Pass-2 sample size so the decoded bitmap's longest edge is at most
     * [maxEdgePx] after the nearest power-of-two downsample.
     */
    private fun sampleSizeFor(width: Int, height: Int, maxEdgePx: Int): Int {
        var sample = 1
        var longest = maxOf(width, height)
        while (longest / (sample * 2) >= maxEdgePx) sample *= 2
        return sample
    }

    /** Applies the EXIF transform (rotation and/or flip) from the source stream. */
    private fun applyExifRotation(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = resolver.openInputStream(uri)?.use { input ->
            ExifInterface(input).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: ExifInterface.ORIENTATION_NORMAL

        val transform = exifTransformFor(orientation)
        if (transform.rotationDegrees == 0 && !transform.flipHorizontal && !transform.flipVertical) {
            return bitmap
        }
        val matrix = Matrix().apply {
            postRotate(transform.rotationDegrees.toFloat())
            if (transform.flipHorizontal) postScale(-1f, 1f)
            if (transform.flipVertical) postScale(1f, -1f)
        }
        return Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true,
        )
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
        const val FALLBACK_ALBUM_NAME = "Unnamed album"
    }
}
