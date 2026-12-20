package ru.boboba.ryad

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal class Release(val version: String, val code: Int, val url: String, val size: Int, val sha256: String)

/** GitHub's API and the small asset produced by release.yml share a schema. */
internal class UpdateFeed(repo: String, private val installed: Int) {
    val releases = "https://github.com/$repo/releases"
    private val api = "https://api.github.com/repos/$repo/releases/latest"
    private val fallback = "$releases/latest/download/ryad-update.json"

    fun latest(fetch: (String, Int) -> String = ::readText): Release? {
        // Public API limits are per IP. Don't retry a successful but invalid response.
        val body = try {
            fetch(api, 1024 * 1024)
        } catch (error: IOException) {
            if (Thread.currentThread().isInterrupted) throw error
            fetch(fallback, 64 * 1024)
        }
        val data = JSONObject(body)
        require(data.get("draft") == false && data.get("prerelease") == false)
        val tag = data.getString("tag_name")
        val match = TAG.matchEntire(tag) ?: error("Invalid tag")
        val (major, minor, patch) = match.destructured
        require(major.toInt() <= 2099)
        val code = major.toInt() * 1_000_000 + minor.toInt() * 1000 + patch.toInt()
        require(code > 0)
        if (code <= installed) return null
        val name = "ryad-$tag.apk"
        val url = "$releases/download/$tag/$name"
        val assets = data.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.single {
            it.getString("name") == name && it.getString("state") == "uploaded"
        }
        require(apk.getString("browser_download_url") == url)
        val size = apk.get("size")
        require(size is Int && size in 1..16 * 1024 * 1024)
        val digest = apk.getString("digest")
        require(DIGEST.matches(digest))
        return Release(tag.drop(1), code, url, size, digest.substringAfter(':'))
    }

    companion object {
        private val TAG = Regex("v(0|[1-9][0-9]{0,3})\\.(0|[1-9][0-9]{0,2})\\.(0|[1-9][0-9]{0,2})")
        private val DIGEST = Regex("sha256:[0-9a-f]{64}")
        private val hosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

        private fun readText(url: String, limit: Int): String {
            val bytes = ByteArrayOutputStream()
            download(url, limit, bytes)
            return bytes.toString("UTF-8")
        }

        internal fun redirect(from: URL, location: String): URL {
            val next = URL(from, location)
            require(next.protocol == "https" && next.host in hosts && next.userInfo == null &&
                (next.port == -1 || next.port == 443))
            return next
        }

        fun download(source: String, limit: Int, sink: OutputStream): Int {
            var url = URL(source)
            repeat(5) {
                if (Thread.currentThread().isInterrupted) throw IOException("Cancelled")
                val connection = url.openConnection() as HttpsURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 15_000
                    connection.useCaches = false
                    connection.setRequestProperty("User-Agent", "Ryad/${BuildConfig.VERSION_NAME}")
                    when (val status = connection.responseCode) {
                        301, 302, 303, 307, 308 -> {
                            url = redirect(url, connection.getHeaderField("Location") ?: error("Missing redirect"))
                            return@repeat
                        }
                        HttpURLConnection.HTTP_OK -> Unit
                        else -> throw IOException("GitHub: HTTP $status")
                    }
                    require(connection.contentLengthLong <= limit)
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw IOException("Cancelled")
                            val count = input.read(buffer)
                            if (count < 0) return total
                            total += count
                            require(total <= limit)
                            sink.write(buffer, 0, count)
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            }
            throw IOException("Too many redirects")
        }

        fun verify(release: Release, count: Int, digest: MessageDigest) {
            require(count == release.size)
            val expected = release.sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            require(MessageDigest.isEqual(expected, digest.digest()))
        }
    }
}
