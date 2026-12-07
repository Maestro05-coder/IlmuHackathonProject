package com.ilmu.photocleaner.ui.review

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.SwipeDirection
import com.ilmu.photocleaner.review.DeletionState
import com.ilmu.photocleaner.review.ReviewEvent
import com.ilmu.photocleaner.review.ReviewUiState

/** Review session: swipe-card deck, decision buttons, apply flow. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(
    state: ReviewUiState,
    onEvent: (ReviewEvent) -> Unit,
    onExit: () -> Unit,
    snackbarHostState: SnackbarHostState,
) {
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    val deletionBusy = state.deletionState == DeletionState.IN_PROGRESS ||
        state.deletionState == DeletionState.AWAITING_APPROVAL

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            // WHY a two-line title: "Album · 123 / 400" wraps on long album
            // names, pushing the counter behind the card stack. Separate
            // lines keep the name and counter readable at any length.
            title = {
                Column {
                    Text(
                        text = state.reviewScopeName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${state.reviewedCount} / ${state.totalPhotos}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onExit) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to home",
                    )
                }
            },
            actions = {
                // Persistent undo replaces the per-swipe snackbar: always one
                // tap away, never covers the buttons below, and repeatable —
                // each tap steps back one more swipe.
                if (state.canUndo) {
                    IconButton(onClick = { onEvent(ReviewEvent.UndoLastSwipe) }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = "Undo last swipe",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    text = "${state.keptIds.size} kept · ${state.deletedIds.size} del",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(end = 16.dp),
                )
            },
        )
        LinearProgressIndicator(
            progress = {
                if (state.totalPhotos == 0) 0f
                else state.reviewedCount.toFloat() / state.totalPhotos
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            when {
                state.isLoading -> CenteredLoading()
                state.isAnalyzing && state.photos.isEmpty() -> AnalyzingOverlay(
                    progressPercent = state.analysisProgress,
                )
                // WHY before error: if photos loaded but classification failed,
                // the user still reviews the unclassified deck (plan contract),
                // with the error surfaced by a snackbar — not stuck on retry.
                state.isDeckEmpty -> DeckFinishedPanel(
                    markedForDeletion = state.deletedIds.size,
                    canUndo = state.canUndo,
                    onUndo = { onEvent(ReviewEvent.UndoLastSwipe) },
                    onApply = { showDeleteConfirmation = true },
                    onFinish = { onEvent(ReviewEvent.FinishReview) },
                )

                state.photos.isNotEmpty() -> CardStack(
                    state = state,
                    onSwiped = { direction -> onEvent(ReviewEvent.Swipe(direction)) },
                )

                state.error != null -> ErrorPanel(
                    message = state.error,
                    onRetry = { onEvent(ReviewEvent.ReloadPhotos) },
                )

                else -> CenteredLoading()
            }
        }

        // WHY inline instead of the Scaffold host: the Scaffold's snackbar
        // overlays the bottom of the screen and blocks the buttons below.
        // Inline, it takes part in layout and can never cover them.
        SnackbarHost(hostState = snackbarHostState)

        // Background work never blocks swiping: a slim banner while the
        // Rust pipeline classifies. Album analysis first; otherwise the
        // whole-gallery scan keeps the user posted on total progress.
        if (state.isAnalyzing) {
            ScanBanner(label = "Scanning album… ${state.analysisProgress}%", progressPercent = state.analysisProgress)
        } else if (state.isScanning) {
            ScanBanner(label = "Scanning gallery… ${state.scanProgress}%", progressPercent = state.scanProgress)
        }

        DecisionBar(
            canDecide = state.currentPhoto != null,
            onKeep = { onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT)) },
            onDelete = { onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT)) },
        )
        ApplyBar(
            markedForDeletion = state.deletedIds.size,
            busy = deletionBusy,
            onApply = { showDeleteConfirmation = true },
        )
    }

    if (showDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = { Text("Delete ${state.deletedIds.size} photos?") },
            text = {
                Text("They'll be moved to your gallery's trash, so you can restore them.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirmation = false
                        onEvent(ReviewEvent.ApplyDeletions)
                    }
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmation = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun CenteredLoading() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

/** Shown while the Rust pipeline classifies the album, before the deck appears. */
@Composable
private fun AnalyzingOverlay(progressPercent: Int) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            text = "Classifying photos… $progressPercent%",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Slim, non-blocking scan indicator shown above the decision bar while
 * the user is already swiping: never covers the card stack or buttons.
 */
@Composable
private fun ScanBanner(label: String, progressPercent: Int) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LinearProgressIndicator(
            progress = { progressPercent / 100f },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ErrorPanel(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Couldn't load your photos", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onRetry) { Text("Retry") }
    }
}

