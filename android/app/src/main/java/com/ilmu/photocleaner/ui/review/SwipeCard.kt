package com.ilmu.photocleaner.ui.review

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.SwipeDirection
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * The Tinder-style review card. Draggable; a swipe past [SWIPE_FRACTION] of
 * the card width resolves into [onSwiped], otherwise the card springs back.
 * Stateless apart from its own drag animation state.
 *
 * [onSwiped] fires synchronously when the drag ends past the threshold —
 * the fly-off animation is rendered by the outgoing card in ReviewScreen —
 * so an immediate Undo always reverts THIS swipe, not an earlier one.
 */
@Composable
fun SwipeCard(
    photo: Photo,
    modifier: Modifier = Modifier,
    badges: List<String> = emptyList(),
    onSwiped: (SwipeDirection, startX: Float, startY: Float) -> Unit,
) {
    var offsetX by remember(photo.id) { mutableFloatStateOf(0f) }
    var offsetY by remember(photo.id) { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.LONG) }
    val takenDate = remember(photo.id) { Date(photo.dateTakenMillis) }
    val description = remember(photo.id) {
        "Photo, taken ${dateFormat.format(takenDate)}"
    }

    // WHY: ramps fade the KEEP / DELETE badges in proportionally to the drag.
    val keepAlpha = (offsetX / DRAG_REVEAL_DISTANCE).coerceIn(0f, 1f)
    val deleteAlpha = (-offsetX / DRAG_REVEAL_DISTANCE).coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .clip(CardShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .graphicsLayer {
                translationX = offsetX
                translationY = offsetY
                rotationZ = offsetX / ROTATION_DIVISOR
            }
            .pointerInput(photo.id) {
                detectDragGestures(
                    onDragEnd = {
                        val threshold = size.width * SWIPE_FRACTION
                        // WHY 0.3: past ~a third of the card width the user's
                        // intent is unambiguous on both small and large screens.
                        val direction = when {
                            offsetX > threshold -> SwipeDirection.RIGHT
                            offsetX < -threshold -> SwipeDirection.LEFT
                            else -> null
                        }
                        if (direction == null) {
                            scope.launch {
                                animate(offsetX, 0f) { value, _ -> offsetX = value }
                                animate(offsetY, 0f) { value, _ -> offsetY = value }
                            }
                        } else {
                            // WHY: commit at release, not after a fly-off
                            // animation — otherwise an Undo tapped during the
                            // animation pops an older swipe and this one
                            // lands afterwards, re-advancing the deck.
                            onSwiped(direction, offsetX, offsetY)
                        }
                    },
                ) { change, dragAmount ->
                    change.consume()
                    offsetX += dragAmount.x
                    offsetY += dragAmount.y
                }
            },
    ) {
        AsyncImage(
            model = photo.uri,
            contentDescription = description,
            // WHY Fit: the user must see the WHOLE photo to judge it — Crop
            // zoomed in and hid the edges. Letterboxing beats uncertainty.
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        // Bottom scrim so the date stays readable on bright photos.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.85f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.5f),
                    )
                ),
        )
        Text(
            text = dateFormat.format(takenDate),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(12.dp),
        )
        if (badges.isNotEmpty()) {
            BadgeRow(
                badges = badges,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
            )
        }
        SwipeBadge(
            text = "KEEP",
            color = MaterialTheme.colorScheme.primary,
            alpha = keepAlpha,
            rotation = -12f,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp),
        )
        SwipeBadge(
            text = "DELETE",
            color = MaterialTheme.colorScheme.error,
            alpha = deleteAlpha,
            rotation = 12f,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(16.dp),
        )
    }
}

/**
 * Why-photo badges (Screenshot, Duplicate, Blurry, …), capped at
 * [MAX_BADGES] so four chips never wrap over the photo on small screens.
 */
private const val MAX_BADGES = 3

@Composable
internal fun BadgeRow(badges: List<String>, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        badges.take(MAX_BADGES).forEach { badge ->
            Surface(
                shape = RectangleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
internal fun SwipeBadge(
    text: String,
    color: Color,
    alpha: Float,
    rotation: Float,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        color = color,
        // ExtraBold is the heaviest bundled JetBrains Mono weight.
        fontWeight = FontWeight.ExtraBold,
        fontSize = 28.sp,
        letterSpacing = 2.sp,
        modifier = modifier
            .graphicsLayer {
                this.alpha = alpha
                rotationZ = rotation
            }
            .border(width = 3.dp, color = color, shape = RectangleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

internal val CardShape = RectangleShape
private const val SWIPE_FRACTION = 0.3f
private const val DRAG_REVEAL_DISTANCE = 250f
private const val ROTATION_DIVISOR = 25f
