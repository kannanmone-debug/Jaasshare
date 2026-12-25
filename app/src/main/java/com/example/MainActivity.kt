package com.example

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.transfer.TransferForegroundService
import com.example.ui.JaasShareApp
import com.example.viewmodel.JaasShareViewModel

class MainActivity : ComponentActivity() {

    private val shareViewModel: JaasShareViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        if (savedInstanceState == null) {
            handleLaunchIntent(intent)
        }
        setContent {
            JaasShareApp(viewModel = shareViewModel)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(TransferForegroundService.EXTRA_OPEN_TRANSFER_PROGRESS, false) == true) {
            intent.removeExtra(TransferForegroundService.EXTRA_OPEN_TRANSFER_PROGRESS)
            shareViewModel.requestNavigateToTransferProgress()
        }
        val extracted = extractSharedUris(intent)
        if (extracted.isNotEmpty()) {
            extracted.forEach { uri ->
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            shareViewModel.ingestSharedUris(extracted)
        }
    }

    companion object {
        fun extractSharedUris(intent: Intent?): List<Uri> {
            if (intent == null) return emptyList()
            val action = intent.action
            if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
                return emptyList()
            }
            val collected = LinkedHashSet<Uri>()

            when (action) {
                Intent.ACTION_SEND -> {
                    val singleUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM)
                    }
                    if (singleUri != null && isAllowedSharedUri(singleUri)) {
                        collected.add(singleUri)
                    }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val multiUris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                    }
                    multiUris?.forEach { uri ->
                        if (isAllowedSharedUri(uri)) {
                            collected.add(uri)
                        }
                    }
                }
            }

            // Also extract URIs attached via ClipData (standard Android Sharesheet permission transport)
            val clipData = intent.clipData
            if (clipData != null) {
                for (i in 0 until clipData.itemCount) {
                    val itemUri = clipData.getItemAt(i)?.uri
                    if (itemUri != null && isAllowedSharedUri(itemUri)) {
                        collected.add(itemUri)
                    }
                }
            }

            return collected.toList()
        }

        private fun isAllowedSharedUri(uri: Uri): Boolean {
            val scheme = uri.scheme?.lowercase() ?: return false
            return scheme == "content" || scheme == "file"
        }
    }
}
