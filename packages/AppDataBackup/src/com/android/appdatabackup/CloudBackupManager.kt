/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.appdatabackup

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Base64
import android.util.Log
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import org.json.JSONObject

data class CloudConfig(
    val pcloudHost: String = PCLOUD_HOST_EU,
    val pcloudEmail: String = "",
    val pcloudPassword: String = "",
    val pcloudToken: String = "",
    val pcloudFolder: String = "/CustomOS_Backups",
    val webdavUrl: String = "",
    val webdavUser: String = "",
    val webdavPassword: String = "",
    val safTreeUri: String = "",
    val safTreeLabel: String = "",
) {
    val isPCloudReady: Boolean
        get() = pcloudToken.isNotBlank() || (pcloudEmail.isNotBlank() && pcloudPassword.isNotBlank())

    val isWebDavReady: Boolean
        get() = webdavUrl.startsWith("http://") || webdavUrl.startsWith("https://")

    val isSafReady: Boolean
        get() = safTreeUri.isNotBlank()

    companion object {
        const val PCLOUD_HOST_EU = "eapi.pcloud.com"
        const val PCLOUD_HOST_US = "api.pcloud.com"
    }
}

data class CloudAppTarget(
    val packageName: String,
    val displayName: String,
    val installed: Boolean,
)

object CloudBackupManager {
    private const val TAG = "CloudBackupManager"
    private const val PREFS_NAME = "cloud_backup_prefs"
    private const val FILE_PROVIDER_AUTH = "com.android.appdatabackup.fileprovider"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val BUFFER_SIZE = 64 * 1024

    private val KNOWN_CLOUD_APPS = listOf(
        "com.google.android.apps.docs" to "Google Drive",
        "mega.privacy.android.app" to "MEGA",
        "com.pcloud.pcloud" to "pCloud",
        "com.nextcloud.client" to "Nextcloud",
        "com.dropbox.android" to "Dropbox",
        "com.microsoft.skydrive" to "OneDrive",
    )

