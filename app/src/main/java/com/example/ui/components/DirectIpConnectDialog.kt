package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.connectivity.DirectIpTransferManager
import kotlinx.coroutines.launch

/**
 * Optional Direct Local IP Transfer dialog ("Connect by IP").
 * Never pre-fills hardcoded IP addresses. Validates private local IPv4, port range,
 * Wi-Fi availability, subnet match, and requires a pairing code before sending.
 */
@Composable
fun DirectIpConnectDialog(
    localIp: String?,
    defaultPort: Int,
    selectedFileCount: Int,
    onProbeReceiver: suspend (ip: String, port: Int) -> DirectIpTransferManager.ProbeResult,
    onDismiss: () -> Unit,
    onConnectAndSend: (ip: String, port: Int, pin: String) -> Boolean,
    onSelectFilesRequested: (() -> Unit)? = null
) {
    var ipText by remember { mutableStateOf("") }
    var portText by remember(defaultPort) { mutableStateOf(defaultPort.toString()) }
    var pinText by remember { mutableStateOf("") }
    var isProbing by remember { mutableStateOf(false) }
    var probeFeedback by remember { mutableStateOf<DirectIpTransferManager.ProbeResult?>(null) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var subnetWarning by remember { mutableStateOf<String?>(null) }
    var connectFocused by remember { mutableStateOf(false) }
    var testFocused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Lan,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = "Connect by IP",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Direct IP / Wi-Fi LAN (Optional)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (localIp != null) {
                                "This device: $localIp • AES-256-GCM encrypted • No Bluetooth fallback"
                            } else {
                                "Wi-Fi disconnected • Connect to your local Wi-Fi network first"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                OutlinedTextField(
                    value = ipText,
                    onValueChange = {
                        ipText = it.filter { ch -> ch.isDigit() || ch == '.' }.take(15)
                        validationError = null
                        subnetWarning = null
                        probeFeedback = null
                    },
                    label = { Text("Receiver Local IP Address") },
                    placeholder = { Text("Shown on Android TV Receiver screen") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_ip_address_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = portText,
                        onValueChange = {
                            portText = it.filter { ch -> ch.isDigit() }.take(5)
                            validationError = null
                            probeFeedback = null
                        },
                        label = { Text("Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(0.45f)
                            .testTag("direct_ip_port_input")
                    )
                    OutlinedTextField(
                        value = pinText,
                        onValueChange = {
                            pinText = it.filter { ch -> ch.isDigit() }.take(6)
                            validationError = null
                        },
                        label = { Text("Pairing Code") },
                        placeholder = { Text("6 digits") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(0.55f)
                            .testTag("direct_ip_pin_input")
                    )
                }

                // Inline Validation Error
                validationError?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("direct_ip_error_text")
                            )
                        }
                    }
                }

                // Wrong-network advisory
                subnetWarning?.let { warning ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = warning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }

                // Reachability Test Result
                probeFeedback?.let { result ->
                    when (result) {
                        is DirectIpTransferManager.ProbeResult.Reachable -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "Verified: ${result.receiverName} (${result.receiverDeviceType.label})" +
                                            if (result.encryptionEnabled) " • AES-256-GCM" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.testTag("direct_ip_probe_success")
                                    )
                                }
                            }
                        }
                        is DirectIpTransferManager.ProbeResult.Failed -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = result.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("direct_ip_probe_error")
                                    )
                                }
                            }
                        }
                    }
                }

                // Test Connection Button (verifies receiver ServerChallenge before sending)
                OutlinedButton(
                    onClick = {
                        validationError = null
                        probeFeedback = null
                        when (
                            val check = DirectIpTransferManager.validateAddressAndPort(
                                ipRaw = ipText,
                                portRaw = portText,
                                localIp = localIp,
                                requireLanConnected = true
                            )
                        ) {
                            is DirectIpTransferManager.ValidationResult.Error -> {
                                validationError = check.message
                            }
                            is DirectIpTransferManager.ValidationResult.Valid -> {
                                subnetWarning = check.subnetWarning
                                isProbing = true
                                scope.launch {
                                    val result = onProbeReceiver(check.ipAddress, check.port)
                                    probeFeedback = result
                                    isProbing = false
                                }
                            }
                        }
                    },
                    enabled = !isProbing,
                    border = BorderStroke(
                        width = if (testFocused) 2.dp else 1.dp,
                        color = if (testFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .onFocusChanged { testFocused = it.isFocused }
                        .testTag("direct_ip_test_button")
                ) {
                    if (isProbing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Checking Receiver…")
                    } else {
                        Text("Test Connection")
                    }
                }

                if (selectedFileCount == 0 && onSelectFilesRequested != null) {
                    Text(
                        text = "No files selected yet. You can test the connection now, then select files to send.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (selectedFileCount == 0 && onSelectFilesRequested != null) {
                        onDismiss()
                        onSelectFilesRequested()
                        return@Button
                    }
                    when (
                        val check = DirectIpTransferManager.validateTarget(
                            ipRaw = ipText,
                            portRaw = portText,
                            pinRaw = pinText,
                            localIp = localIp,
                            requireLanConnected = true
                        )
                    ) {
                        is DirectIpTransferManager.ValidationResult.Error -> {
                            validationError = check.message
                        }
                        is DirectIpTransferManager.ValidationResult.Valid -> {
                            subnetWarning = check.subnetWarning
                            val started = onConnectAndSend(check.ipAddress, check.port, check.pin)
                            if (started) {
                                validationError = null
                            }
                        }
                    }
                },
                border = if (connectFocused) BorderStroke(2.dp, MaterialTheme.colorScheme.onPrimary) else null,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .onFocusChanged { connectFocused = it.isFocused }
                    .testTag("direct_ip_connect_send_button")
            ) {
                Text(if (selectedFileCount > 0) "Connect & Send ($selectedFileCount)" else "Select Files")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("direct_ip_cancel_button")
            ) {
                Text("Cancel")
            }
        }
    )
}
