package app.noveltts.data.update

import app.noveltts.data.stringOrDefault
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 项目版本号（支持 `1.aa.bb` 与 `1.aa.bb-beta.N` 比较）。
 *
 * 正式版大于同三段号的任何预发布版本，例如 `1.2.4 > 1.2.4-beta.2 > 1.2.4-beta.1 > 1.2.3`。
 */
data class AppVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1
        if (other.preRelease.isEmpty()) return -1
        val count = minOf(preRelease.size, other.preRelease.size)
        for (i in 0 until count) {
            val a = preRelease[i]
            val b = other.preRelease[i]
            val aNum = a.toIntOrNull().takeIf { a.all(Char::isDigit) }
            val bNum = b.toIntOrNull().takeIf { b.all(Char::isDigit) }
            val cmp = when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                else -> a.lowercase(Locale.ROOT).compareTo(b.lowercase(Locale.ROOT))
            }
            if (cmp != 0) return cmp
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    companion object {
        fun parse(raw: String): AppVersion? {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('+').trim()
            if (cleaned.isEmpty()) return null
            val hasPre = '-' in cleaned
            val corePart = cleaned.substringBefore('-')
            val parts = corePart.split('.')
            if (parts.size !in 2..3) return null
            val numbers = parts.map { part ->
                if (part.isEmpty() || !part.all(Char::isDigit)) return null
                part.toIntOrNull() ?: return null
            }
            val preParts = if (!hasPre) emptyList() else {
                val pre = cleaned.substringAfter('-')
                if (pre.isEmpty()) return null
                val split = pre.split('.')
                if (split.any { it.isEmpty() }) return null
                split
            }
            return AppVersion(
                major = numbers[0],
                minor = numbers[1],
                patch = numbers.getOrElse(2) { 0 },
                preRelease = preParts,
            )
        }
    }
}

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
)

data class ReleaseInfo(
    val tagName: String,
    val version: String,
    val title: String,
    val notes: String,
    val publishedAt: String,
    val htmlUrl: String,
    val apkAsset: ReleaseAsset?,
) {
    val publishedDate: String
        get() = publishedAt.take(10).takeIf { Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(it) }.orEmpty()
}

sealed interface UpdateCheckResult {
    data class UpdateAvailable(
        val currentVersion: String,
        val release: ReleaseInfo,
        val fromCache: Boolean = false,
    ) : UpdateCheckResult

    data class UpToDate(
        val currentVersion: String,
        val latestRelease: ReleaseInfo,
        val localAhead: Boolean = false,
        val fromCache: Boolean = false,
    ) : UpdateCheckResult

    data class Failed(
        val message: String,
        val rateLimited: Boolean = false,
    ) : UpdateCheckResult
}

data class CachedReleaseResponse(val etag: String, val body: String)

interface UpdateCheckCache {
    fun load(): CachedReleaseResponse?
    fun save(entry: CachedReleaseResponse)
    fun clear()
}

internal class InMemoryUpdateCache : UpdateCheckCache {
    @Volatile private var cached: CachedReleaseResponse? = null
    override fun load(): CachedReleaseResponse? = cached
    override fun save(entry: CachedReleaseResponse) { cached = entry }
    override fun clear() { cached = null }
}

/**
 * 仅由用户手动触发的 GitHub 正式版（Release）检查器。
 *
 * 强制使用 HTTPS、禁用跨站重定向、携带 ETag 条件请求减少匿名限流消耗，
 * 并校验返回跳转/下载链接归属 GitHub 域。
 */
