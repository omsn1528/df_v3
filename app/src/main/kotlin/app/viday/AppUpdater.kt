package app.viday

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val buildDate: String,
    val apkUrl: String,
    val apkSize: Long,
    val apkSha256: String,
    val trackLabel: String,
    val signatureCompatible: Boolean,
    val changelog: List<String>
)

sealed class UpdateCheckState {
    data class Available(val manifest: UpdateManifest, val currentVersionCode: Long) : UpdateCheckState()
    data class UpToDate(val currentVersionName: String, val currentVersionCode: Long) : UpdateCheckState()
    data class Error(val message: String) : UpdateCheckState()
}

/**
 * Lightweight, signature-aware GitHub Release updater for DataFlow.
 * Downloads only the compatible APK directly in-app and launches the Android Package Installer via FileProvider.
 */
object AppUpdater {

    private const val MANIFEST_URL =
        "https://github.com/omsn1528/df_v3/releases/download/latest/latest-update.json"
    private const val RELEASE_TAG_FALLBACK_APK =
        "https://github.com/omsn1528/df_v3/releases/download/latest/DataFlow-latest-signed.apk"

    @Volatile
    var sessionDismissedVersion: Long = -1L

    @Volatile
    var pendingInstallFile: File? = null

    fun currentVersionCode(c: Context): Long {
        return try {
            val pi = c.packageManager.getPackageInfo(c.packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode
            else @Suppress("DEPRECATION") pi.versionCode.toLong()
        } catch (_: Exception) {
            1L
        }
    }

    fun currentVersionName(c: Context): String {
        return try {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "2.3"
        } catch (_: Exception) {
            "2.3"
        }
    }

    fun buildDateLabel(c: Context): String {
        return try {
            c.getString(R.string.build_date).takeIf { it.isNotBlank() } ?: "Current build"
        } catch (_: Exception) {
            "Current build"
        }
    }

    @Suppress("DEPRECATION")
    fun installedCertSha256(c: Context): String {
        return try {
            val pm = c.packageManager
            val bytes: ByteArray? = if (Build.VERSION.SDK_INT >= 28) {
                val pi = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val info = pi.signingInfo
                val sigs = if (info != null) {
                    if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
                } else null
                sigs?.firstOrNull()?.toByteArray()
            } else {
                val pi = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNATURES)
                pi.signatures?.firstOrNull()?.toByteArray()
            }
            if (bytes == null) "" else sha256Hex(bytes)
        } catch (_: Exception) {
            ""
        }
    }

    fun isOnline(c: Context): Boolean {
        return try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    fun checkForUpdate(c: Context): UpdateCheckState {
        if (!isOnline(c)) {
            return UpdateCheckState.Error("No internet connection.")
        }
        return try {
            val jsonText = httpGetString(MANIFEST_URL)
                ?: return UpdateCheckState.Error("No published update manifest found yet.")
            val j = JSONObject(jsonText)
            val remoteCode = j.optLong("versionCode", 0L)
            val remoteName = j.optString("versionName", "2.2").ifBlank { "2.2" }
            val buildDate = j.optString("buildDate", "")
            val signedCert = j.optString("signedCertSha256", "").uppercase()
            val debugCert = j.optString("debugCertSha256", "").uppercase()
            val signedUrl = j.optString("signedApkUrl", RELEASE_TAG_FALLBACK_APK)
            val signedSize = j.optLong("signedApkSize", 0L)
            val signedSha = j.optString("signedApkSha256", "").uppercase()
            val debugUrl = j.optString("debugApkUrl", "")
            val debugSize = j.optLong("debugApkSize", 0L)
            val debugSha = j.optString("debugApkSha256", "").uppercase()

            val myCert = installedCertSha256(c).uppercase()
            val signedReady = signedUrl.isNotBlank() && (signedSize > 0L || signedCert.isNotBlank())
            val useDebugTrack = (myCert.isNotEmpty() && myCert == debugCert && debugUrl.isNotBlank()) ||
                (!signedReady && debugUrl.isNotBlank())
            val matchesSigned = myCert.isNotEmpty() && myCert == signedCert
            val compatible = (useDebugTrack && (myCert == debugCert || myCert.isEmpty())) ||
                matchesSigned || signedCert.isEmpty()

            val chosenUrl = if (useDebugTrack) debugUrl else signedUrl
            val chosenSize = if (useDebugTrack) debugSize else signedSize
            val chosenSha = if (useDebugTrack) debugSha else signedSha
            val trackLabel = when {
                useDebugTrack -> "Compatible Debug APK"
                matchesSigned -> "Signed Release APK"
                else -> "Official Signed Release APK"
            }

            val logList = ArrayList<String>()
            val arr = j.optJSONArray("changelog")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotBlank()) logList.add(item)
                }
            }
            if (logList.isEmpty()) {
                logList.add("• Bug fixes, faster startup & stability improvements")
            }

