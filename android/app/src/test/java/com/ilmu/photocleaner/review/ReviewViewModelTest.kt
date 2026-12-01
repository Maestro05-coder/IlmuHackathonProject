package com.ilmu.photocleaner.review

import com.ilmu.photocleaner.data.DeletionResult
import com.ilmu.photocleaner.data.PhotoRepository
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.SwipeDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReviewViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var repository: FakePhotoRepository
    private lateinit var viewModel: ReviewViewModel
    private val emittedOneShots = mutableListOf<ReviewOneShot>()
    private var collectJob: Job? = null

    private val photos = listOf(
        Photo(1L, "content://media/1", 1_000L, "one.jpg", 100L),
        Photo(2L, "content://media/2", 2_000L, "two.jpg", 200L),
        Photo(3L, "content://media/3", 3_000L, "three.jpg", 300L),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = FakePhotoRepository(loadResult = Result.success(photos))
        viewModel = ReviewViewModel(repository)
        collectJob = CoroutineScope(testDispatcher).launch {
            viewModel.oneShots.collect { emittedOneShots += it }
        }
    }

    @After
    fun tearDown() {
        collectJob?.cancel()
        Dispatchers.resetMain()
    }

    private fun grantPermissionAndLoad() {
        viewModel.onEvent(ReviewEvent.PermissionsChanged(true))
    }

    @Test
    fun `permissions granted loads photos`() {
        grantPermissionAndLoad()
        val state = viewModel.uiState.value
        assertTrue(state.permissionGranted)
        assertEquals(photos, state.photos)
        assertFalse(state.isLoading)
    }

    @Test
    fun `swipe right keeps photo and advances`() {
        grantPermissionAndLoad()
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))
        val state = viewModel.uiState.value
        assertEquals(setOf(1L), state.keptIds)
        assertTrue(state.deletedIds.isEmpty())
        assertEquals(1, state.currentIndex)
        assertEquals(2L, state.currentPhoto?.id)
    }

    @Test
    fun `swipe left marks deletion and offers undo snackbar`() {
        grantPermissionAndLoad()
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        val state = viewModel.uiState.value
        assertEquals(setOf(1L), state.deletedIds)
        assertTrue(state.keptIds.isEmpty())
        val snackbar = emittedOneShots.filterIsInstance<ReviewOneShot.ShowSnackbar>().single()
        assertEquals("Undo", snackbar.actionLabel)
        assertEquals(ReviewEvent.UndoLastSwipe, snackbar.action)
    }

    @Test
    fun `undo reverts last swipe`() {
        grantPermissionAndLoad()
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        viewModel.onEvent(ReviewEvent.UndoLastSwipe)
        val state = viewModel.uiState.value
        assertEquals(0, state.currentIndex)
        assertTrue(state.deletedIds.isEmpty())
        assertEquals(1L, state.currentPhoto?.id)
        assertNull(state.lastSwipe)
    }

    @Test
    fun `swiping through whole deck empties it`() {
        grantPermissionAndLoad()
        repeat(photos.size) { viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT)) }
        val state = viewModel.uiState.value
        assertTrue(state.isDeckEmpty)
        assertEquals(3, state.reviewedCount)
        assertEquals(0, state.remainingCount)
    }

    @Test
    fun `apply deletions trashes marked photos and finishes session`() {
        grantPermissionAndLoad()
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))
        viewModel.onEvent(ReviewEvent.ApplyDeletions)
        val state = viewModel.uiState.value
        assertEquals(DeletionState.APPLIED, state.deletionState)
        assertTrue(state.finished)
        assertEquals(listOf(photos[0]), repository.trashed)
        assertTrue(emittedOneShots.contains(ReviewOneShot.NavigateToSummary))
    }

    @Test
    fun `load failure surfaces error`() {
        repository.loadResult = Result.failure(IllegalStateException("boom"))
        grantPermissionAndLoad()
        assertEquals("boom", viewModel.uiState.value.error)
    }

    @Test
    fun `finish review without deletions keeps photos`() {
        grantPermissionAndLoad()
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.LEFT))
        viewModel.onEvent(ReviewEvent.FinishReview)
        val state = viewModel.uiState.value
        assertTrue(state.finished)
        assertTrue(repository.trashed.isEmpty())
        assertFalse(state.deletionsApplied)
    }

    @Test
    fun `restart resets session state`() {
        grantPermissionAndLoad()
        viewModel.onEvent(ReviewEvent.Swipe(SwipeDirection.RIGHT))
        viewModel.onEvent(ReviewEvent.FinishReview)
        viewModel.onEvent(ReviewEvent.Restart)
        val state = viewModel.uiState.value
        assertFalse(state.finished)
        assertEquals(DeletionState.IDLE, state.deletionState)
        assertEquals(0, state.currentIndex)
        assertTrue(state.keptIds.isEmpty())
    }

    private class FakePhotoRepository(
        var loadResult: Result<List<Photo>>,
        private val trashResult: DeletionResult = DeletionResult.Success,
    ) : PhotoRepository {
        var trashed: List<Photo> = emptyList()

        override suspend fun loadPhotos(): Result<List<Photo>> = loadResult

        override suspend fun trashPhotos(photos: List<Photo>): DeletionResult {
            trashed = photos
            return trashResult
        }
    }
}
