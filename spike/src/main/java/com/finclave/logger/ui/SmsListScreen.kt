package com.finclave.logger.ui

import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finclave.logger.data.entity.SmsEntity
import com.finclave.logger.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SmsListScreen(viewModel: MainViewModel) {
    var searchQuery by remember { mutableStateOf("") }
    val smsList by viewModel.smsList.collectAsState()
    val isDumping by viewModel.isDumpingSms.collectAsState()
    val dumpMessage by viewModel.lastDumpMessage.collectAsState()

    val filteredList = remember(smsList, searchQuery) {
        if (searchQuery.isBlank()) smsList
        else {
            val q = searchQuery.lowercase()
            smsList.filter {
                it.sender.lowercase().contains(q) || it.body.lowercase().contains(q)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Inbox Scan Banner / Action Card
        Card(
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Bank SMS Ingestion", fontWeight = FontWeight.Bold, color = DarkTextPrimary, fontSize = 15.sp)
                        Text("Extract past bank debit/credit messages from Inbox", color = DarkTextSecondary, fontSize = 12.sp)
                    }
                    Button(
                        onClick = { viewModel.triggerSmsDump() },
                        enabled = !isDumping,
                        colors = ButtonDefaults.buttonColors(containerColor = GreenPrimary),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        if (isDumping) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = GreenOnPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Download, contentDescription = null, tint = GreenOnPrimary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Scan Inbox", color = GreenOnPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                if (dumpMessage != null) {
                    Text(
                        text = dumpMessage!!,
                        color = AccentBlue,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Search bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search sender (e.g. HDFC, SBI) or body...", color = DarkTextSecondary) },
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

        // Count header
        Text(
            text = "Captured Messages (${filteredList.size})",
            style = MaterialTheme.typography.labelSmall,
            color = DarkTextSecondary
        )

        // List
        if (filteredList.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.SmsFailed, contentDescription = null, tint = DarkTextSecondary, modifier = Modifier.size(48.dp))
                    Text(
                        text = if (searchQuery.isNotEmpty()) "No matching SMS found" else "No bank SMS captured yet. Tap 'Scan Inbox' above.",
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
                    SmsCard(item)
                }
            }
        }
    }
}

@Composable
fun SmsCard(item: SmsEntity) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        color = if (item.sourceType == "LIVE_RECEIVER") GreenContainer else Color(0xFF1E3A8A),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = if (item.sourceType == "LIVE_RECEIVER") "LIVE" else "INBOX",
                            color = if (item.sourceType == "LIVE_RECEIVER") GreenOnContainer else AccentBlue,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = item.sender,
                        fontWeight = FontWeight.Bold,
                        color = DarkTextPrimary,
                        fontSize = 14.sp
                    )
                }
                Text(
                    text = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(item.timestamp)),
                    fontSize = 11.sp,
                    color = DarkTextSecondary
                )
            }

            Text(
                text = item.body,
                color = DarkTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        }
    }
}