            val curCode = currentVersionCode(c)
            val curName = currentVersionName(c)
            if (remoteCode > curCode && chosenUrl.isNotBlank()) {
                UpdateCheckState.Available(
                    UpdateManifest(
                        versionCode = remoteCode,
                        versionName = remoteName,
                        buildDate = buildDate,
                        apkUrl = chosenUrl,
                        apkSize = chosenSize,
                        apkSha256 = chosenSha,
                        trackLabel = trackLabel,
                        signatureCompatible = compatible,
                        changelog = logList
                    ),
                    curCode
                )
            } else {
                UpdateCheckState.UpToDate(curName, curCode)
            }
        } catch (e: Exception) {
            UpdateCheckState.Error(e.message ?: "Unable to check updates right now.")
        }
    }

    /**
     * Streams the APK into cache/updates/, verifies PK header + optional SHA-256, and returns the verified File.
     */
    fun downloadApk(
        c: Context,
        manifest: UpdateManifest,
        onProgress: (downloadedBytes: Long, totalBytes: Long, pct: Int) -> Unit
    ): Result<File> {
        var conn: HttpURLConnection? = null
        return try {
            val dir = File(c.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { old ->
                if (old.isFile && old.name.endsWith(".apk")) old.delete()
            }
            val outFile = File(dir, "DataFlow-v${manifest.versionName}-${manifest.versionCode}.apk")
            val tmpFile = File(dir, "download.tmp")
            if (tmpFile.exists()) tmpFile.delete()

            conn = openWithRedirects(manifest.apkUrl)
            val code = conn.responseCode
            if (code !in 200..299) {
                return Result.failure(IllegalStateException("Download failed (HTTP $code)"))
            }
            val contentLen = conn.contentLengthLong.takeIf { it > 0L } ?: manifest.apkSize
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastUiReport = 0L

            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { fos ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastUiReport >= 80L || (contentLen > 0 && downloaded >= contentLen)) {
                            lastUiReport = now
                            val pct = if (contentLen > 0L) ((downloaded * 100L) / contentLen).toInt().coerceIn(0, 100) else 0
                            onProgress(downloaded, contentLen, pct)
                        }
                    }
                    fos.flush()
                }
            }

            if (downloaded < 50_000L) {
                tmpFile.delete()
                return Result.failure(IllegalStateException("Downloaded APK is incomplete ($downloaded B)."))
            }
            // Verify ZIP/APK magic bytes ('PK\x03\x04')
            val magic = ByteArray(4)
            tmpFile.inputStream().use { it.read(magic) }
            if (magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte() ||
                magic[2] != 0x03.toByte() || magic[3] != 0x04.toByte()
            ) {
                tmpFile.delete()
                return Result.failure(IllegalStateException("Downloaded file is not a valid APK archive."))
            }

            if (manifest.apkSha256.isNotBlank()) {
                val actualSha = digest.digest().joinToString("") { "%02X".format(it) }
                if (!actualSha.equals(manifest.apkSha256, ignoreCase = true)) {
                    tmpFile.delete()
                    return Result.failure(IllegalStateException("APK integrity check failed (SHA-256 mismatch)."))
                }
            }

            if (outFile.exists()) outFile.delete()
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(downloaded, downloaded, 100)
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    fun canInstallPackages(c: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 26) c.packageManager.canRequestPackageInstalls() else true
    }

    fun installUnknownAppsIntent(c: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))

    fun launchInstaller(c: Context, apkFile: File): Boolean {
        return try {
            val uri = FileProvider.getUriForFile(c, "${c.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            c.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun openWithRedirects(startUrl: String): HttpURLConnection {
        var url = startUrl
        repeat(6) {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7_000
                readTimeout = 15_000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "DataFlow-Android/2.3")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val next = c.getHeaderField("Location")
                c.disconnect()
                if (next.isNullOrBlank()) throw IllegalStateException("Redirect without location")
                url = URL(URL(url), next).toString()
            } else {
                return c
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun httpGetString(startUrl: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = openWithRedirects(startUrl)
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }
}
