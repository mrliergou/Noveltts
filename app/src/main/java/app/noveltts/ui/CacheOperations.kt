package app.noveltts.ui

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.noveltts.data.cache.AudioCache
import app.noveltts.data.cache.CacheManager
import app.noveltts.data.cache.CacheUsage
import app.noveltts.ui.common.formatSize
import java.io.File

internal class CacheOperations(
    private val application: Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: UiStateAccess<CacheUiState>,

) {

    fun refreshCacheUsage() {
        scope.launch {
            val usage = withContext(Dispatchers.IO) { CacheManager.stats(cacheDirectory()) }
            _uiState.update { it.copy(cacheBytes = usage.bytes, cacheFileCount = usage.fileCount, cacheHits = AudioCache.metrics(File(cacheDirectory(), AudioCache.DIR_NAME)).hits, cacheMisses = AudioCache.metrics(File(cacheDirectory(), AudioCache.DIR_NAME)).misses) }
        }
    }

    suspend fun cacheUsage(): CacheUsage = withContext(Dispatchers.IO) { CacheManager.stats(cacheDirectory()) }

    fun clearCache() {
        scope.launch {
            val removed = withContext(Dispatchers.IO) { CacheManager.clear(cacheDirectory()) }
            val left = withContext(Dispatchers.IO) { CacheManager.stats(cacheDirectory()) }
            val message = if (removed.fileCount == 0) {
                "缓存目录里没有可清理的 mp3 / pcm / tmp 文件。"
            } else {
                "已清理 " + formatSize(removed.bytes) + "，共 " + removed.fileCount + " 个文件。"
            }
            _uiState.update {
                it.copy(
                    cacheBytes = left.bytes,
                    cacheFileCount = left.fileCount,
                    statusMessage = message,
                )
            }
        }
    }

    private fun cacheDirectory(): File = application.cacheDir

}
