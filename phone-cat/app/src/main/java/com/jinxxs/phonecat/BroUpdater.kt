package com.jinxxs.phonecat

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update: check GitHub, download the APK, hand it to
 * Android's installer with ONE tap on the Update button.
 *
 * Honest limits (shown in the UI too):
 * - Android never installs silently for a sideloaded app.
 *   The system installer always asks the user to confirm,
 *   and Android may first ask to allow "install unknown
 *   apps" for Bro. That confirmation is the user's, always.
 * - Key, name, memory and settings survive because the
 *   package id (com.jinxxs.phonecat) is unchanged and the
 *   new APK installs OVER the old one. Never uninstall
 *   first — uninstalling deletes the key and settings.
 * - The new APK must be signed with the same key as the
 *   installed one, or Android refuses the update.
 *
 * Update source: BOTH are read and the newer one wins —
 * 1. Latest GitHub Release of mustaph333/ai-bot — the
 *    first .apk asset (prefer one named bro*.apk). Tag
 *    carries the version, e.g. bro-2026.12.22.10; release
 *    notes carry "versionCode: 52". The build workflow
 *    publishes this release (asset bro.apk) on every
 *    successful build, so releases/latest/download/bro.apk
 *    is a public, no-login download.
 * 2. phone-cat/version.json in the same repo:
 *    {"versionName":"2026.12.22.10","versionCode":52,
 *     "apkUrl":"https://github.com/.../bro.apk"}
 * Actions artifacts are NOT an update source: GitHub
 * requires a login/token for artifact downloads, so an
 * artifact-only build can never update in-app. That was
 * the old bare "Download failed (HTTP 404)": version.json
 * already named the new version, but no Release existed
 * yet, so its apkUrl 404'd. Now the APK link is checked
 * before any download is offered, and a missing release
 * is explained in plain words with the manual route.
 * If neither source answers, the UI says so — no fake
 * "up to date".
 */
object BroUpdater {

    private const val RELEASE_API =
        "https://api.github.com/repos/mustaph333/ai-bot/releases/latest"
    private const val VERSION_JSON =
        "https://raw.githubusercontent.com/mustaph333/ai-bot" +
            "/main/phone-cat/version.json"
    private const val LATEST_APK =
        "https://github.com/mustaph333/ai-bot/releases" +
            "/latest/download/bro.apk"

    data class UpdateInfo(
        val versionName: String,
        val versionCode: Long,
        val apkUrl: String
    )

    sealed class CheckResult {
        data class Newer(val info: UpdateInfo) : CheckResult()
        data class UpToDate(val latest: String) : CheckResult()
        data class Failed(val why: String) : CheckResult()
    }

    fun currentVersionName(ctx: Context): String = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            .versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    @Suppress("DEPRECATION")
    fun currentVersionCode(ctx: Context): Long = try {
        val info = ctx.packageManager
            .getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else info.versionCode.toLong()
    } catch (_: Exception) {
        0L
    }

