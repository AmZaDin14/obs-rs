package id.my.amzadin14.obs.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import id.my.amzadin14.obs.data.Host
import id.my.amzadin14.obs.ui.theme.LocalBroadcastColors
import id.my.amzadin14.obs.ui.theme.ObsControlTheme
import uniffi.obs_core.ConnectionStatus
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedHostsSheet(
    hosts: List<Host>,
    activeHostId: String?,
    status: ConnectionStatus,
    onDismiss: () -> Unit,
    onSelectHost: (Host) -> Unit,
    onEditHost: (Host) -> Unit,
    onDeleteHost: (Host) -> Unit,
    onAddHost: () -> Unit,
    onScanQr: () -> Unit,
    onDisconnect: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SavedHostsSheetContent(
            hosts = hosts,
            activeHostId = activeHostId,
            status = status,
            onSelectHost = onSelectHost,
            onEditHost = onEditHost,
            onDeleteHost = onDeleteHost,
            onAddHost = onAddHost,
            onScanQr = onScanQr,
            onDisconnect = onDisconnect,
        )
    }
}

@Composable
fun SavedHostsSheetContent(
    hosts: List<Host>,
    activeHostId: String?,
    status: ConnectionStatus,
    onSelectHost: (Host) -> Unit,
    onEditHost: (Host) -> Unit,
    onDeleteHost: (Host) -> Unit,
    onAddHost: () -> Unit,
    onScanQr: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isActiveSession = status == ConnectionStatus.CONNECTED ||
        status == ConnectionStatus.CONNECTING ||
        status == ConnectionStatus.RECONNECTING

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Saved Hosts",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            if (isActiveSession) {
                TextButton(onClick = onDisconnect) {
                    Text("Disconnect")
                }
            }
        }

        if (hosts.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LinkOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = "No Saved Hosts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Scan OBS Studio's QR code or add a Host manually to get started.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(hosts, key = { it.id }) { host ->
                    val isActive = host.id == activeHostId && isActiveSession
                    SavedHostRow(
                        host = host,
                        isActive = isActive,
                        status = if (isActive) status else null,
                        onSelect = { onSelectHost(host) },
                        onEdit = { onEditHost(host) },
                        onDelete = { onDeleteHost(host) },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onScanQr,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Scan QR")
            }
            OutlinedButton(
                onClick = onAddHost,
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Add Host")
            }
        }
    }
}

@Composable
private fun SavedHostRow(
    host: Host,
    isActive: Boolean,
    status: ConnectionStatus?,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val broadcast = LocalBroadcastColors.current
    val border = if (isActive) {
        BorderStroke(2.dp, broadcast.connectedGreen)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Card(
        onClick = onSelect,
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) {
                MaterialTheme.colorScheme.surfaceContainerHighest
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        ),
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = host.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isActive && status != null) {
                        val badgeColor = when (status) {
                            ConnectionStatus.CONNECTED -> broadcast.connectedGreen
                            else -> broadcast.warningAmber
                        }
                        val badgeTextColor = when (status) {
                            ConnectionStatus.CONNECTED -> broadcast.onConnectedGreen
                            else -> broadcast.onWarningAmber
                        }
                        val badgeText = when (status) {
                            ConnectionStatus.CONNECTED -> "ACTIVE"
                            ConnectionStatus.CONNECTING -> "CONNECTING"
                            ConnectionStatus.RECONNECTING -> "RECONNECTING"
                            else -> ""
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = badgeColor,
                            contentColor = badgeTextColor,
                        ) {
                            Text(
                                text = badgeText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Text(
                    text = buildString {
                        append("ws://${host.address}:${host.port}")
                        if (host.autoConnect) append(" · Auto-connect")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onEdit,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Edit ${host.name}",
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete ${host.name}",
                )
            }
        }
    }
}

@Composable
fun HostFormDialog(
    initialHost: Host?,
    showValidationOnStart: Boolean = false,
    onDismiss: () -> Unit,
    onSaveAndConnect: (Host) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            HostFormContent(
                initialHost = initialHost,
                showValidationOnStart = showValidationOnStart,
                onDismiss = onDismiss,
                onSaveAndConnect = onSaveAndConnect,
            )
        },
        confirmButton = {},
    )
}

