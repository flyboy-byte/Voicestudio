package com.flyboybyte.shared

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Looks for a newer release of this app on GitHub and installs it. The only thing the app sends is
 * a request for the public list of releases. Android always asks before an update is installed,
 * and only accepts one signed with the same key as the installed app.
 */
class Updater(private val context: Context, private val repo: String, private val tagPrefix: String) {
    class Update(val version: String, val notes: String, val apkUrl: String, val bytes: Long, val sha256Url: String?)

    sealed class Found {
        object UpToDate : Found()
        class Newer(val update: Update) : Found()
        class Failed(val reason: String) : Found()
    }

    /** What the download and install is doing now. Shared by the whole process, so turning the phone does not lose it. */
    sealed class State {
        object Idle : State()
        class Downloading(val percent: Int) : State()
        object Verifying : State()
        /** Handed to Android, which shows its own confirmation. */
        object Confirming : State()
        class Failed(val message: String) : State()
    }

    companion object {
        const val ACTION = "com.flyboybyte.shared.UPDATE_STATUS"
        private const val EVERY_MS = 20L * 60 * 1000
        @Volatile var state: State = State.Idle
            private set
        /** The newer version found, until the app is updated. */
        @Volatile var offer: Update? = null
            private set
        private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
        private fun post(r: Runnable) = Handler(Looper.getMainLooper()).post(r)

        fun observe(l: () -> Unit) { listeners += l }
        fun stopObserving(l: () -> Unit) { listeners -= l }
        private fun publish() = post { listeners.forEach { it() } }
        private fun set(s: State) { state = s; publish() }
        /** For screen tests: pretend GitHub offered this. */
        internal fun offerForTest(u: Update?) { offer = u; publish() }
        internal fun fail(message: String) = set(State.Failed(message))
        internal fun confirming() = set(State.Confirming)
        fun reset() { if (state !is State.Downloading && state !is State.Verifying) set(State.Idle) }

        /** The "What's new" part of a release's text, as plain bullets. Falls back to the whole text. */
        fun userNotes(body: String): String {
            val lines = body.lines()
            val start = lines.indexOfFirst { it.trim().equals("## What's new", ignoreCase = true) }
            val section = if (start < 0) lines else lines.drop(start + 1).takeWhile { !it.trim().startsWith("## ") }
            return section.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                .joinToString("\n") { if (it.startsWith("- ") || it.startsWith("* ")) "• " + it.drop(2) else it }.take(700)
        }

        private val work = Executors.newSingleThreadExecutor { r -> Thread(r, "updater").apply { isDaemon = true } }

        /** 1.10.0 is newer than 1.9.2. Anything that is not dotted numbers counts as not newer. */
        fun isNewer(latest: String, current: String): Boolean {
            val a = latest.split('.').map { it.toIntOrNull() ?: return false }
            val b = current.split('.').map { it.toIntOrNull() ?: return false }
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }

        /** Only GitHub's own addresses, and only over https. */
        fun trusted(url: String): Boolean {
            val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
            val host = u.host ?: return false
            return u.scheme == "https" && (host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com"))
        }

        /** The newest full release for this app out of GitHub's list, or null. */
        fun newest(json: String, tagPrefix: String): Update? {
            val releases = JSONArray(json)
            var best: Update? = null
            for (i in 0 until releases.length()) {
                val r = releases.getJSONObject(i)
                if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
                val tag = r.optString("tag_name")
                if (!tag.startsWith(tagPrefix)) continue
                val version = tag.removePrefix(tagPrefix)
                if (version.split('.').any { it.toIntOrNull() == null }) continue
                if (best != null && !isNewer(version, best.version)) continue
                val assets = r.optJSONArray("assets") ?: continue
                var apk: org.json.JSONObject? = null
                var sum: String? = null
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    if (a.optString("name").endsWith(".apk")) apk = a
                }
                if (apk == null) continue
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    if (a.optString("name") == apk.optString("name") + ".sha256") sum = a.optString("browser_download_url")
                }
                val url = apk.optString("browser_download_url")
                if (!trusted(url)) continue
                best = Update(version, userNotes(r.optString("body")), url, apk.optLong("size"), sum?.takeIf(::trusted))
            }
            return best
        }

