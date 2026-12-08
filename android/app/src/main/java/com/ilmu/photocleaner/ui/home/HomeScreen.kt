package com.ilmu.photocleaner.ui.home

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column

import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ilmu.photocleaner.R
import com.ilmu.photocleaner.domain.Album
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.CategorySmartAlbum
import com.ilmu.photocleaner.domain.ReviewScope
import com.ilmu.photocleaner.domain.SmartAlbum
import com.ilmu.photocleaner.domain.SmartAlbumFlag
import com.ilmu.photocleaner.review.ReviewEvent
import com.ilmu.photocleaner.review.ReviewUiState
import com.ilmu.photocleaner.ui.permission.PhotoPermissionState

/**
 * Entry screen: permission gate, album picker (Camera, WhatsApp Images, …),
 * with smart albums for flags and categories. Stateless — renders [state]
 * and dispatches events.
 */
@Composable
fun HomeScreen(
    state: ReviewUiState,
    permission: PhotoPermissionState,
    onEvent: (ReviewEvent) -> Unit,
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            text = "Swipe left to delete, right to keep.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        when {
            !permission.granted -> PermissionCard(
                permanentlyDenied = permission.permanentlyDenied,
                onRequest = permission.request,
                onOpenSettings = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                    )
                },
            )

            state.isLoading -> LoadingCard()

            state.error != null -> ErrorCard(
                message = state.error,
                onRetry = { onEvent(ReviewEvent.ReloadPhotos) },
            )

            else -> {
                AllPhotosCard(
                    photoCount = state.galleryPhotoCount,
                    onStartReview = { onEvent(ReviewEvent.SelectScope(ReviewScope.Gallery)) },
                )
                if (state.albums.isNotEmpty()) {
                    AlbumsCard(
                        albums = state.albums,
                        onAlbumSelected = { onEvent(ReviewEvent.SelectScope(ReviewScope.Album(it))) },
                    )
                }
                if (state.smartAlbums.isNotEmpty() || state.categorySmartAlbums.isNotEmpty()) {
                    SmartAlbumsCard(
                        smartAlbums = state.smartAlbums,
                        categorySmartAlbums = state.categorySmartAlbums,
                        onFlagSelected = { flag -> onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(flag))) },
                        onCategorySelected = { category -> onEvent(ReviewEvent.SelectScope(ReviewScope.Category(category))) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionCard(
    permanentlyDenied: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Filled.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
            Text("Photo access needed", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "Photo Cleaner only reads photos on this device. Nothing is ever uploaded.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (permanentlyDenied) {
                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Open settings") }
            } else {
                Button(
                    onClick = onRequest,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Allow photo access") }
            }
        }
    }
}

/** Slim, always-visible progress bar for the whole-gallery background scan. */
@Composable
private fun GalleryScanBar(progressPercent: Int) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "Scanning your gallery… $progressPercent%",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LinearProgressIndicator(
            progress = { progressPercent / 100f },
            modifier = Modifier.fillMaxWidth(),
            // WHY tertiary: the scan bar is the one blue accent left in the
            // scheme — everything else is neutral or white.
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
}


@Composable
private fun LoadingCard() {    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Text("Scanning your gallery…", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ErrorCard(message: String, onRetry: () -> Unit) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp),
            )
            Text("Couldn't load your photos", style = MaterialTheme.typography.titleMedium)
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Retry") }
        }
    }
}

@Composable
private fun AllPhotosCard(photoCount: Int, onStartReview: () -> Unit) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "$photoCount",
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "photos in your gallery",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = onStartReview,
                enabled = photoCount > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (photoCount > 0) "Review all photos" else "No photos found")
            }
        }
    }
}

@Composable
private fun AlbumsCard(
    albums: List<Album>,
    onAlbumSelected: (Album) -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Review a single album", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            albums.forEach { album ->
                AlbumRow(album = album, onClick = { onAlbumSelected(album) })
            }
        }
    }
}

@Composable
private fun AlbumRow(album: Album, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RectangleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val cover = album.coverPhotoUri
        if (cover != null) {
            AsyncImage(
                model = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RectangleShape),
            )
        } else {
            Icon(
                imageVector = Icons.Filled.PhotoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.displayName,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "${album.photoCount} photos",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Card that displays smart albums based on photo flags and categories.
 */
@Composable
private fun SmartAlbumsCard(
    smartAlbums: List<SmartAlbum>,
    categorySmartAlbums: List<CategorySmartAlbum>,
    onFlagSelected: (SmartAlbumFlag) -> Unit,
    onCategorySelected: (Category) -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Flag smart albums section
            Text("Smart albums", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            smartAlbums.forEach { album ->
                SmartAlbumRow(
                    album = album,
                    onClick = { onFlagSelected(album.flag) },
                )
            }
            
            // Category smart albums section
            if (categorySmartAlbums.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("What's in your photos", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                categorySmartAlbums.forEach { album ->
                    CategorySmartAlbumRow(
                        album = album,
                        onClick = { onCategorySelected(album.category) },
                    )
                }
            }
        }
    }
}

/**
 * Row component for a single smart album.
 */
@Composable
private fun SmartAlbumRow(
    album: SmartAlbum,
    onClick: () -> Unit,
) {
    val enabled = album.photoCount > 0
    val icon = when (album.flag) {
        SmartAlbumFlag.DUPLICATE -> Icons.Filled.ContentCopy
        SmartAlbumFlag.NEAR_DUPLICATE -> Icons.Filled.FilterNone
        SmartAlbumFlag.BLURRY -> Icons.Filled.BlurOn
        SmartAlbumFlag.TOO_DARK -> Icons.Filled.DarkMode
        SmartAlbumFlag.TOO_BRIGHT -> Icons.Filled.LightMode
    }
    
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RectangleShape)
            .let { if (enabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .let { if (!enabled) it.alpha(0.38f) else it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.flag.label,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "${album.photoCount} photos",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Row component for a single category smart album.
 */
@Composable
private fun CategorySmartAlbumRow(
    album: CategorySmartAlbum,
    onClick: () -> Unit,
) {
    val enabled = album.photoCount > 0
    val icon = when (album.category) {
        com.ilmu.photocleaner.domain.Category.FOOD -> Icons.Filled.Restaurant
        com.ilmu.photocleaner.domain.Category.PEOPLE -> Icons.Filled.People
        com.ilmu.photocleaner.domain.Category.DOCUMENT -> Icons.Filled.Description
        com.ilmu.photocleaner.domain.Category.PET -> Icons.Filled.Pets
        com.ilmu.photocleaner.domain.Category.SCENERY -> Icons.Filled.Landscape
        com.ilmu.photocleaner.domain.Category.MEME -> TODO("MEME is not a SmartAlbumCategory so should never appear here")
        com.ilmu.photocleaner.domain.Category.OTHER -> TODO("OTHER is not a SmartAlbumCategory so should never appear here")
    }
    
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RectangleShape)
            .let { if (enabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .let { if (!enabled) it.alpha(0.38f) else it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.label,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "${album.photoCount} photos",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}


