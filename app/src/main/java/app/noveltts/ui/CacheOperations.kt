package app.noveltts.ui

import android.app.Application
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.noveltts.data.cache.AudioCache
import app.noveltts.data.cache.CacheManager
import app.noveltts.ui.common.formatSize
import java.io.File

internal class CacheOperations(
    private val application: Application,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val _uiState: MutableStateFlow<MainUiState>,
) {

    fun refreshCacheUsage() {
        scope.launch {
            val (usage, metrics) = withContext(Dispatchers.IO) {
                val root = cacheDirectory()
                CacheManager.stats(root) to AudioCache.metrics(File(root, AudioCache.DIR_NAME))
            }
            _uiState.update { it.copy(cacheBytes = usage.bytes, cacheFileCount = usage.fileCount, cacheHits = metrics.hits, cacheMisses = metrics.misses) }
        }
    }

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
