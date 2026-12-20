package com.localcomic.app.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.localcomic.app.data.Comic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * 一次阅读会话：持有压缩包 / PDF 句柄，负责取页面图。
 *
 * 这里集中处理「上下滚动黑屏」的几个根因：
 * 1. 位图按屏幕宽度降采样，长条图（webtoon）按块切分，避免一次分配几十 MB 直接 OOM；
 * 2. 位图进 LruCache（按字节计），不手工 recycle，避免刚显示就被回收成黑块；
 * 3. 单线程解码（PdfRenderer / ZipFile 都不是线程安全的），失败返回 null 由界面兜底占位。
 */
class ComicSession internal constructor(
    context: Context,
    val comic: Comic,
    val doc: ComicDoc
) {
    private val appContext = context.applicationContext

    private var zipFile: ZipFile? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdfFd: ParcelFileDescriptor? = null
    private val lock = Any()

    /** 文件夹型漫画里，来自各个 cbz 的压缩包句柄（按 cbz 的 uri 缓存） */
    private val innerZips = HashMap<String, ZipFile>()

    private val ratios = java.util.concurrent.ConcurrentHashMap<Int, Float>()

    val pageCount: Int get() = doc.pageCount
    val chapters: List<ComicChapter> get() = doc.chapters

    fun chapterTitle(index: Int): String =
        chapters.getOrNull(index)?.title?.takeIf { it.isNotBlank() } ?: "全一话"

    fun chapterOf(page: Int): Int = doc.chapterOf(page)

    fun chapterStart(index: Int): Int = chapters.getOrNull(index)?.start ?: 0

    fun chapterEnd(index: Int): Int = chapters.getOrNull(index)?.end ?: pageCount

    /** 打开压缩包 / PDF 句柄 */
    fun attach() {
        when (doc.type) {
            ComicType.ZIP -> runCatching {
                zipFile = ZipFile(ComicSource.cacheZip(appContext, comic))
            }
            ComicType.PDF -> runCatching {
                val fd = appContext.contentResolver
                    .openFileDescriptor(Uri.parse(comic.uri), "r")
                if (fd != null) {
                    pdfFd = fd
                    pdfRenderer = PdfRenderer(fd)
                }
            }
            else -> Unit
        }
    }

    fun close() {
        synchronized(lock) {
            runCatching { zipFile?.close() }
            innerZips.values.forEach { runCatching { it.close() } }
            innerZips.clear()
            runCatching { pdfRenderer?.close() }
            runCatching { pdfFd?.close() }
            zipFile = null
            pdfRenderer = null
            pdfFd = null
        }
    }

    /** 预读一话所有页的宽高比（滚动时才能先把占位高度算准，不跳动） */
    fun prepareChapter(index: Int) {
        val c = chapters.getOrNull(index) ?: return
        prepareRange(c.start, c.end)
    }

    /**
     * 预读 [from] 到 [to] 这些页的宽高比。返回本次新读到多少页。
     *
     * 分成小段调用，是为了「先加载一部分就显示」：开一本书只要先读前几页的尺寸
     * 就能把画面放出来，剩下的在后面慢慢补，用户不用盯着转圈等整话。
     */
    fun prepareRange(from: Int, to: Int): Int {
        var n = 0
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(pageCount)
        var p = start
        while (p < end) {
            if (ratios.containsKey(p)) { p++; continue }
            val b = boundsOf(p)
            if (b != null && b[0] > 0 && b[1] > 0) {
                ratios[p] = b[1].toFloat() / b[0]
                n++
            }
            p++
        }
        return n
    }

    fun ratio(page: Int): Float = ratios[page] ?: 1.45f

    fun hasRatio(page: Int): Boolean = ratios.containsKey(page)

    fun decode(page: Int, viewWidth: Int, tile: Int = 0, tiles: Int = 1): Bitmap? {
        if (page !in 0 until pageCount) return null
        val width = viewWidth.coerceAtLeast(120)
        synchronized(lock) {
            return runCatching {
                when (doc.type) {
                    ComicType.PDF -> renderPdf(page, width)
                    else -> {
                        val bytes = readBytes(doc.pages[page]) ?: return null
                        if (tiles <= 1) ComicSource.decodeSampled(bytes, width)
                        else decodeRegion(bytes, width, tile, tiles)
                    }
                }
            }.getOrNull()
        }
    }

    // ---------------- 句柄读取 ----------------

    private fun openStream(ref: PageRef): InputStream? = when (doc.type) {
        ComicType.ZIP -> {
            val zf = zipFile ?: return null
            val entry = zf.getEntry(ref.key) ?: return null
            zf.getInputStream(entry)
        }
        ComicType.FOLDER, ComicType.IMAGES, ComicType.MULTI -> {
            // 这一页来自文件夹里的某个 cbz
            if (ref.zipUri.isNotEmpty()) {
                val zf = innerZip(ref.zipUri) ?: return null
                val entry = zf.getEntry(ref.key) ?: return null
                zf.getInputStream(entry)
            } else {
                appContext.contentResolver.openInputStream(Uri.parse(ref.key))
            }
        }
        ComicType.PDF -> null
    }

    /** 打开（并缓存）文件夹里 cbz 的句柄 */
    private fun innerZip(uri: String): ZipFile? = synchronized(lock) {
        innerZips[uri]?.let { return it }
        val zf = runCatching {
            ZipFile(ComicSource.cacheZip(appContext, uri, 0L))
        }.getOrNull() ?: return null
        innerZips[uri] = zf
        zf
    }

    private fun readBytes(ref: PageRef): ByteArray? = runCatching {
        openStream(ref)?.use { it.readBytes() }
    }.getOrNull()

    /**
     * 读一页的原始宽高。和 [decode] 共用一把锁：`PdfRenderer` / `ZipFile` 不能并发访问，
     * 进度条跳页时预读尺寸与界面解码同时发生，不加锁会让某一页直接返回 null 变成空白。
     */
    private fun boundsOf(page: Int): IntArray? = synchronized(lock) {
        if (doc.type == ComicType.PDF) {
            val r = pdfRenderer ?: return@synchronized null
            val p = runCatching { r.openPage(page) }.getOrNull() ?: return@synchronized null
            return@synchronized try {
                intArrayOf(p.width, p.height)
            } finally {
                p.close()
            }
        }
        val ref = doc.pages.getOrNull(page) ?: return@synchronized null
        return@synchronized runCatching {
            openStream(ref)?.use { ins ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(ins, null, o)
                if (o.outWidth > 0 && o.outHeight > 0) intArrayOf(o.outWidth, o.outHeight) else null
            }
        }.getOrNull()
    }

    /** 长条图：只解码其中一块，宽按屏幕缩小 */
    private fun decodeRegion(bytes: ByteArray, viewWidth: Int, tile: Int, tiles: Int): Bitmap? {
        var decoder: BitmapRegionDecoder? = null
        try {
            decoder = runCatching {
                BitmapRegionDecoder.newInstance(ByteArrayInputStream(bytes), false)
            }.getOrNull()
            if (decoder == null) return ComicSource.decodeSampled(bytes, viewWidth)

            val w = decoder.width
            val h = decoder.height
            val top = (h.toLong() * tile / tiles).toInt().coerceIn(0, h - 1)
            val bottom = (h.toLong() * (tile + 1) / tiles).toInt().coerceIn(top + 1, h)

            var sample = 1
            while (w / (sample * 2) >= viewWidth) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            return decoder.decodeRegion(Rect(0, top, w, bottom), opts)
        } catch (e: Throwable) {
            return ComicSource.decodeSampled(bytes, viewWidth)
        } finally {
            runCatching { decoder?.recycle() }
        }
    }

    private fun renderPdf(page: Int, viewWidth: Int): Bitmap? {
        val r = pdfRenderer ?: return null
        val p = runCatching { r.openPage(page) }.getOrNull() ?: return null
        return try {
            val maxH = 4096f
            var scale = viewWidth.toFloat() / p.width
            if (p.height * scale > maxH) scale = maxH / p.height
            val w = (p.width * scale).toInt().coerceAtLeast(1)
            val h = (p.height * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            bmp.eraseColor(android.graphics.Color.WHITE)
            p.render(
                bmp, null,
                Matrix().apply { setScale(scale, scale) },
                PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
            )
            bmp
        } finally {
            p.close()
        }
    }

    companion object {
        /** 单块的高度上限（相对屏幕宽度的倍数）：超过就切成多块渲染 */
        const val MAX_TILE_RATIO = 2.6f
    }
}

/** 会话 + 位图缓存 */
object ComicStore {

    private var current: ComicSession? = null

    private val maxCacheKb: Int = (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt()

    private val cache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    suspend fun open(context: Context, comic: Comic): ComicSession = withContext(Dispatchers.IO) {
        current?.takeIf { it.comic.id == comic.id }?.let { return@withContext it }
        close()
        val doc = ComicSource.docOf(context, comic)
        val session = ComicSession(context, comic, doc)
        session.attach()
        current = session
        session
    }

    fun close() {
        current?.close()
        current = null
        cache.evictAll()
    }

    /** 取一页（块），带缓存；在 IO 线程调用 */
    fun bitmap(
        session: ComicSession,
        page: Int,
        viewWidth: Int,
        tile: Int = 0,
        tiles: Int = 1
    ): Bitmap? {
        val width = viewWidth.coerceAtLeast(120)
        val key = "${session.comic.id}:$page:$tile/$tiles@${width / 24}"
        cache.get(key)?.let { return it }
        val bmp = session.decode(page, width, tile, tiles) ?: return null
        cache.put(key, bmp)
        return bmp
    }

    fun prefetch(session: ComicSession, page: Int, viewWidth: Int, tile: Int, tiles: Int) {
        if (page < 0 || page >= session.pageCount) return
        bitmap(session, page, viewWidth, tile, tiles)
    }
}