    /** Compare dotted numeric versions: >0 if a is newer. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.').map { it.filter(Char::isDigit)
            .toLongOrNull() ?: 0L }
        val pb = b.split('.').map { it.filter(Char::isDigit)
            .toLongOrNull() ?: 0L }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0L } -
                pb.getOrElse(i) { 0L })
            if (d != 0L) return if (d > 0) 1 else -1
        }
        return 0
    }

    private fun extractVersion(text: String): String? =
        Regex("""\d+(?:\.\d+)+""").find(text)?.value

    private fun get(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept",
            "application/vnd.github+json")
        conn.setRequestProperty("User-Agent", "Bro-Android")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }
            return conn.inputStream.bufferedReader()
                .use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun fromRelease(): UpdateInfo? {
        val root = JSONObject(get(RELEASE_API))
        val tag = root.optString("tag_name")
        val version = extractVersion(tag)
            ?: extractVersion(root.optString("name"))
            ?: return null
        val body = root.optString("body")
        val code = Regex("""versionCode[:\s]+(\d+)""")
            .find(body)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val assets = root.optJSONArray("assets") ?: return null
        var fallback: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name").lowercase()
            val url = asset.optString("browser_download_url")
            if (!name.endsWith(".apk") || url.isBlank()) continue
            if (name.startsWith("bro")) {
                return UpdateInfo(version, code, url)
            }
            if (fallback == null) fallback = url
        }
        return fallback?.let { UpdateInfo(version, code, it) }
    }

    private fun fromVersionJson(): UpdateInfo? {
        val root = JSONObject(get(VERSION_JSON))
        val version = extractVersion(
            root.optString("versionName")) ?: return null
        val url = root.optString("apkUrl")
            .ifBlank { LATEST_APK }
        return UpdateInfo(
            version, root.optLong("versionCode", 0L), url)
    }

    /** True when the APK link really answers (HEAD, then
     *  a 1-byte ranged GET for hosts that refuse HEAD).
     *  Stops the old trap: offering a download whose
     *  release asset does not exist yet (HTTP 404). */
    private fun reachable(url: String): Boolean {
        for (method in listOf("HEAD", "GET")) {
            try {
                val conn = URL(url).openConnection()
                    as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                conn.instanceFollowRedirects = true
                conn.requestMethod = method
                conn.setRequestProperty("User-Agent",
                    "Bro-Android")
                if (method == "GET") {
                    conn.setRequestProperty("Range",
                        "bytes=0-0")
                }
                try {
                    if (conn.responseCode in 200..299) {
                        return true
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                // Try the next method, then report false.
            }
        }
        return false
    }

    /** Blocking network call — run off the main thread. */
    /** Claude Updater: automatic checks at most daily,
     *  silent unless there is news. Manual tap always runs. */
    fun autoCheckDue(ctx: Context): Boolean =
        System.currentTimeMillis() -
            Prefs.lastUpdateCheckAt(ctx) >= 86_400_000L

    fun check(ctx: Context): CheckResult {
        Prefs.setLastUpdateCheckAt(ctx, System.currentTimeMillis())
        val errors = mutableListOf<String>()
        val fromRel = try {
            fromRelease()
        } catch (e: Exception) {
            // 404 here simply means: no Release published yet.
            errors += "release: ${e.message ?: "no answer"}"
            null
        }
        val fromJson = try {
            fromVersionJson()
        } catch (e: Exception) {
            errors += "version file: ${e.message ?: "no answer"}"
            null
        }
        // Newer of the two wins, so a lagging release can
        // never hide a newer version.json (or the reverse).
        val info = listOfNotNull(fromRel, fromJson)
            .maxWithOrNull { a, b ->
                val byName = compareVersions(
                    a.versionName, b.versionName)
                if (byName != 0) byName
                else a.versionCode.compareTo(b.versionCode)
            } ?: return CheckResult.Failed(
            "Could not check GitHub (${errors.joinToString("; ")}). " +
                "No update was downloaded. Check internet and " +
                "tap Update again.")
        val newerByName = compareVersions(
            info.versionName, currentVersionName(ctx)) > 0
        val newerByCode = info.versionCode > 0 &&
            info.versionCode > currentVersionCode(ctx)
        if (!newerByName && !newerByCode) {
            return CheckResult.UpToDate(info.versionName)
        }
        if (!reachable(info.apkUrl)) {
            return CheckResult.Failed(
                "Bro ${info.versionName} exists, but its " +
                    "download is not published yet (no GitHub " +
                    "Release bro.apk — that was the old " +
                    "HTTP 404). Nothing was downloaded; this " +
                    "version keeps working. Try Update again " +
                    "after the release is published, or " +
                    "install manually: GitHub repo " +
                    "mustaph333/ai-bot → Actions → latest " +
                    "green build → Artifacts → " +
                    "xs-phone-cat-apk → install over this " +
                    "Bro (never uninstall first).")
        }
        return CheckResult.Newer(info)
    }

    /**
     * Download the APK into cache/updates and verify it is
     * really a newer Bro (same package id, higher version
     * code) before the installer ever sees it.
     * Blocking — run off the main thread.
     */
    fun download(
        ctx: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit
    ): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "bro-${info.versionName}.apk")
        val tmp = File(dir, "bro-update.part")
        tmp.delete()
        val conn = URL(info.apkUrl).openConnection()
            as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Bro-Android")
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException(
                    if (code == 404) {
                        "Bro ${info.versionName} download is " +
                            "not published yet (no GitHub " +
                            "Release bro.apk, HTTP 404). " +
                            "Try Update again after the " +
                            "release is published, or install " +
                            "manually from GitHub Actions → " +
                            "latest green build → Artifacts → " +
                            "xs-phone-cat-apk, over this Bro."
                    } else {
                        "Download failed (HTTP $code)."
                    })
            }
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                tmp.outputStream().use { sink ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        sink.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (tmp.length() < 100_000) {
            tmp.delete()
            throw IllegalStateException(
                "Downloaded file is too small to be Bro. " +
                    "Nothing was installed.")
        }
        @Suppress("DEPRECATION")
        val archive = ctx.packageManager
            .getPackageArchiveInfo(tmp.absolutePath, 0)
        @Suppress("DEPRECATION")
        val archiveCode = archive?.let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode
            else it.versionCode.toLong()
        } ?: 0L
        if (archive == null ||
            archive.packageName != ctx.packageName ||
            archiveCode <= currentVersionCode(ctx)
        ) {
            tmp.delete()
            throw IllegalStateException(
                "Downloaded APK is not a newer Bro " +
                    "(package/version check failed). " +
                    "Nothing was installed.")
        }
        out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return out
    }

    /** True when Android lets Bro hand APKs to the installer. */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 ||
            ctx.packageManager.canRequestPackageInstalls()

    /** Settings screen: allow Bro to install updates. */
    fun unknownSourcesIntent(ctx: Context): Intent =
        Intent(
            android.provider.Settings
                .ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${ctx.packageName}")
        )

    /** System installer for the downloaded APK. Android
     *  shows its own confirm screen — never silent. */
    fun installIntent(ctx: Context, apk: File): Intent {
        // Served by BroFileProvider (cache/updates only),
        // so no extra library is needed for the install.
        val uri = Uri.Builder()
            .scheme("content")
            .authority("${ctx.packageName}.fileprovider")
            .appendPath(apk.name)
            .build()
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri,
                "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Claude Updater session install: PackageInstaller
     * session instead of a VIEW intent — Android still
     * shows its own confirm screen (STATUS_PENDING_USER_
     * ACTION via BroInstallReceiver), never silent, and
     * the result is reported in plain words. APK already
     * verified same-package/newer in download().
     * Blocking file copy — run off the main thread.
     * Returns false if the session could not start, so
     * the caller can fall back to installIntent().
     */
    fun installViaSession(ctx: Context, apk: File): Boolean {
        return try {
            val pi = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams
                    .MODE_FULL_INSTALL)
            val id = pi.createSession(params)
            pi.openSession(id).use { session ->
                session.openWrite("bro", 0, apk.length())
                    .use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                val flags =
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= 31)
                            PendingIntent.FLAG_MUTABLE else 0
                val done = PendingIntent.getBroadcast(
                    ctx, id,
                    Intent(ctx, BroInstallReceiver::class.java),
                    flags)
                session.commit(done.intentSender)
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** Claude Updater install result, plain words. */
class BroInstallReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(
            PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                @Suppress("DEPRECATION")
                i.getParcelableExtra<Intent>(
                    Intent.EXTRA_INTENT)?.let {
                    c.startActivity(it.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Toast.makeText(
                c,
                "Update wasn't installed. " +
                    "Keep your current Bro.",
                Toast.LENGTH_LONG).show()
        }
    }
}
