package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.model.DeviceCapabilities
import com.example.ui.components.JaasTopBar
import com.example.ui.components.StatusPill
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun AboutScreen(
    capabilities: DeviceCapabilities,
    onNavigateBack: () -> Unit
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "About JAAS SHARE",
                subtitle = "Privacy-First Offline Local Sharing",
                onNavigateBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_jaas_share_emblem),
                                contentDescription = "JAAS SHARE Emblem",
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(RoundedCornerShape(16.dp))
                            )
                            Text(
                                text = "JAAS SHARE",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Version ${BuildConfig.VERSION_NAME} • Offline Native Android & TV",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Direct device-to-device file transfer between Android phones and Android TVs using low-level TCP & RFCOMM sockets.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Privacy & Ad-Free Commitments
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Privacy & Independence",
                                style = MaterialTheme.typography.titleMedium
                            )
                            CommitmentRow(
                                icon = Icons.Default.Block,
                                title = "100% Advertisement-Free",
                                subtitle = "Zero AdMob, zero ad SDKs, zero tracking, zero subscriptions, and free to use."
                            )
                            CommitmentRow(
                                icon = Icons.Default.CloudOff,
                                title = "Offline-First Architecture",
                                subtitle = "No internet required, no cloud uploads, no accounts, and no mandatory servers."
                            )
                            CommitmentRow(
                                icon = Icons.Default.Lock,
                                title = "Authenticated & Encrypted Transfers",
                                subtitle = "HMAC-SHA256 pairing PIN verification, mandatory receiver approval, and AES-256-GCM 64 KB chunk streaming."
                            )
                            CommitmentRow(
                                icon = Icons.Default.VerifiedUser,
                                title = "Integrity Guaranteed",
                                subtitle = "Every file is streamed directly to disk and SHA-256 verified before saving; incomplete files are discarded."
                            )
                        }
                    }
                }

                // Real Hardware Capability Report
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Detected Device Capabilities",
                                style = MaterialTheme.typography.titleMedium
                            )
                            CapabilityRow("Form Factor", if (capabilities.isAndroidTv) "Android TV" else "Android Mobile", true)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            CapabilityRow("Same Wi-Fi / LAN Sockets", if (capabilities.hasWifi) "Supported" else "Unavailable", capabilities.hasWifi)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            CapabilityRow("Wi-Fi Direct (P2P)", if (capabilities.hasWifiDirect) "Supported" else "Not Supported", capabilities.hasWifiDirect)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            CapabilityRow("Local Offline Hotspot", if (capabilities.supportsLocalOnlyHotspot) "Supported" else "Unavailable", capabilities.supportsLocalOnlyHotspot)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            CapabilityRow("Bluetooth RFCOMM Fallback", if (capabilities.hasBluetooth) "Supported" else "Not Supported", capabilities.hasBluetooth)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            CapabilityRow("Offline QR Camera Scanner", if (capabilities.hasCamera) "Supported" else "No Camera (Use PIN/IP)", capabilities.hasCamera)
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun CommitmentRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.secondary,
            modifier = Modifier.size(22.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CapabilityRow(label: String, status: String, available: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        StatusPill(
            text = status,
            color = if (available) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
