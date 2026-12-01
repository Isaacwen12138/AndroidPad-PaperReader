package com.paperreader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.paperreader.ui.theme.PaperReaderTheme
import com.paperreader.ui.workspace.WorkspaceScreen
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var incomingPdfUri by mutableStateOf<Uri?>(null)
    private var previousCrashLog by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handlePdfIntent(intent)
        previousCrashLog = CrashLogger.consumeLastCrash(this)

        setContent {
            PaperReaderTheme {
                WorkspaceScreen(
                    externalPdfUri = incomingPdfUri,
                    onExternalPdfConsumed = { incomingPdfUri = null }
                )

                val crashText = previousCrashLog
                if (crashText != null) {
                    AlertDialog(
                        onDismissRequest = { previousCrashLog = null },
                        title = { Text("上次闪退诊断日志") },
                        text = {
                            Text(
                                text = crashText.take(3500),
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .heightIn(max = 360.dp)
                                    .verticalScroll(rememberScrollState())
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("PaperReader Crash", crashText))
                                    previousCrashLog = null
                                }
                            ) {
                                Text("复制日志")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { previousCrashLog = null }) {
                                Text("关闭")
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePdfIntent(intent)
    }

    private fun handlePdfIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            incomingPdfUri = intent.data
        }
    }
}
