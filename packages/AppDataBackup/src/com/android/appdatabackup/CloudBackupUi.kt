/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.android.appdatabackup

import android.app.appbackup.BackupRecord
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable
fun CloudBackupSheet(
    records: List<BackupRecord>,
    config: CloudConfig,
    onDismiss: () -> Unit,
    onSaveConfig: (CloudConfig) -> Unit,
    onPickSafFolder: () -> Unit,
    onUploadPCloud: () -> Unit,
    onUploadWebDav: () -> Unit,
    onUploadSaf: (Uri) -> Unit,
    onShareToApp: (String?) -> Unit,
) {
    val context = LocalContext.current
    val isEs = remember { Locale.getDefault().language.equals("es", ignoreCase = true) }
    val cloudApps = remember { CloudBackupManager.detectInstalledCloudApps(context) }
    val installedCloudApps = remember(cloudApps) { cloudApps.filter { it.installed } }
    val isUploadMode = records.isNotEmpty()

    var showPCloudSetup by remember { mutableStateOf(!config.isPCloudReady && !isUploadMode) }
    var showWebDavSetup by remember { mutableStateOf(false) }

    var pcloudHost by remember(config) { mutableStateOf(config.pcloudHost) }
    var pcloudEmail by remember(config) { mutableStateOf(config.pcloudEmail) }
    var pcloudPass by remember(config) { mutableStateOf(config.pcloudPassword) }
    var pcloudFolder by remember(config) { mutableStateOf(config.pcloudFolder) }
    var showPCloudPass by remember { mutableStateOf(false) }

    var webdavUrl by remember(config) { mutableStateOf(config.webdavUrl) }
    var webdavUser by remember(config) { mutableStateOf(config.webdavUser) }
    var webdavPass by remember(config) { mutableStateOf(config.webdavPassword) }
    var showWebDavPass by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BackupEmblem(
                    icon = Icons.Rounded.CloudUpload,
                    modifier = Modifier.size(48.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isUploadMode) {
                            if (isEs) "Subir copia a la nube" else "Upload backup to cloud"
                        } else {
                            if (isEs) "Nube y sincronización" else "Cloud & sync"
                        },
                        style = MaterialTheme.typography.headlineSmallEmphasized,
                    )
                    Text(
                        text = when {
                            records.size == 1 -> records[0].label
                            records.size > 1 -> if (isEs) "${records.size} copias seleccionadas" else "${records.size} backups selected"
                            else -> if (isEs) "Google Drive, MEGA, pCloud y WebDAV" else "Google Drive, MEGA, pCloud & WebDAV"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 1. One-tap installed cloud apps (Google Drive, MEGA, pCloud, Dropbox, OneDrive...)
            if (isUploadMode) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = if (isEs) "Enviar a app en la nube" else "Send to cloud app",
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        Text(
                            text = if (isEs) "Envía el archivo .vbak directamente a Google Drive, MEGA, pCloud u otra app instalada."
                            else "Send the .vbak archive directly to Google Drive, MEGA, pCloud, or another installed cloud app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            installedCloudApps.forEach { target ->
                                FilledTonalButton(
                                    onClick = { onShareToApp(target.packageName) },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Icon(Icons.Rounded.CloudUpload, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(target.displayName)
                                }
                            }
                            OutlinedButton(
                                onClick = { onShareToApp(null) },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isEs) "Otras apps…" else "Other apps…")
                            }
                        }
                    }
                }
            }

            // 2. Native pCloud Direct API (EU & US)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            if (config.isPCloudReady) Icons.Rounded.CloudDone else Icons.Rounded.CloudUpload,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(Modifier.weight(1f)) {
                            Text("pCloud (API directa)", style = MaterialTheme.typography.titleMediumEmphasized)
                            Text(
                                text = if (config.isPCloudReady) {
                                    "${config.pcloudEmail.ifBlank { "Token" }} · ${config.pcloudFolder}"
                                } else {
                                    if (isEs) "Subida directa sin app externa (EU / US)" else "Direct HTTPS upload (EU / US)"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { showPCloudSetup = !showPCloudSetup }) {
                            Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isEs) "Configurar" else "Setup")
                        }
                    }

                    if (isUploadMode && config.isPCloudReady) {
                        Button(
                            onClick = onUploadPCloud,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.CloudUpload, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (isEs) "Subir ahora a pCloud" else "Upload to pCloud now")
                        }
                    }

                    AnimatedVisibility(visible = showPCloudSetup) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HorizontalDivider()
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = pcloudHost == CloudConfig.PCLOUD_HOST_EU,
                                    onClick = { pcloudHost = CloudConfig.PCLOUD_HOST_EU },
                                    label = { Text(if (isEs) "Europa (EU)" else "Europe (EU)") },
                                    leadingIcon = if (pcloudHost == CloudConfig.PCLOUD_HOST_EU) {
                                        { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                                    } else null,
                                )
                                FilterChip(
                                    selected = pcloudHost == CloudConfig.PCLOUD_HOST_US,
                                    onClick = { pcloudHost = CloudConfig.PCLOUD_HOST_US },
                                    label = { Text("US") },
                                    leadingIcon = if (pcloudHost == CloudConfig.PCLOUD_HOST_US) {
                                        { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }
                                    } else null,
                                )
                            }
                            OutlinedTextField(
                                value = pcloudEmail,
                                onValueChange = { pcloudEmail = it },
                                label = { Text(if (isEs) "Correo pCloud" else "pCloud email") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = pcloudPass,
                                onValueChange = { pcloudPass = it },
                                label = { Text(if (isEs) "Contraseña pCloud" else "pCloud password") },
                                singleLine = true,
                                visualTransformation = if (showPCloudPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showPCloudPass = !showPCloudPass }) {
                                        Icon(
                                            if (showPCloudPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            null,
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = pcloudFolder,
                                onValueChange = { pcloudFolder = it },
                                label = { Text(if (isEs) "Carpeta remota" else "Remote folder") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FilledTonalButton(
                                onClick = {
                                    onSaveConfig(
                                        config.copy(
                                            pcloudHost = pcloudHost,
                                            pcloudEmail = pcloudEmail,
                                            pcloudPassword = pcloudPass,
                                            pcloudToken = "",
                                            pcloudFolder = pcloudFolder.ifBlank { "/CustomOS_Backups" },
                                        )
                                    )
                                    showPCloudSetup = false
                                },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text(if (isEs) "Guardar cuenta pCloud" else "Save pCloud account")
                            }
                        }
                    }
                }
            }

            // 3. Native WebDAV (pCloud WebDAV, Nextcloud, OwnCloud, Synology, Koofr)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.secondary)
                        Column(Modifier.weight(1f)) {
                            Text("WebDAV (Nextcloud / pCloud / NAS)", style = MaterialTheme.typography.titleMediumEmphasized)
                            Text(
                                text = if (config.isWebDavReady) config.webdavUrl
                                else if (isEs) "Subida HTTPS directa a cualquier servidor WebDAV"
                                else "Direct HTTPS upload to any WebDAV server",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        TextButton(onClick = { showWebDavSetup = !showWebDavSetup }) {
                            Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (isEs) "Configurar" else "Setup")
                        }
                    }

                    if (isUploadMode && config.isWebDavReady) {
                        FilledTonalButton(
                            onClick = onUploadWebDav,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.CloudUpload, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (isEs) "Subir ahora por WebDAV" else "Upload via WebDAV now")
                        }
                    }

                    AnimatedVisibility(visible = showWebDavSetup) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HorizontalDivider()
                            OutlinedTextField(
                                value = webdavUrl,
                                onValueChange = { webdavUrl = it },
                                label = { Text("URL WebDAV") },
                                placeholder = { Text("https://ewebdav.pcloud.com/CustomOS_Backups") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = webdavUser,
                                onValueChange = { webdavUser = it },
                                label = { Text(if (isEs) "Usuario" else "Username") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = webdavPass,
                                onValueChange = { webdavPass = it },
                                label = { Text(if (isEs) "Contraseña / Token" else "Password / App token") },
                                singleLine = true,
                                visualTransformation = if (showWebDavPass) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showWebDavPass = !showWebDavPass }) {
                                        Icon(
                                            if (showWebDavPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                            null,
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            FilledTonalButton(
                                onClick = {
                                    onSaveConfig(
                                        config.copy(
                                            webdavUrl = webdavUrl,
                                            webdavUser = webdavUser,
                                            webdavPassword = webdavPass,
                                        )
                                    )
                                    showWebDavSetup = false
                                },
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text(if (isEs) "Guardar WebDAV" else "Save WebDAV")
                            }
                        }
                    }
                }
            }

            // 4. Persistent Cloud / External Folder via Android SAF (Drive / Nextcloud / MEGA / USB)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.FolderShared, null, tint = MaterialTheme.colorScheme.tertiary)
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (isEs) "Carpeta en la nube (Selector del sistema)" else "Cloud folder (System picker)",
                                style = MaterialTheme.typography.titleMediumEmphasized,
                            )
                            Text(
                                text = if (config.isSafReady) config.safTreeLabel.ifBlank { config.safTreeUri }
                                else if (isEs) "Elige una carpeta de Google Drive, Nextcloud, pCloud o USB"
                                else "Pick a Google Drive, Nextcloud, pCloud, or USB folder",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onPickSafFolder,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                if (config.isSafReady) (if (isEs) "Cambiar carpeta" else "Change folder")
                                else (if (isEs) "Elegir carpeta" else "Choose folder")
                            )
                        }
                        if (isUploadMode && config.isSafReady) {
                            FilledTonalButton(
                                onClick = { onUploadSaf(Uri.parse(config.safTreeUri)) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.CloudUpload, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isEs) "Copiar aquí" else "Sync here")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}
