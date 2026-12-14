package com.streamlite.browser

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.streamlite.browser.ui.BrowserScreen
import com.streamlite.browser.ui.BrowserViewModel
import com.streamlite.browser.ui.theme.StreamLiteTheme

class MainActivity : ComponentActivity() {

    private val viewModel: BrowserViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialUrl = extractBrowseUrl(intent)

        setContent {
            StreamLiteTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    initialUrl = initialUrl
                )
            }
        }
    }

    private fun extractBrowseUrl(intent: Intent?): String? {
        return if (intent?.action == Intent.ACTION_VIEW) {
            intent.dataString
        } else {
            null
        }
    }
}
