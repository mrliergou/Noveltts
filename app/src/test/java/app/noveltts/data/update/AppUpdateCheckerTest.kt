package app.noveltts.data.update

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class AppUpdateCheckerTest {
    private fun clientWith(handler: (Request) -> Response): OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain -> handler(chain.request()) }
        .build()

    private fun jsonResponse(
        request: Request,
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("HTTP $code")
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
        .build()

    private fun releaseJson(
        tag: String = "v1.2.4",
        draft: Boolean = false,
        prerelease: Boolean = false,
        name: String? = "NovelTTS 1.2.4",
        body: String? = "- 修复若干问题\n- 新增更新检查",
        publishedAt: String = "2026-12-08T12:00:00Z",
        htmlUrl: String = "https://github.com/mrliergou/Noveltts/releases/tag/$tag",
        assetsJson: String = """[
            {"name":"SHA256SUMS.txt","size":128,"browser_download_url":"https://github.com/mrliergou/Noveltts/releases/download/$tag/SHA256SUMS.txt"},
            {"name":"NovelTTS-universal.apk","size":70000000,"browser_download_url":"https://github.com/mrliergou/Noveltts/releases/download/$tag/NovelTTS-universal.apk"},
            {"name":"NovelTTS-1.2.4-arm64-v8a.apk","size":66888843,"browser_download_url":"https://github.com/mrliergou/Noveltts/releases/download/$tag/NovelTTS-1.2.4-arm64-v8a.apk"}
        ]""",
    ): String {
        val nameField = if (name == null) "null" else "\"$name\""
        val bodyField = if (body == null) "null" else "\"${body.replace("\n", "\\n")}\""
        return """{
            "tag_name": "$tag",
            "draft": $draft,
            "prerelease": $prerelease,
            "name": $nameField,
            "body": $bodyField,
            "published_at": "$publishedAt",
            "html_url": "$htmlUrl",
            "assets": $assetsJson
        }"""
    }

    @Test
    fun versionComparisonHandlesMultiDigitNumbersAndBetaSuffixes() {
        val v123 = requireNotNull(AppVersion.parse("1.2.3"))
        val v124Beta1 = requireNotNull(AppVersion.parse("1.2.4-beta.1"))
        val v124Beta2 = requireNotNull(AppVersion.parse("1.2.4-beta.2"))
        val v124Beta10 = requireNotNull(AppVersion.parse("1.2.4-beta.10"))
        val v124 = requireNotNull(AppVersion.parse("v1.2.4"))
        val v129 = requireNotNull(AppVersion.parse("1.2.9"))
        val v1210 = requireNotNull(AppVersion.parse("1.2.10"))

        assertTrue(v123 < v124Beta1)
        assertTrue(v124Beta1 < v124Beta2)
        assertTrue(v124Beta2 < v124Beta10)
        assertTrue(v124Beta10 < v124)
        assertTrue(v129 < v1210)
        assertEquals(0, v123.compareTo(requireNotNull(AppVersion.parse("V1.2.3+meta"))))
        assertEquals(AppVersion(1, 2, 0), AppVersion.parse("1.2"))

        listOf("", "nightly", "1.2.3-", "1.-2.3", "1.2.3.4", "1.a.3", "1.2.3-beta..1").forEach { bad ->
            assertNull("Expected null for '$bad'", AppVersion.parse(bad))
        }
    }

    @Test
    fun parseReleaseSelectsArm64ApkEnforcesFormalReleaseAndValidatesUrls() {
        val parsed = AppUpdateChecker.parseRelease(releaseJson(name = null, body = null))
        assertEquals("1.2.4", parsed.version)
        assertEquals("v1.2.4", parsed.title)
        assertEquals("", parsed.notes)
        assertEquals("2026-12-08", parsed.publishedDate)
        assertEquals("NovelTTS-1.2.4-arm64-v8a.apk", parsed.apkAsset?.name)
        assertEquals(66888843L, parsed.apkAsset?.sizeBytes)

        assertThrows(IllegalArgumentException::class.java) {
            AppUpdateChecker.parseRelease(releaseJson(draft = true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppUpdateChecker.parseRelease(releaseJson(prerelease = true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppUpdateChecker.parseRelease(releaseJson(tag = "v1.2.4-beta.1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppUpdateChecker.parseRelease(releaseJson(htmlUrl = "https://evil.example/releases/v1.2.4"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppUpdateChecker.parseRelease(releaseJson(htmlUrl = "http://github.com/mrliergou/Noveltts/releases/tag/v1.2.4"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppUpdateChecker.parseRelease(releaseJson(htmlUrl = "https://github.com/other/repo/releases/tag/v1.2.4"))
        }

        val withBadApk = AppUpdateChecker.parseRelease(
            releaseJson(
                assetsJson = """[
                    {"name":"fake-arm64-v8a.apk","size":100,"browser_download_url":"https://evil.example/a.apk"},
                    {"name":"good.apk","size":200,"browser_download_url":"https://objects.githubusercontent.com/file/good.apk"}
                ]""",
            ),
        )
        assertEquals("good.apk", withBadApk.apkAsset?.name)

        val longBody = "a".repeat(AppUpdateChecker.MAX_NOTES_CHARS + 200)
        val truncated = AppUpdateChecker.parseRelease(releaseJson(body = longBody))
        assertTrue(truncated.notes.contains("完整说明请前往发布页查看"))
    }

    @Test
    fun checkSupportsEtagCacheAndDistinguishesBetaAheadOfFormalRelease() {
        val cache = InMemoryUpdateCache()
        val seenHeaders = mutableListOf<String?>()
        var calls = 0
        val client = clientWith { req ->
            assertEquals(AppUpdateChecker.LATEST_RELEASE_API_URL, req.url.toString())
            assertEquals("application/vnd.github+json", req.header("Accept"))
            assertTrue(req.header("User-Agent").orEmpty().startsWith("NovelTTS/"))
            seenHeaders += req.header("If-None-Match")
            calls++
            if (calls == 1) {
                jsonResponse(req, 200, releaseJson(tag = "v1.2.4"), mapOf("ETag" to "\"etag-124\""))
            } else {
                jsonResponse(req, 304)
            }
        }
        val checker = AppUpdateChecker(client, cache)

        val first = checker.check("1.2.3")
        assertTrue(first is UpdateCheckResult.UpdateAvailable)
        first as UpdateCheckResult.UpdateAvailable
        assertEquals("1.2.4", first.release.version)
        assertFalse(first.fromCache)
        assertNull(seenHeaders[0])

        val second = checker.check("1.2.3")
        assertTrue(second is UpdateCheckResult.UpdateAvailable)
        second as UpdateCheckResult.UpdateAvailable
        assertTrue(second.fromCache)
        assertEquals("\"etag-124\"", seenHeaders[1])

        // Local beta 1.2.5-beta.1 ahead of online formal 1.2.4 should NOT prompt to downgrade.
        val betaAhead = checker.check("1.2.5-beta.1")
        assertTrue(betaAhead is UpdateCheckResult.UpToDate)
        betaAhead as UpdateCheckResult.UpToDate
        assertTrue(betaAhead.localAhead)

        // Local beta 1.2.4-beta.2 SHOULD be notified when formal 1.2.4 is released.
        val betaUpgrade = checker.check("1.2.4-beta.2")
        assertTrue(betaUpgrade is UpdateCheckResult.UpdateAvailable)

        // Exact match reports up-to-date without localAhead.
        val exact = checker.check("1.2.4")
        assertTrue(exact is UpdateCheckResult.UpToDate)
        assertFalse((exact as UpdateCheckResult.UpToDate).localAhead)
    }

    @Test
    fun checkClearsCorruptCacheAndReportsRateLimitTimeoutAndOversizedErrorsCleanly() {
        val cache = InMemoryUpdateCache().apply {
            save(CachedReleaseResponse("\"stale\"", "{broken-json"))
        }
        var sentIfNoneMatch: String? = "not-checked"
        val checkerAfterCorrupt = AppUpdateChecker(
            client = clientWith { req ->
                sentIfNoneMatch = req.header("If-None-Match")
                jsonResponse(req, 403, headers = mapOf("X-RateLimit-Remaining" to "0"))
            },
            cache = cache,
        )
        val rateLimited = checkerAfterCorrupt.check("1.2.3")
        assertNull(sentIfNoneMatch)
        assertTrue(rateLimited is UpdateCheckResult.Failed && rateLimited.rateLimited)

        val notFound = AppUpdateChecker(clientWith { jsonResponse(it, 404) }, cache).check("1.2.3")
        assertTrue(notFound is UpdateCheckResult.Failed && notFound.message.contains("暂未发布"))

        val redirect = AppUpdateChecker(clientWith { jsonResponse(it, 302) }).check("1.2.3")
        assertTrue(redirect is UpdateCheckResult.Failed && redirect.message.contains("跳转"))

        val oversized = AppUpdateChecker(
            clientWith { jsonResponse(it, 200, "x".repeat(AppUpdateChecker.MAX_RESPONSE_BYTES + 32)) },
        ).check("1.2.3")
        assertTrue(oversized is UpdateCheckResult.Failed && oversized.message.contains("大小上限"))

        val timeout = AppUpdateChecker(clientWith { throw SocketTimeoutException("timeout") }).check("1.2.3")
        assertTrue(timeout is UpdateCheckResult.Failed && timeout.message.contains("超时"))

        val offline = AppUpdateChecker(clientWith { throw IOException("unreachable") }).check("1.2.3")
        assertTrue(offline is UpdateCheckResult.Failed && offline.message.contains("无法连接"))

        val badCurrent = AppUpdateChecker(clientWith { error("should not hit network") }).check("invalid")
        assertTrue(badCurrent is UpdateCheckResult.Failed && badCurrent.message.contains("无法识别当前应用版本"))
    }

    @Test
    fun rateLimitedApiFallsBackToLatestReleaseWebRedirectWithoutConsumingApiQuota() {
        val urls = mutableListOf<String>()
        val client = clientWith { req ->
            urls += "${req.method} ${req.url}"
            when (req.url.toString()) {
                AppUpdateChecker.LATEST_RELEASE_API_URL ->
                    jsonResponse(req, 403, headers = mapOf("X-RateLimit-Remaining" to "0"))
                AppUpdateChecker.LATEST_RELEASE_WEB_URL ->
                    jsonResponse(req, 302, headers = mapOf("Location" to "https://github.com/mrliergou/Noveltts/releases/tag/v1.2.4"))
                else -> error("Unexpected request: ${req.url}")
            }
        }
        val checker = AppUpdateChecker(client)
        val upgrade = checker.check("1.2.3")
        assertTrue(upgrade is UpdateCheckResult.UpdateAvailable)
        upgrade as UpdateCheckResult.UpdateAvailable
        assertEquals("1.2.4", upgrade.release.version)
        assertNull(upgrade.release.apkAsset)
        assertEquals("https://github.com/mrliergou/Noveltts/releases/tag/v1.2.4", upgrade.release.htmlUrl)
        assertEquals(
            listOf(
                "GET ${AppUpdateChecker.LATEST_RELEASE_API_URL}",
                "HEAD ${AppUpdateChecker.LATEST_RELEASE_WEB_URL}",
            ),
            urls,
        )

        val ahead = checker.check("1.2.5-beta.1")
        assertTrue(ahead is UpdateCheckResult.UpToDate && ahead.localAhead)

        // Pre-release or untrusted redirect targets are rejected cleanly.
        assertNull(AppUpdateChecker.parseRedirectLocation("https://github.com/mrliergou/Noveltts/releases/tag/v1.2.4-beta.1"))
        assertNull(AppUpdateChecker.parseRedirectLocation("https://github.com/other/repo/releases/tag/v1.2.4"))
        assertNull(AppUpdateChecker.parseRedirectLocation("https://github.com/mrliergou/Noveltts/releases"))
    }
}
