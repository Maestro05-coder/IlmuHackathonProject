package com.ilmu.photocleaner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ilmu.photocleaner.ui.PhotoCleanerApp
import com.ilmu.photocleaner.ui.theme.PhotoCleanerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PhotoCleanerTheme {
                PhotoCleanerApp()
            }
        }
    }
}