@Composable
private fun DeckFinishedPanel(
    markedForDeletion: Int,
    canUndo: Boolean,
    onUndo: () -> Unit,
    onApply: () -> Unit,
    onFinish: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("You've seen every photo", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (markedForDeletion > 0) {
                "$markedForDeletion marked for deletion"
            } else {
                "Nothing marked for deletion"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        if (canUndo) {
            TextButton(onClick = onUndo) { Text("Undo last swipe") }
        }
        if (markedForDeletion > 0) {
            Button(onClick = onApply, modifier = Modifier.fillMaxWidth(0.7f)) {
                Text("Delete marked photos")
            }
            Spacer(Modifier.height(8.dp))
        }
        OutlinedButton(onClick = onFinish, modifier = Modifier.fillMaxWidth(0.7f)) {
            Text("Finish without deleting")
        }
    }
}

@Composable
private fun CardStack(state: ReviewUiState, onSwiped: (SwipeDirection) -> Unit) {
    val current = state.currentPhoto ?: return
    // Clone of the just-swiped card flying off-screen. Kept here (not inside
    // SwipeCard) so the swipe decision commits synchronously at release while
    // the animation still plays — an Undo tapped mid-flight then cleanly
    // restores the swiped photo instead of racing the animation.
    var outgoing by remember { mutableStateOf<OutgoingSwipe?>(null) }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // Drawn first = furthest behind.
        state.photos.getOrNull(state.currentIndex + 2)?.let { photo ->
            StackedCard(photo = photo, scale = 0.88f)
        }
        state.photos.getOrNull(state.currentIndex + 1)?.let { photo ->
            StackedCard(photo = photo, scale = 0.94f)
        }
        SwipeCard(
            photo = current,
            badges = state.signals[current.id]?.badges().orEmpty(),
            modifier = Modifier.fillMaxSize(),
            onSwiped = { direction, startX, startY ->
                outgoing = OutgoingSwipe(current, direction, startX, startY)
                onSwiped(direction)
            },
        )
        // Hide the clone when an Undo already restored its photo as current,
        // so the card visually "comes back" instead of ghosting away.
        val flying = outgoing?.takeIf { it.photo.id != current.id }
        if (flying != null) {
            OutgoingCard(
                swipe = flying,
                onGone = { if (outgoing?.photo?.id == flying.photo.id) outgoing = null },
            )
        }
    }
}

/** A swipe that was committed and is animating off-screen. */
private data class OutgoingSwipe(
    val photo: Photo,
    val direction: SwipeDirection,
    val startX: Float,
    val startY: Float,
)

@Composable
private fun OutgoingCard(swipe: OutgoingSwipe, onGone: () -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val cardWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        var progress by remember(swipe.photo.id) { mutableFloatStateOf(0f) }
        // WHY a short fixed tween: only one outgoing card is tracked, so a
        // fast, predictable duration keeps rapid consecutive swipes smooth.
        LaunchedEffect(swipe.photo.id) {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = tween(durationMillis = FLY_OUT_DURATION_MS),
            ) { value, _ -> progress = value }
            onGone()
        }
        val targetX = if (swipe.direction == SwipeDirection.LEFT) -cardWidthPx else cardWidthPx
        AsyncImage(
            model = swipe.photo.uri,
            // Decorative clone of a card the user already decided on.
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = swipe.startX + (targetX - swipe.startX) * progress
                    translationY = swipe.startY * (1f - progress)
                    rotationZ = translationX / OUTGOING_ROTATION_DIVISOR
                    shape = CardShape
                    clip = true
                },
        )
        SwipeBadge(
            text = if (swipe.direction == SwipeDirection.LEFT) "DELETE" else "KEEP",
            color = if (swipe.direction == SwipeDirection.LEFT) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            },
            alpha = 1f - progress,
            rotation = if (swipe.direction == SwipeDirection.LEFT) 12f else -12f,
            modifier = Modifier
                .align(
                    if (swipe.direction == SwipeDirection.LEFT) Alignment.TopStart
                    else Alignment.TopEnd
                )
                .padding(16.dp),
        )
    }
}

@Composable
private fun StackedCard(photo: Photo, scale: Float) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = 0.5f
            }
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        AsyncImage(
            model = photo.uri,
            // Decorative: the peeking card behind the current one.
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun DecisionBar(
    canDecide: Boolean,
    onKeep: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Swipe left to delete · right to keep",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FilledTonalButton(
                onClick = onKeep,
                enabled = canDecide,
                modifier = Modifier.weight(1f),
            ) {
                Icon(imageVector = Icons.Filled.Check, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Keep")
            }
            FilledTonalButton(
                onClick = onDelete,
                enabled = canDecide,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
            ) {
                Icon(imageVector = Icons.Filled.Delete, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Delete")
            }
        }
    }
}

@Composable
private fun ApplyBar(
    markedForDeletion: Int,
    busy: Boolean,
    onApply: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 8.dp),
    ) {
        Button(
            onClick = onApply,
            enabled = markedForDeletion > 0 && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                if (markedForDeletion > 0) {
                    "Apply deletions ($markedForDeletion)"
                } else {
                    "No photos marked"
                }
            )
        }
        if (busy) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Waiting for system confirmation…",
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// Matches the rotation feel of an in-progress drag (ROTATION_DIVISOR in SwipeCard).
private const val OUTGOING_ROTATION_DIVISOR = 25f
private const val FLY_OUT_DURATION_MS = 250