@Composable
fun HostFormContent(
    initialHost: Host?,
    showValidationOnStart: Boolean = false,
    onDismiss: () -> Unit,
    onSaveAndConnect: (Host) -> Unit,
    modifier: Modifier = Modifier,
) {
    var name by rememberSaveable { mutableStateOf(initialHost?.name ?: "") }
    var address by rememberSaveable { mutableStateOf(initialHost?.address ?: "") }
    var portText by rememberSaveable { mutableStateOf((initialHost?.port ?: 4455).toString()) }
    var password by rememberSaveable { mutableStateOf(initialHost?.password ?: "") }
    var autoConnect by rememberSaveable { mutableStateOf(initialHost?.autoConnect ?: false) }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var attemptedSubmit by rememberSaveable { mutableStateOf(showValidationOnStart) }

    val trimmedAddress = address.trim()
    val parsedPort = portText.trim().toIntOrNull()
    val addressError = if ((attemptedSubmit || address.isNotEmpty()) && trimmedAddress.isBlank()) {
        "Host address is required"
    } else {
        null
    }
    val portError = if ((attemptedSubmit || portText.isNotEmpty()) && (parsedPort == null || parsedPort !in 1..65535)) {
        "Port must be between 1 and 65535"
    } else {
        null
    }
    val isValid = trimmedAddress.isNotBlank() && parsedPort != null && parsedPort in 1..65535

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = if (initialHost == null) "Add Host" else "Edit Host",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Display name") },
            placeholder = { Text("e.g. Desktop LAN") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Host IP or hostname") },
            placeholder = { Text("192.168.1.50") },
            singleLine = true,
            isError = addressError != null,
            supportingText = addressError?.let { msg -> { Text(msg) } },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = portText,
            onValueChange = { portText = it },
            label = { Text("Port") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = portError != null,
            supportingText = portError?.let { msg -> { Text(msg) } },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password (optional)") },
            singleLine = true,
            visualTransformation = if (showPassword) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        imageVector = if (showPassword) {
                            Icons.Rounded.VisibilityOff
                        } else {
                            Icons.Rounded.Visibility
                        },
                        contentDescription = if (showPassword) "Hide password" else "Show password",
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = "Auto-connect on launch" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Auto-connect on launch",
                style = MaterialTheme.typography.bodyMedium,
            )
            Switch(
                checked = autoConnect,
                onCheckedChange = { autoConnect = it },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = {
                    attemptedSubmit = true
                    if (isValid && parsedPort != null) {
                        onSaveAndConnect(
                            Host(
                                id = initialHost?.id ?: UUID.randomUUID().toString(),
                                name = name.trim().ifBlank { trimmedAddress },
                                address = trimmedAddress,
                                port = parsedPort,
                                password = password.ifEmpty { null },
                                autoConnect = autoConnect,
                            )
                        )
                    }
                },
            ) {
                Text("Save & Connect")
            }
        }
    }
}

private val previewSavedHosts = listOf(
    Host(
        id = "lan",
        name = "Desktop LAN",
        address = "192.168.1.50",
        port = 4455,
        password = "secret",
        autoConnect = true,
    ),
    Host(
        id = "vpn",
        name = "WireGuard Backup",
        address = "10.8.0.2",
        port = 4455,
        password = null,
        autoConnect = false,
    ),
)

@Preview(name = "Saved Hosts Empty Light", showBackground = true)
@Preview(name = "Saved Hosts Empty Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SavedHostsSheetEmptyPreview() {
    ObsControlTheme(dynamicColor = false) {
        Surface {
            SavedHostsSheetContent(
                hosts = emptyList(),
                activeHostId = null,
                status = ConnectionStatus.DISCONNECTED,
                onSelectHost = {},
                onEditHost = {},
                onDeleteHost = {},
                onAddHost = {},
                onScanQr = {},
                onDisconnect = {},
            )
        }
    }
}

@Preview(name = "Saved Hosts Populated Light", showBackground = true)
@Preview(name = "Saved Hosts Populated Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SavedHostsSheetPopulatedPreview() {
    ObsControlTheme(dynamicColor = false) {
        Surface {
            SavedHostsSheetContent(
                hosts = previewSavedHosts,
                activeHostId = "lan",
                status = ConnectionStatus.CONNECTED,
                onSelectHost = {},
                onEditHost = {},
                onDeleteHost = {},
                onAddHost = {},
                onScanQr = {},
                onDisconnect = {},
            )
        }
    }
}

@Preview(name = "Host Form Validation Light", showBackground = true)
@Preview(name = "Host Form Validation Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HostFormValidationPreview() {
    ObsControlTheme(dynamicColor = false) {
        Surface {
            HostFormContent(
                initialHost = Host(
                    id = "draft",
                    name = "Venue Laptop",
                    address = "",
                    port = 99999,
                    password = "",
                    autoConnect = true,
                ),
                showValidationOnStart = true,
                onDismiss = {},
                onSaveAndConnect = {},
                modifier = Modifier.padding(20.dp),
            )
        }
    }
}