class AppUpdateChecker(
    private val client: OkHttpClient = defaultClient,
    private val cache: UpdateCheckCache = InMemoryUpdateCache(),
) {
    fun check(currentVersion: String): UpdateCheckResult {
        val current = AppVersion.parse(currentVersion)
            ?: return UpdateCheckResult.Failed("无法识别当前应用版本（${currentVersion.ifBlank { "未知" }}），请前往 GitHub 发布页核对")

        val cachedEntry = cache.load()
        val cachedRelease = cachedEntry?.takeIf { it.etag.isNotBlank() }?.let { entry ->
            runCatching { parseRelease(entry.body) }.getOrNull().also { parsed ->
                if (parsed == null) cache.clear()
            }
        }

        val request = Request.Builder()
            .url(LATEST_RELEASE_API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "NovelTTS/${currentVersion.trim().ifBlank { "unknown" }}")
            .apply {
                if (cachedEntry != null && cachedRelease != null) {
                    header("If-None-Match", cachedEntry.etag)
                }
            }
            .get()
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    304 -> {
                        val release = cachedRelease
                            ?: return UpdateCheckResult.Failed("本地缓存状态异常，请重试检查更新")
                        compare(currentVersion, current, release, fromCache = true)
                    }
                    200 -> {
                        val body = response.body ?: return UpdateCheckResult.Failed("GitHub 返回空响应，请稍后重试")
                        val text = readLimitedUtf8(body)
                        val release = parseRelease(text)
                        val etag = response.header("ETag")?.trim().orEmpty()
                        if (etag.isNotEmpty()) {
                            cache.save(CachedReleaseResponse(etag, text))
                        } else {
                            cache.clear()
                        }
                        compare(currentVersion, current, release, fromCache = false)
                    }
                    404 -> {
                        cache.clear()
                        UpdateCheckResult.Failed("仓库暂未发布正式版本，可前往 GitHub 发布页查看")
                    }
                    403, 429 -> {
                        val rateLimited = response.code == 429 || response.header("X-RateLimit-Remaining") == "0"
                        if (rateLimited) {
                            fallbackLatestReleaseByRedirect(currentVersion)?.let { fallback ->
                                return compare(currentVersion, current, fallback, fromCache = false)
                            }
                        }
                        UpdateCheckResult.Failed(
                            message = if (rateLimited) {
                                "GitHub 接口访问次数已达上限，请稍后再试，或直接打开 GitHub 发布页查看"
                            } else {
                                "GitHub 拒绝访问更新接口（HTTP ${response.code}），可直接打开 GitHub 发布页查看"
                            },
                            rateLimited = rateLimited,
                        )
                    }
                    in 300..399 -> UpdateCheckResult.Failed("更新地址发生跳转（HTTP ${response.code}），请直接打开 GitHub 发布页查看")
                    else -> UpdateCheckResult.Failed("检查更新失败（HTTP ${response.code}），可前往 GitHub 发布页查看")
                }
            }
        } catch (_: SocketTimeoutException) {
            UpdateCheckResult.Failed("连接 GitHub 超时，请检查网络或代理，或直接打开 GitHub 发布页")
        } catch (_: InterruptedIOException) {
            UpdateCheckResult.Failed("连接 GitHub 超时，请检查网络或代理，或直接打开 GitHub 发布页")
        } catch (error: IOException) {
            UpdateCheckResult.Failed(error.message?.takeIf { it.contains("大小上限") }
                ?: "无法连接 GitHub，请检查网络设置，或直接打开 GitHub 发布页")
        } catch (error: IllegalArgumentException) {
            UpdateCheckResult.Failed(error.message ?: "解析更新信息失败，可前往 GitHub 发布页查看")
        } catch (_: Exception) {
            UpdateCheckResult.Failed("解析更新信息失败，可前往 GitHub 发布页查看")
        }
    }

    private fun compare(
        currentVersion: String,
        current: AppVersion,
        release: ReleaseInfo,
        fromCache: Boolean,
    ): UpdateCheckResult {
        val remote = AppVersion.parse(release.version)
            ?: return UpdateCheckResult.Failed("无法解析线上版本号：${release.tagName}")
        val cmp = remote.compareTo(current)
        return when {
            cmp > 0 -> UpdateCheckResult.UpdateAvailable(currentVersion, release, fromCache)
            cmp < 0 -> UpdateCheckResult.UpToDate(currentVersion, release, localAhead = true, fromCache = fromCache)
            else -> UpdateCheckResult.UpToDate(currentVersion, release, localAhead = false, fromCache = fromCache)
        }
    }

    private fun fallbackLatestReleaseByRedirect(currentVersion: String): ReleaseInfo? {
        val request = Request.Builder()
            .url(LATEST_RELEASE_WEB_URL)
            .header("User-Agent", "NovelTTS/${currentVersion.trim().ifBlank { "unknown" }}")
            .head()
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (response.code !in 300..399) return@use null
                parseRedirectLocation(response.header("Location")?.trim().orEmpty())
            }
        }.getOrNull()
    }

    private fun readLimitedUtf8(body: ResponseBody): String {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        body.byteStream().use { input ->
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                total += read
                if (total > MAX_RESPONSE_BYTES) throw IOException("更新响应超过大小上限")
                buffer.write(chunk, 0, read)
            }
        }
        return String(buffer.toByteArray(), Charsets.UTF_8)
    }

    companion object {
        const val REPOSITORY_OWNER = "mrliergou"
        const val REPOSITORY_NAME = "Noveltts"
        const val RELEASES_PAGE_URL = "https://github.com/$REPOSITORY_OWNER/$REPOSITORY_NAME/releases"
        const val LATEST_RELEASE_WEB_URL = "$RELEASES_PAGE_URL/latest"
        const val LATEST_RELEASE_API_URL =
            "https://api.github.com/repos/$REPOSITORY_OWNER/$REPOSITORY_NAME/releases/latest"
        const val MAX_RESPONSE_BYTES = 512 * 1024
        const val MAX_NOTES_CHARS = 8000

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(12, TimeUnit.SECONDS)
                .build()
        }

        fun isAllowedGitHubUrl(url: String): Boolean {
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            if (host.endsWith(".githubusercontent.com")) return true
            if (host != "github.com") return false
            val path = uri.rawPath?.lowercase(Locale.ROOT) ?: return false
            val prefix = "/$REPOSITORY_OWNER/$REPOSITORY_NAME/".lowercase(Locale.ROOT)
            return path == prefix.removeSuffix("/") || path.startsWith(prefix)
        }

        fun parseRedirectLocation(location: String): ReleaseInfo? {
            if (!isAllowedGitHubUrl(location)) return null
            val path = runCatching { URI(location.trim()).rawPath }.getOrNull() ?: return null
            val prefix = "/$REPOSITORY_OWNER/$REPOSITORY_NAME/releases/tag/".lowercase(Locale.ROOT)
            if (!path.lowercase(Locale.ROOT).startsWith(prefix)) return null
            val rawTag = path.substring(prefix.length).trim('/')
            if (rawTag.isEmpty() || '/' in rawTag) return null
            val tagName = runCatching { URLDecoder.decode(rawTag, Charsets.UTF_8.name()) }.getOrNull()?.trim().orEmpty()
            val parsed = AppVersion.parse(tagName) ?: return null
            if (parsed.preRelease.isNotEmpty()) return null
            return ReleaseInfo(
                tagName = tagName,
                version = tagName.removePrefix("v").removePrefix("V").trim(),
                title = tagName,
                notes = "GitHub 接口当前受访问次数限制，已通过发布页核对版本号；完整更新说明与安装包请前往发布页查看。",
                publishedAt = "",
                htmlUrl = location.trim(),
                apkAsset = null,
            )
        }

        fun parseRelease(jsonText: String): ReleaseInfo {
            val root = JSONObject(jsonText)
            require(!root.optBoolean("draft", false)) { "线上版本为草稿，已忽略" }
            require(!root.optBoolean("prerelease", false)) { "线上版本为预发布版，当前仅检查正式版" }
            val tagName = root.stringOrDefault("tag_name").trim()
            require(tagName.isNotEmpty()) { "线上版本缺少标签信息" }
            val parsed = AppVersion.parse(tagName)
                ?: throw IllegalArgumentException("无法解析线上版本号：$tagName")
            val version = tagName.removePrefix("v").removePrefix("V").trim()
            require(parsed.preRelease.isEmpty()) { "线上版本为预发布版（$tagName），当前仅检查正式版" }

            val rawHtmlUrl = root.stringOrDefault("html_url").trim()
            val htmlUrl = when {
                rawHtmlUrl.isEmpty() -> RELEASES_PAGE_URL
                isAllowedGitHubUrl(rawHtmlUrl) -> rawHtmlUrl
                else -> throw IllegalArgumentException("发布页链接来源不受信任")
            }

            val assets = buildList {
                val array = root.optJSONArray("assets") ?: return@buildList
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val name = item.stringOrDefault("name").trim()
                    val url = item.stringOrDefault("browser_download_url").trim()
                    val size = item.optLong("size", 0L).coerceAtLeast(0L)
                    if (name.endsWith(".apk", ignoreCase = true) && isAllowedGitHubUrl(url)) {
                        add(ReleaseAsset(name = name, downloadUrl = url, sizeBytes = size))
                    }
                }
            }
            val preferredApk = assets.firstOrNull { it.name.contains("arm64-v8a", ignoreCase = true) }
                ?: assets.firstOrNull()

            val title = root.stringOrDefault("name").trim().ifEmpty { tagName }
            val rawNotes = root.stringOrDefault("body").trim()
            val notes = if (rawNotes.length > MAX_NOTES_CHARS) {
                rawNotes.take(MAX_NOTES_CHARS).trimEnd() + "\n…（完整说明请前往发布页查看）"
            } else rawNotes
            val publishedAt = root.stringOrDefault("published_at").trim()

            return ReleaseInfo(
                tagName = tagName,
                version = version,
                title = title,
                notes = notes,
                publishedAt = publishedAt,
                htmlUrl = htmlUrl,
                apkAsset = preferredApk,
            )
        }
    }
}