        /** Names the receiver itself: a receiver with no filter in the manifest never gets an intent that only names the app. */
        internal fun statusIntent(context: Context) = Intent(context, UpdateReceiver::class.java).setAction(ACTION)

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }

    private val prefs = context.getSharedPreferences("updater", Context.MODE_PRIVATE)
    private val app = context.applicationContext

    val version: String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"

    /** Whether to look for updates when the app opens. On unless the person turns it off. */
    var auto: Boolean
        get() = prefs.getBoolean("auto", true)
        set(v) { prefs.edit().putBoolean("auto", v).apply() }

    /** A version the person closed the banner for. */
    var skipped: String
        get() = prefs.getString("skipped", "") ?: ""
        set(v) { prefs.edit().putString("skipped", v).apply(); publish() }

    /** At most every 20 minutes, like a check each time the app comes to the front. */
    fun due() = auto && System.currentTimeMillis() - prefs.getLong("last", 0) > EVERY_MS

    /** Call each time the app comes to the front. Quiet unless there is something new. */
    fun checkIfDue() { if (due()) check { } }

    /** Asks GitHub in the background. `done` runs on the main thread. */
    fun check(done: (Found) -> Unit) {
        work.execute {
            val found = try {
                val update = newest(get("https://api.github.com/repos/$repo/releases?per_page=30"), tagPrefix)
                prefs.edit().putLong("last", System.currentTimeMillis()).apply()
                if (update != null && isNewer(update.version, version)) Found.Newer(update) else Found.UpToDate
            } catch (e: IOException) {
                Found.Failed(e.message ?: "No connection")
            } catch (e: org.json.JSONException) {
                Found.Failed("GitHub sent something unexpected")
            }
            if (found is Found.Newer) offer = found.update else if (found is Found.UpToDate) offer = null
            publish()
            post { done(found) }
        }
    }

    private fun connect(url: String, accept: String = "application/vnd.github+json"): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 20000
        c.setRequestProperty("User-Agent", context.packageName + "/" + version)
        c.setRequestProperty("Accept", accept)
        return c
    }

    private fun get(url: String, accept: String = "application/vnd.github+json"): String {
        val c = connect(url, accept)
        try {
            when (c.responseCode) {
                200 -> return c.inputStream.bufferedReader().use { it.readText() }
                403, 429 -> throw IOException("GitHub says to wait a bit. Try again later.")
                else -> throw IOException("GitHub answered ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    private fun mayInstall() = app.packageManager.canRequestPackageInstalls()

    /** Downloads the offered update, checks it and hands it to Android's installer. Progress is in [state]. */
    fun install() {
        val update = offer ?: return
        if (state is State.Downloading || state is State.Verifying) return
        if (!mayInstall()) {
            set(State.Failed("Allow this app to install updates, then tap Update again."))
            app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        set(State.Downloading(0))
        work.execute {
            try {
                val dir = File(app.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
                val file = File(dir, "update.apk")
                download(update.apkUrl, file, update.bytes) { p -> set(State.Downloading(p)) }
                set(State.Verifying)
                update.sha256Url?.let {
                    val expected = get(it, "*/*").trim().split(Regex("\\s+")).first().lowercase()
                    if (expected != sha256(file)) throw IOException("The download is damaged. Try again.")
                }
                verify(file)?.let { throw IOException(it) }
                stage(file)
                set(State.Confirming)
            } catch (e: IOException) {
                fail(e.message ?: "The update failed")
            } catch (e: SecurityException) {
                fail("Android would not start the install")
            }
        }
    }

    /** Null when the file is this app, newer, and signed like the installed copy; otherwise what to tell the person. */
    private fun verify(apk: File): String? {
        val pm = app.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val got = pm.getPackageArchiveInfo(apk.path, flags) ?: return "That file is not a usable update."
        val mine = pm.getPackageInfo(app.packageName, flags)
        if (got.packageName != app.packageName) return "That file is for a different app."
        if (code(got) <= code(mine)) return "That is not a newer version."
        val theirs = signers(got)
        // some Android versions cannot read an archive's signers; the installer still enforces the same key
        if (theirs.isNotEmpty() && theirs.toSet() != signers(mine).toSet()) return "That update is signed with a different key, so Android would refuse it."
        return null
    }

    private fun code(p: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else @Suppress("DEPRECATION") p.versionCode.toLong()

    private fun signers(p: android.content.pm.PackageInfo): List<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else @Suppress("DEPRECATION") p.signatures
        return sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
    }

    private fun download(url: String, to: File, expected: Long, progress: (Int) -> Unit) {
        var address = url
        repeat(5) {
            val c = connect(address, "application/octet-stream")
            c.instanceFollowRedirects = false
            try {
                when (c.responseCode) {
                    200 -> {
                        val total = c.contentLengthLong.takeIf { it > 0 } ?: expected
                        var got = 0L
                        var last = -1
                        c.inputStream.use { input ->
                            to.outputStream().use { out ->
                                val buf = ByteArray(65536)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    got += n
                                    val p = if (total > 0) (got * 100 / total).toInt().coerceIn(0, 100) else 0
                                    if (p != last) { last = p; progress(p) }
                                }
                            }
                        }
                        if (total > 0 && got != total) throw IOException("The download was cut short. Try again.")
                        return
                    }
                    301, 302, 303, 307, 308 -> {
                        address = c.getHeaderField("Location") ?: throw IOException("The download moved")
                        if (!trusted(address)) throw IOException("The download went somewhere unexpected")
                    }
                    else -> throw IOException("Download failed (${c.responseCode})")
                }
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun stage(file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = statusIntent(app)
            val pending = PendingIntent.getBroadcast(app, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(pending.intentSender)
        }
    }
}

/** Gets Android's answer about an update: asks the person to confirm, or says why it failed. */
class UpdateReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                Updater.confirming()
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "It did not install"
                Updater.fail("Android would not install it: $why")
            }
        }
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) != PackageInstaller.STATUS_PENDING_USER_ACTION) File(context.cacheDir, "update").deleteRecursively()
    }
}
