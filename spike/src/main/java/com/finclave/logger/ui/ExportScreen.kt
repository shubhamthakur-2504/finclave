package com.finclave.logger.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.finclave.logger.ui.theme.*
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExportScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val notifCount by viewModel.notificationCount.collectAsState()
    val financialNotifCount by viewModel.financialNotificationCount.collectAsState()
    val smsCount by viewModel.smsCount.collectAsState()
    val healthLogs by viewModel.healthLogs.collectAsState()

    var isExporting by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }

    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Export Ground Truth Corpus", style = MaterialTheme.typography.titleLarge, color = DarkTextPrimary)
        Text(
            "Export all captured notifications, full extras key-value dumps, and SMS messages as a structured JSON file to analyze on your PC or build parser golden-tests.",
            color = DarkTextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp
        )

        // Device Details Card
        Card(
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Target Device Information", fontWeight = FontWeight.Bold, color = DarkTextPrimary, fontSize = 14.sp)
                MetadataRow("Manufacturer", Build.MANUFACTURER.replaceFirstChar { it.uppercase() })
                MetadataRow("Model", Build.MODEL)
                MetadataRow("Android Version", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                MetadataRow("Brand", Build.BRAND)
            }
        }

        // Stats summary
        Card(
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Corpus Summary", fontWeight = FontWeight.Bold, color = DarkTextPrimary, fontSize = 14.sp)
                MetadataRow("Total Notifications", "$notifCount ($financialNotifCount financial)")
                MetadataRow("Total Bank SMS", smsCount.toString())
                MetadataRow("System Health Logs", healthLogs.size.toString())
            }
        }

        // Export Action Button
        Button(
            onClick = {
                if (isExporting) return@Button
                isExporting = true
                scope.launch {
                    try {
                        val jsonContent = viewModel.generateExportJson()
                        val fileName = "finclave_corpus_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.json"
                        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
                        val file = File(exportDir, fileName)
                        file.writeText(jsonContent)

                        val uri: Uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file
                        )

                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/json"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "FinClave Ground Truth Corpus - ${Build.MODEL}")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }

                        context.startActivity(Intent.createChooser(sendIntent, "Export FinClave Corpus"))
                    } catch (e: Exception) {
                        Toast.makeText(context, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
                    } finally {
                        isExporting = false
                    }
                }
            },
            enabled = !isExporting,
            colors = ButtonDefaults.buttonColors(containerColor = GreenPrimary),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            if (isExporting) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = GreenOnPrimary, strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.Share, contentDescription = null, tint = GreenOnPrimary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Share / Export JSON Corpus", color = GreenOnPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }

        // Clear Database Button
        OutlinedButton(
            onClick = { showClearDialog = true },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentRed),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = AccentRed)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Clear All Captured Logs", color = AccentRed, fontWeight = FontWeight.SemiBold)
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear All Captured Data?", color = DarkTextPrimary) },
            text = { Text("This will delete all captured notifications, SMS, and health logs from the local database.", color = DarkTextSecondary) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllLogs()
                        showClearDialog = false
                    }
                ) {
                    Text("Clear", color = AccentRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel", color = DarkTextSecondary)
                }
            },
            containerColor = DarkSurface
        )
    }
}

@Composable
fun MetadataRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = DarkTextSecondary, fontSize = 13.sp)
        Text(value, color = DarkTextPrimary, fontWeight = FontWeight.Medium, fontSize = 13.sp)
    }
}
