package com.finclave.logger.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finclave.logger.data.entity.NotificationEntity
import com.finclave.logger.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NotificationListScreen(viewModel: MainViewModel) {
    var selectedFilter by remember { mutableStateOf(0) } // 0: Financial, 1: All
    var searchQuery by remember { mutableStateOf("") }

    val allNotifs by viewModel.notifications.collectAsState()
    val financialNotifs by viewModel.financialNotifications.collectAsState()

    val sourceList = if (selectedFilter == 0) financialNotifs else allNotifs
    val filteredList = remember(sourceList, searchQuery) {
        if (searchQuery.isBlank()) sourceList
        else {
            val q = searchQuery.lowercase()
            sourceList.filter {
                (it.title?.lowercase()?.contains(q) == true) ||
                        (it.text?.lowercase()?.contains(q) == true) ||
                        (it.bigText?.lowercase()?.contains(q) == true) ||
                        (it.packageName.lowercase().contains(q)) ||
                        (it.detectedApp?.lowercase()?.contains(q) == true)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Search bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search notifications, payees, apps...", color = DarkTextSecondary) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = DarkTextSecondary) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear", tint = DarkTextSecondary)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = GreenPrimary,
                unfocusedBorderColor = DarkSurfaceVariant,
                focusedContainerColor = DarkSurface,
                unfocusedContainerColor = DarkSurface,
                focusedTextColor = DarkTextPrimary,
                unfocusedTextColor = DarkTextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        // Filter chips
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedFilter == 0,
                onClick = { selectedFilter = 0 },
                label = { Text("Financial / UPI (${financialNotifs.size})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = GreenContainer,
                    selectedLabelColor = GreenOnContainer
                )
            )
            FilterChip(
                selected = selectedFilter == 1,
                onClick = { selectedFilter = 1 },
                label = { Text("All (${allNotifs.size})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = DarkSurfaceVariant,
                    selectedLabelColor = DarkTextPrimary
                )
            )
        }

        // List
        if (filteredList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.NotificationsOff, contentDescription = null, tint = DarkTextSecondary, modifier = Modifier.size(48.dp))
                    Text(
                        text = if (searchQuery.isNotEmpty()) "No matching notifications found" else "No notifications captured yet",
                        color = DarkTextSecondary,
                        fontSize = 14.sp
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(filteredList, key = { it.id }) { item ->
                    NotificationCard(item)
                }
            }
        }
    }
}

@Composable
fun NotificationCard(item: NotificationEntity) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (item.detectedApp != null) {
                        Surface(
                            color = GreenContainer,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = item.detectedApp,
                                color = GreenOnContainer,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    } else if (item.isFinancial) {
                        Surface(
                            color = Color(0xFF1E3A8A),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = "Financial Keyword",
                                color = AccentBlue,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = item.packageName.substringAfterLast('.'),
                        fontSize = 11.sp,
                        color = DarkTextSecondary
                    )
                }
                Text(
                    text = SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(item.postTime)),
                    fontSize = 11.sp,
                    color = DarkTextSecondary
                )
            }

            Text(
                text = item.title ?: "(No Title)",
                fontWeight = FontWeight.Bold,
                color = DarkTextPrimary,
                fontSize = 15.sp
            )

            val displayBody = item.bigText ?: item.text ?: "(No Body Text)"
            Text(
                text = displayBody,
                color = DarkTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.packageName,
                    fontSize = 10.sp,
                    color = Color(0xFF64748B)
                )
                Text(
                    text = if (expanded) "Hide Extras ▲" else "View Extras JSON ▼",
                    fontSize = 11.sp,
                    color = AccentBlue,
                    fontWeight = FontWeight.SemiBold
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .background(Color(0xFF0B0F17), shape = RoundedCornerShape(8.dp))
                        .padding(10.dp)
                ) {
                    Text("Notification Extras Dump:", color = AccentAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = item.extrasJson,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = Color(0xFFCBD5E1),
                        lineHeight = 14.sp
                    )
                }
            }
        }
    }
}
