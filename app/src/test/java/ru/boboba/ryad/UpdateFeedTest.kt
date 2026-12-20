package ru.boboba.ryad

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URL
import java.security.MessageDigest

class UpdateFeedTest {
    private val feed = UpdateFeed("example/3inarow", 1_009_999)
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val release = """{
        "tag_name":"v1.10.0", "draft":false, "prerelease":false,
        "assets":[{"name":"ryad-v1.10.0.apk", "state":"uploaded", "size":3,
        "digest":"sha256:$digest",
        "browser_download_url":"https://github.com/example/3inarow/releases/download/v1.10.0/ryad-v1.10.0.apk"}]
    }"""

    @Test fun apiLimitUsesDirectReleaseAsset() {
        for (error in listOf("HTTP 403", "HTTP 429", "timeout")) {
            val requests = mutableListOf<String>()
            val update = feed.latest { url, _ ->
                requests.add(url)
                if (requests.size == 1) throw IOException(error)
                release
            }!!
            assertEquals(listOf("https://api.github.com/repos/example/3inarow/releases/latest",
                "https://github.com/example/3inarow/releases/latest/download/ryad-update.json"), requests)
            assertEquals(1_010_000, update.code)
            assertEquals("1.10.0", update.version)
        }
    }

    @Test fun onlyNewStableCanonicalReleases() {
        for (tag in listOf("1.9.999", "0.99.0")) {
            assertNull(feed.latest { _, _ -> release.replace("1.10.0", tag) })
        }
        for (bad in listOf("not json", release.replace("false", "true"),
            release.replace("v1.10.0", "v1.10.0-rc.1"), release.replace("v1.10.0", "v01.10.0"),
            release.replace("v1.10.0", "v2100.0.0"), release.replace("v1.10.0", "v1.1000.0"),
            release.replace("example/", "other/"), release.replace("uploaded", "new"),
            release.replace("sha256:", "md5:"), release.replace(":3,", ":3.5,"),
            release.replace(":3,", ":16777217,"))) {
            var calls = 0
            assertThrows(Exception::class.java) { feed.latest { _, _ -> calls++; bad } }
            assertEquals("Invalid metadata must not trigger fallback", 1, calls)
        }
    }

    @Test fun exposesFailureWhenNeitherEndpointIsAvailable() {
        var attempts = 0
        assertThrows(IOException::class.java) {
            feed.latest { _, _ -> attempts++; throw IOException("Offline") }
        }
        assertEquals(2, attempts)
    }

    @Test fun rejectsWrongSizeOrDigest() {
        val update = feed.latest { _, _ -> release }!!
        fun hash(value: String) = MessageDigest.getInstance("SHA-256").apply { update(value.toByteArray()) }
        UpdateFeed.verify(update, 3, hash("abc"))
        assertThrows(IllegalArgumentException::class.java) { UpdateFeed.verify(update, 2, hash("abc")) }
        assertThrows(IllegalArgumentException::class.java) { UpdateFeed.verify(update, 3, hash("abd")) }
    }

    @Test fun followsOnlyGitHubHttpsRedirects() {
        val from = URL("https://github.com/example/3inarow/releases/latest/download/ryad-update.json")
        assertEquals("github.com", UpdateFeed.redirect(from, "/example/3inarow/releases/download/v1.10.0/x").host)
        val asset = "https://release-assets.githubusercontent.com/asset?sig=example"
        assertEquals(asset, UpdateFeed.redirect(from, asset).toString())
        for (url in listOf("http://github.com/x", "https://github.com.example.org/x", "//example.org",
            "https://name@github.com/x", "https://github.com:444/x")) {
            assertThrows(IllegalArgumentException::class.java) { UpdateFeed.redirect(from, url) }
        }
    }
}
