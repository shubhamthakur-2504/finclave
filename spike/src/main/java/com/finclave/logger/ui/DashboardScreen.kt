package com.finclave.logger.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finclave.logger.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DashboardScreen(
    viewModel: MainViewModel,
    onRequestSmsPermissions: () -> Unit
) {
    val context = LocalContext.current
    val isListenerEnabled by viewModel.isListenerEnabled.collectAsState()
    val isBatteryOptimizationIgnored by viewModel.isBatteryOptimizationIgnored.collectAsState()
    val isSmsPermissionGranted by viewModel.isSmsPermissionGranted.collectAsState()

    val notifCount by viewModel.notificationCount.collectAsState()
    val financialNotifCount by viewModel.financialNotificationCount.collectAsState()
    val smsCount by viewModel.smsCount.collectAsState()
    val latestNotif by viewModel.latestNotification.collectAsState()

    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // App Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "FinClave Spike",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "Phase 0 • Ground Truth Logger",
                    style = MaterialTheme.typography.labelSmall,
                    color = AccentBlue
                )
            }
            IconButton(onClick = { viewModel.checkSystemPermissions() }) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh Status", tint = GreenPrimary)
            }
        }

        // Android 15 Restricted Settings Alert (if listener is disabled)
        if (!isListenerEnabled && Build.VERSION.SDK_INT >= 33) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF451A03)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = AccentAmber)
                        Text(
                            text = "Samsung One UI / Android 15 Notice",
                            fontWeight = FontWeight.Bold,
                            color = AccentAmber,
                            fontSize = 14.sp
                        )
                    }
                    Text(
                        text = "If 'FinClave Notification Listener' is greyed out in Notification Access:\n" +
                                "1. Tap 'Open App Info' below.\n" +
                                "2. Tap ⋮ (3-dots) in top right corner.\n" +
                                "3. Tap 'Allow restricted settings'.\n" +
                                "4. Return here and enable Notification Access.",
                        color = Color(0xFFFDE68A),
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    Button(
                        onClick = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                            }
                            context.startActivity(intent)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AccentAmber),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        Text("Open App Info", color = Color.Black, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Permissions & Diagnostics Section
        Text(
            text = "System Diagnostics",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        StatusCard(
            title = "Notification Listener Service",
            subtitle = if (isListenerEnabled) "Active & intercepting notifications" else "Disabled — Tap to grant access",
            isGranted = isListenerEnabled,
            icon = Icons.Default.Notifications,
            actionLabel = if (isListenerEnabled) "Settings" else "Enable Access",
            onAction = {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                context.startActivity(intent)
            }
        )

        StatusCard(
            title = "Battery Optimization Exemption",
            subtitle = if (isBatteryOptimizationIgnored) "Unrestricted (Protected from OEM kill)" else "Optimized — May be killed in background",
            isGranted = isBatteryOptimizationIgnored,
            icon = Icons.Default.BatteryChargingFull,
            actionLabel = if (isBatteryOptimizationIgnored) "Review" else "Unrestrict",
            onAction = {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                } else {
                    Intent(Settings.ACTION_SETTINGS)
                }
                context.startActivity(intent)
            }
        )

        StatusCard(
            title = "SMS Permissions",
            subtitle = if (isSmsPermissionGranted) "READ_SMS & RECEIVE_SMS active" else "Missing SMS permissions",
            isGranted = isSmsPermissionGranted,
            icon = Icons.Default.Message,
            actionLabel = if (isSmsPermissionGranted) "Granted" else "Grant",
            onAction = onRequestSmsPermissions
        )

        // Live Capture Statistics
        Text(
            text = "Capture Metrics",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatCard(
                title = "Notifications",
                primaryValue = notifCount.toString(),
                secondaryValue = "$financialNotifCount Financial / UPI",
                icon = Icons.Default.NotificationsActive,
                accentColor = AccentBlue,
                modifier = Modifier.weight(1f)
            )
            StatCard(
                title = "Captured SMS",
                primaryValue = smsCount.toString(),
                secondaryValue = "Bank / Money alerts",
                icon = Icons.Default.Inbox,
                accentColor = GreenPrimary,
                modifier = Modifier.weight(1f)
            )
        }

        // Quick Actions
        Text(
            text = "Testing & Actions",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { viewModel.sendTestNotification() },
                colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceVariant),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Send, contentDescription = null, tint = AccentBlue, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Send Test UPI", color = DarkTextPrimary, fontSize = 12.sp)
            }
            Button(
                onClick = { viewModel.triggerSmsDump() },
                colors = ButtonDefaults.buttonColors(containerColor = GreenContainer),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Download, contentDescription = null, tint = GreenOnContainer, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Dump Bank SMS", color = GreenOnContainer, fontSize = 12.sp)
            }
        }

        // Latest Event Preview
        if (latestNotif != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = DarkSurface),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Latest Captured Event", style = MaterialTheme.typography.labelSmall, color = DarkTextSecondary)
                    Text(
                        text = latestNotif!!.title ?: "(No Title)",
                        fontWeight = FontWeight.Bold,
                        color = DarkTextPrimary,
                        fontSize = 14.sp
                    )
                    Text(
                        text = latestNotif!!.text ?: latestNotif!!.bigText ?: "(No Content)",
                        color = DarkTextSecondary,
                        fontSize = 13.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = latestNotif!!.packageName,
                            fontSize = 11.sp,
                            color = AccentPurple
                        )
                        Text(
                            text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(latestNotif!!.postTime)),
                            fontSize = 11.sp,
                            color = DarkTextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun StatusCard(
    title: String,
    subtitle: String,
    isGranted: Boolean,
    icon: ImageVector,
    actionLabel: String,
    onAction: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            if (isGranted) GreenContainer else Color(0xFF451A03),
                            shape = RoundedCornerShape(8.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (isGranted) GreenPrimary else AccentAmber,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column {
                    Text(title, fontWeight = FontWeight.SemiBold, color = DarkTextPrimary, fontSize = 14.sp)
                    Text(subtitle, color = DarkTextSecondary, fontSize = 12.sp)
                }
            }
            TextButton(onClick = onAction) {
                Text(
                    actionLabel,
                    color = if (isGranted) GreenPrimary else AccentAmber,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
fun StatCard(
    title: String,
    primaryValue: String,
    secondaryValue: String,
    icon: ImageVector,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, color = DarkTextSecondary, fontSize = 12.sp)
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
            }
            Text(primaryValue, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = DarkTextPrimary)
            Text(secondaryValue, color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        }
    }
}
