package com.ilmu.photocleaner.ui

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ilmu.photocleaner.review.ReviewEvent
import com.ilmu.photocleaner.review.ReviewOneShot
import com.ilmu.photocleaner.review.ReviewViewModel
import com.ilmu.photocleaner.scan.ScanForegroundService
import com.ilmu.photocleaner.ui.complete.SessionCompleteScreen
import com.ilmu.photocleaner.ui.home.HomeScreen
import com.ilmu.photocleaner.ui.permission.rememberPhotoPermissionState
import com.ilmu.photocleaner.ui.review.ReviewScreen

/** Navigation routes. */
object Routes {
    const val HOME = "home"
    const val REVIEW = "review"
    const val SUMMARY = "summary"
}

/**
 * App shell: owns the activity-scoped [ReviewViewModel], navigation, the
 * snackbar host, and the system deletion-approval launcher.
 */
@Composable
fun PhotoCleanerApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val viewModel: ReviewViewModel = viewModel(
        factory = ReviewViewModel.factory(context.applicationContext as android.app.Application),
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val permission = rememberPhotoPermissionState()

    // Photo permission drives loading: granted -> query MediaStore.
    LaunchedEffect(permission.granted) {
        viewModel.onEvent(ReviewEvent.PermissionsChanged(permission.granted))
    }

    // With media access granted, ask (Android 13+) for notification access
    // so the scan's background progress notification is visible.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    LaunchedEffect(permission.granted) {
        if (permission.granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Background classification (gallery scan OR album analysis) drives the
    // foreground service: keep the process alive outside the app with a live
    // global-progress notification; tear down when idle. Starts only while
    // the app is visible (an Android 14+ dataSync requirement); stops via
    // stopService, which is safe from the background.
    val classifying = uiState.isScanning || uiState.isAnalyzing
    LaunchedEffect(classifying, uiState.scanProgress) {
        if (classifying) {
            val intent = Intent(ScanForegroundService.ACTION_START)
                .setClass(context, ScanForegroundService::class.java)
                .putExtra(ScanForegroundService.EXTRA_PROGRESS, uiState.scanProgress)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } else {
            context.stopService(Intent().setClass(context, ScanForegroundService::class.java))
        }
    }

    val deletionApprovalLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onEvent(
            ReviewEvent.DeletionApprovalResult(result.resultCode == Activity.RESULT_OK)
        )
    }

    // One-shot events: system dialogs, snackbars, navigation.
    LaunchedEffect(viewModel) {
        viewModel.oneShots.collect { oneShot ->
            when (oneShot) {
                is ReviewOneShot.LaunchDeletionApproval -> deletionApprovalLauncher.launch(
                    IntentSenderRequest.Builder(oneShot.intentSender).build()
                )

                is ReviewOneShot.ShowSnackbar -> {
                    val result = snackbarHostState.showSnackbar(
                        message = oneShot.message,
                        actionLabel = oneShot.actionLabel,
                        duration = SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed && oneShot.action != null) {
                        viewModel.onEvent(oneShot.action)
                    }
                }

                ReviewOneShot.NavigateToReview -> navController.navigate(Routes.REVIEW)

                ReviewOneShot.NavigateToSummary -> navController.navigate(Routes.SUMMARY) {
                    popUpTo(Routes.HOME)
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            // ONE global scan bar, visible on every screen, driven by the
            // shared cache ÷ whole-gallery total — never resets on
            // navigation. Shows while any background classification runs.
            val classifying = uiState.isScanning || uiState.isAnalyzing
            if (classifying) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Scanning your gallery… ${uiState.scanProgress}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    LinearProgressIndicator(
                        progress = { uiState.scanProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            NavHost(
                navController = navController,
                startDestination = Routes.HOME,
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        state = uiState,
                        permission = permission,
                        onEvent = viewModel::onEvent,
                    )
                }
            composable(Routes.REVIEW) {
                ReviewScreen(
                    state = uiState,
                    onEvent = viewModel::onEvent,
                    onExit = { navController.popBackStack() },
                    snackbarHostState = snackbarHostState,
                )
            }
            composable(Routes.SUMMARY) {
                SessionCompleteScreen(
                    state = uiState,
                    onDone = {
                        viewModel.onEvent(ReviewEvent.Restart)
                        navController.popBackStack(Routes.HOME, inclusive = false)
                    },
                )
            }
            }
        }
    }
}