    fun loadConfig(context: Context): CloudConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return CloudConfig(
            pcloudHost = prefs.getString("pcloud_host", CloudConfig.PCLOUD_HOST_EU)
                ?: CloudConfig.PCLOUD_HOST_EU,
            pcloudEmail = prefs.getString("pcloud_email", "") ?: "",
            pcloudPassword = prefs.getString("pcloud_password", "") ?: "",
            pcloudToken = prefs.getString("pcloud_token", "") ?: "",
            pcloudFolder = prefs.getString("pcloud_folder", "/CustomOS_Backups")
                ?: "/CustomOS_Backups",
            webdavUrl = prefs.getString("webdav_url", "") ?: "",
            webdavUser = prefs.getString("webdav_user", "") ?: "",
            webdavPassword = prefs.getString("webdav_password", "") ?: "",
            safTreeUri = prefs.getString("saf_tree_uri", "") ?: "",
            safTreeLabel = prefs.getString("saf_tree_label", "") ?: "",
        )
    }

    fun saveConfig(context: Context, config: CloudConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("pcloud_host", config.pcloudHost)
            .putString("pcloud_email", config.pcloudEmail.trim())
            .putString("pcloud_password", config.pcloudPassword)
            .putString("pcloud_token", config.pcloudToken.trim())
            .putString("pcloud_folder", normalizeRemotePath(config.pcloudFolder))
            .putString("webdav_url", config.webdavUrl.trim().trimEnd('/'))
            .putString("webdav_user", config.webdavUser.trim())
            .putString("webdav_password", config.webdavPassword)
            .putString("saf_tree_uri", config.safTreeUri)
            .putString("saf_tree_label", config.safTreeLabel)
            .apply()
    }

    fun detectInstalledCloudApps(context: Context): List<CloudAppTarget> {
        val pm = context.packageManager
        return KNOWN_CLOUD_APPS.map { (pkg, name) ->
            val installed = try {
                pm.getApplicationInfo(pkg, 0).enabled
            } catch (_: Exception) {
                false
            }
            CloudAppTarget(pkg, name, installed)
        }
    }

    fun resolveExportedFile(relativePath: String): File {
        val trimmed = relativePath.trimStart('/')
        return File(Environment.getExternalStorageDirectory(), trimmed)
    }

    fun buildShareIntent(
        context: Context,
        files: List<File>,
        targetPackage: String? = null,
    ): Intent {
        val uris = ArrayList<Uri>(files.size)
        for (file in files) {
            uris.add(FileProvider.getUriForFile(context, FILE_PROVIDER_AUTH, file))
        }
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uris[0])
                putExtra(Intent.EXTRA_SUBJECT, files[0].name)
                clipData = ClipData.newRawUri(files[0].name, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/octet-stream"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                val clip = ClipData.newRawUri(files[0].name, uris[0])
                for (i in 1 until uris.size) {
                    clip.addItem(ClipData.Item(uris[i]))
                }
                clipData = clip
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!targetPackage.isNullOrBlank()) {
            intent.setPackage(targetPackage)
        }
        return intent
    }

    fun uploadToSafTree(
        context: Context,
        treeUri: Uri,
        files: List<File>,
        onProgress: (index: Int, total: Int, name: String, fraction: Float) -> Unit,
    ) {
        val resolver = context.contentResolver
        val parentDoc = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri),
        )
        val total = files.size
        files.forEachIndexed { idx, file ->
            onProgress(idx, total, file.name, idx.toFloat() / total.coerceAtLeast(1))
            // Replace existing file with the same name if present
            findChildDocument(resolver, parentDoc, file.name)?.let { existing ->
                runCatching { DocumentsContract.deleteDocument(resolver, existing) }
            }
            val destUri = DocumentsContract.createDocument(
                resolver,
                parentDoc,
                "application/octet-stream",
                file.name,
            ) ?: throw IOException("Cannot create ${file.name} in cloud folder")

            val fileSize = file.length().coerceAtLeast(1L)
            var copied = 0L
            resolver.openOutputStream(destUri, "w")?.use { out ->
                BufferedInputStream(FileInputStream(file), BUFFER_SIZE).use { input ->
                    val buf = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        copied += n
                        val overall = (idx + (copied.toFloat() / fileSize).coerceIn(0f, 1f)) / total
                        onProgress(idx, total, file.name, overall.coerceIn(0f, 1f))
                    }
                    out.flush()
                }
            } ?: throw IOException("Cannot write ${file.name} to cloud folder")
        }
    }

    fun uploadToWebDav(
        config: CloudConfig,
        files: List<File>,
        onProgress: (index: Int, total: Int, name: String, fraction: Float) -> Unit,
    ) {
        val baseUrl = config.webdavUrl.trim().trimEnd('/')
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw IOException("Invalid WebDAV URL")
        }
        val authHeader = buildBasicAuth(config.webdavUser, config.webdavPassword)
        // Best-effort MKCOL in case target folder doesn't exist yet
        runCatching {
            val conn = (URL("$baseUrl/").openConnection() as HttpURLConnection).apply {
                requestMethod = "MKCOL"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = CONNECT_TIMEOUT_MS
                if (authHeader != null) setRequestProperty("Authorization", authHeader)
            }
            conn.responseCode
            conn.disconnect()
        }

        val total = files.size
        files.forEachIndexed { idx, file ->
            onProgress(idx, total, file.name, idx.toFloat() / total.coerceAtLeast(1))
            val encodedName = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
            val targetUrl = URL("$baseUrl/$encodedName")
            val fileSize = file.length()
            val conn = (targetUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Content-Type", "application/octet-stream")
                if (authHeader != null) setRequestProperty("Authorization", authHeader)
                setFixedLengthStreamingMode(fileSize)
            }
            try {
                var sent = 0L
                conn.outputStream.use { out ->
                    BufferedInputStream(FileInputStream(file), BUFFER_SIZE).use { input ->
                        val buf = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            sent += n
                            val frac = (idx + (sent.toFloat() / fileSize.coerceAtLeast(1L)).coerceIn(0f, 1f)) / total
                            onProgress(idx, total, file.name, frac.coerceIn(0f, 1f))
                        }
                        out.flush()
                    }
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    val err = runCatching { conn.errorStream?.bufferedReader()?.readText()?.take(180) }.getOrNull()
                    throw IOException("WebDAV HTTP $code${if (!err.isNullOrBlank()) ": $err" else ""}")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    fun uploadToPCloud(
        context: Context,
        config: CloudConfig,
        files: List<File>,
        onProgress: (index: Int, total: Int, name: String, fraction: Float) -> Unit,
    ) {
        val host = config.pcloudHost.ifBlank { CloudConfig.PCLOUD_HOST_EU }
        var token = config.pcloudToken.trim()
        if (token.isBlank()) {
            token = authenticatePCloud(host, config.pcloudEmail, config.pcloudPassword)
            saveConfig(context, config.copy(pcloudToken = token))
        }
        val remoteFolder = normalizeRemotePath(config.pcloudFolder)
        try {
            ensurePCloudFolder(host, token, remoteFolder)
        } catch (e: PCloudAuthExpiredException) {
            if (config.pcloudEmail.isBlank() || config.pcloudPassword.isBlank()) throw e
            token = authenticatePCloud(host, config.pcloudEmail, config.pcloudPassword)
            saveConfig(context, config.copy(pcloudToken = token))
            ensurePCloudFolder(host, token, remoteFolder)
        }

        val total = files.size
        files.forEachIndexed { idx, file ->
            onProgress(idx, total, file.name, idx.toFloat() / total.coerceAtLeast(1))
            uploadSingleFilePCloud(host, token, remoteFolder, file) { fileFrac ->
                val overall = (idx + fileFrac.coerceIn(0f, 1f)) / total
                onProgress(idx, total, file.name, overall.coerceIn(0f, 1f))
            }
        }
    }

    private class PCloudAuthExpiredException(msg: String) : IOException(msg)

    private fun authenticatePCloud(host: String, email: String, password: String): String {
        if (email.isBlank() || password.isBlank()) {
            throw IOException("Enter pCloud email and password")
        }
        val encUser = URLEncoder.encode(email.trim(), "UTF-8")
        val encPass = URLEncoder.encode(password, "UTF-8")
        val url = URL("https://$host/userinfo?getauth=1&logout=1&username=$encUser&password=$encPass")
        val json = httpGetJson(url)
        val result = json.optInt("result", -1)
        if (result != 0) {
            throw IOException("pCloud login failed: ${json.optString("error", "code $result")}")
        }
        val auth = json.optString("auth", "")
        if (auth.isBlank()) throw IOException("pCloud did not return an auth token")
        return auth
    }

    private fun ensurePCloudFolder(host: String, token: String, remotePath: String) {
        val segments = remotePath.trim('/').split('/').filter { it.isNotBlank() }
        var current = ""
        for (segment in segments) {
            current = "$current/$segment"
            val encPath = URLEncoder.encode(current, "UTF-8")
            val encAuth = URLEncoder.encode(token, "UTF-8")
            val json = httpGetJson(URL("https://$host/createfolderifnotexists?path=$encPath&auth=$encAuth"))
            val code = json.optInt("result", -1)
            if (code == 1000 || code == 2000) {
                throw PCloudAuthExpiredException("pCloud session expired")
            }
            if (code != 0) {
                throw IOException("pCloud folder error: ${json.optString("error", "code $code")}")
            }
        }
    }

    private fun uploadSingleFilePCloud(
        host: String,
        token: String,
        remoteFolder: String,
        file: File,
        onFileProgress: (Float) -> Unit,
    ) {
        val boundary = "----CustomOSBackup${System.currentTimeMillis()}"
        val encPath = URLEncoder.encode(remoteFolder, "UTF-8")
        val encAuth = URLEncoder.encode(token, "UTF-8")
        val url = URL("https://$host/uploadfile?path=$encPath&nopartial=1&auth=$encAuth")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            doInput = true
            useCaches = false
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setChunkedStreamingMode(BUFFER_SIZE)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            val fileSize = file.length().coerceAtLeast(1L)
            DataOutputStream(conn.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\n")
                out.writeBytes("Content-Type: application/octet-stream\r\n\r\n")
                var sent = 0L
                BufferedInputStream(FileInputStream(file), BUFFER_SIZE).use { input ->
                    val buf = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        sent += n
                        onFileProgress((sent.toFloat() / fileSize).coerceIn(0f, 1f))
                    }
                }
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IOException("pCloud HTTP $code")
            }
            val json = JSONObject(body)
            val result = json.optInt("result", -1)
            if (result != 0) {
                throw IOException("pCloud upload error: ${json.optString("error", "code $result")}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpGetJson(url: URL): JSONObject {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = CONNECT_TIMEOUT_MS
        }
        return try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code")
            JSONObject(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun buildBasicAuth(user: String, pass: String): String? {
        if (user.isBlank() && pass.isBlank()) return null
        val raw = "$user:$pass".toByteArray(StandardCharsets.UTF_8)
        return "Basic " + Base64.encodeToString(raw, Base64.NO_WRAP)
    }

    private fun normalizeRemotePath(path: String): String {
        val cleaned = path.trim().trimEnd('/')
        return when {
            cleaned.isBlank() -> "/CustomOS_Backups"
            cleaned.startsWith("/") -> cleaned
            else -> "/$cleaned"
        }
    }

    private fun findChildDocument(
        resolver: android.content.ContentResolver,
        parentDoc: Uri,
        displayName: String,
    ): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            parentDoc,
            DocumentsContract.getDocumentId(parentDoc),
        )
        return runCatching {
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                ),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    if (displayName == c.getString(1)) {
                        return@use DocumentsContract.buildDocumentUriUsingTree(parentDoc, c.getString(0))
                    }
                }
                null
            }
        }.onFailure { Log.w(TAG, "Error checking child doc $displayName", it) }.getOrNull()
    }
}
