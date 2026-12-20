package com.localcomic.app.comic

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import com.localcomic.app.data.Comic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 书架封面缓存：内存 → 磁盘（缩略图 jpg）→ 现解码。
 *
 * 磁盘这一层很关键：以前每次启动都要把每本书的第一页重新解一遍，封面自然慢；
 * 现在缩略图落盘，第二次打开是直接读一张几十 KB 的小图。
 *
 * 同时限制同时解码的数量：快速滑动时几十个 item 一起要封面，全挤在 IO 线程里
 * 只会互相拖慢，这里最多 3 张并行，屏幕上的先出。
 */
object CoverCache {

    private const val VERSION = 2
    private const val MAX_FILES = 600

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 10).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val gate = Semaphore(3)

    private fun keyOf(comic: Comic): String = "${comic.id}|${comic.modifiedAt}|$VERSION"

    private fun dir(context: Context): File =
        File(context.cacheDir, "covers").apply { if (!exists()) mkdirs() }

    private fun fileOf(context: Context, comic: Comic): File =
        File(dir(context), ComicSource.md5(keyOf(comic)) + ".jpg")

    suspend fun get(context: Context, comic: Comic): Bitmap? = withContext(Dispatchers.IO) {
        val key = keyOf(comic)
        cache.get(key)?.let { return@withContext it }

        val file = fileOf(context, comic)
        if (file.exists() && file.length() > 0) {
            val saved = runCatching { ComicSource.decodeSampled(file.readBytes(), 360) }.getOrNull()
            if (saved != null) {
                cache.put(key, saved)
                return@withContext saved
            }
            runCatching { file.delete() }
        }

        val bmp = gate.withPermit { ComicSource.quickCover(context, comic, 360) }
            ?: return@withContext null
        cache.put(key, bmp)
        save(context, file, bmp)
        bmp
    }

    private fun save(context: Context, file: File, bmp: Bitmap) {
        runCatching {
            file.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, out) }
        }
        prune(context)
    }

    /** 缩略图太多时按修改时间删掉最旧的，避免缓存无限涨 */
    private fun prune(context: Context) {
        runCatching {
            val files = dir(context).listFiles() ?: return
            if (files.size <= MAX_FILES) return
            files.sortedBy { it.lastModified() }
                .take(files.size - MAX_FILES)
                .forEach { it.delete() }
        }
    }

    fun clear() = cache.evictAll()
}
