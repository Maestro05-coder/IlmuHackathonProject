package com.ilmu.photocleaner.ui.permission

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** Permission gate state consumed by the Home screen. */
class PhotoPermissionState(
    val granted: Boolean,
    val permanentlyDenied: Boolean,
    val request: () -> Unit,
)

/**
 * Single permission flow for the whole app: Android 13+ uses
 * READ_MEDIA_IMAGES, older versions fall back to READ_EXTERNAL_STORAGE.
 */
@Composable
fun rememberPhotoPermissionState(): PhotoPermissionState {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasImagePermission(context)) }
    var permanentlyDenied by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        granted = grants.values.all { it }
        if (!granted) {
            val activity = context as? Activity
            permanentlyDenied =
                activity?.shouldShowRequestPermissionRationale(requiredImagePermissions().first()) == false
        }
    }

    return PhotoPermissionState(
        granted = granted,
        permanentlyDenied = permanentlyDenied,
        request = { launcher.launch(requiredImagePermissions()) },
    )
}

internal fun requiredImagePermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

internal fun hasImagePermission(context: Context): Boolean =
    requiredImagePermissions().all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
