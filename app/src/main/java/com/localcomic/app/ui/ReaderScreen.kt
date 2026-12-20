package com.localcomic.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.localcomic.app.comic.ComicSession
import com.localcomic.app.comic.ComicStore
import com.localcomic.app.data.Comic
import com.localcomic.app.data.ReadMode
import com.localcomic.app.data.ReaderSettings
import com.localcomic.app.util.Txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlin.math.ceil

/** 滚动时的渲染单元：一页图，或长条图切出来的一块 */
private data class PageItem(
    val page: Int,
    val tile: Int,
    val tiles: Int,
    val ratio: Float
)

/** 打开一话时先读这么多页的尺寸，够了就把画面放出来，剩下的后面补 */
private const val FIRST_WINDOW = 4

@Composable
fun ComicReaderScreen(
    comic: Comic,
    settings: ReaderSettings,
    onSettings: (ReaderSettings) -> Unit,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onProgress: (chapter: Int, page: Int, progress: Float, pageCount: Int, chapterCount: Int) -> Unit
) {
    val context = LocalContext.current
    var session by remember(comic.id) { mutableStateOf<ComicSession?>(null) }
    var error by remember(comic.id) { mutableStateOf<String?>(null) }

    ReaderImmersive()

    // 退出阅读页时不关会话、不清位图缓存：同一本漫画再次打开直接沿用上次的清单、宽高和已解码页面，
    // 不用从头再读一遍。换看另一本时 ComicStore.open() 会自己关旧会话并清缓存。

    LaunchedEffect(comic.id) {
        runCatching { ComicStore.open(context, comic) }
            .onSuccess {
                session = it
                if (it.pageCount == 0) error = "这里没有找到图片"
            }
            .onFailure { error = it.message ?: "打不开这本漫画" }
    }

    Box(Modifier.fillMaxSize().background(ReaderBg)) {
        val s = session
        when {
            error != null -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("打不开这本漫画", color = Color(0xFFEDEDED), fontSize = 15.sp)
                Text(
                    error ?: "", color = ReaderTextSub, fontSize = 11.5.sp,
                    modifier = Modifier.padding(horizontal = 30.dp, vertical = 8.dp)
                )
                TextButton(onClick = onBack) { Text("返回", color = Accent) }
            }

            s == null -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Accent
                )
                Spacer(Modifier.height(10.dp))
                Text("正在读取画面…", color = ReaderTextSub, fontSize = 12.sp)
            }

            else -> ReaderBody(
                comic = comic,
                session = s,
                settings = settings,
                onSettings = onSettings,
                onBack = onBack,
                onToggleFavorite = onToggleFavorite,
                onProgress = onProgress
            )
        }
    }
}

@Composable
private fun ReaderBody(
    comic: Comic,
    session: ComicSession,
    settings: ReaderSettings,
    onSettings: (ReaderSettings) -> Unit,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onProgress: (chapter: Int, page: Int, progress: Float, pageCount: Int, chapterCount: Int) -> Unit
) {
    val chapterCount = session.chapters.size.coerceAtLeast(1)
    var chapter by remember(comic.id) {
        mutableIntStateOf(comic.chapterIndex.coerceIn(0, chapterCount - 1))
    }
    var pageInChapter by remember(comic.id) { mutableIntStateOf(comic.pageIndex.coerceAtLeast(0)) }
    var currentPage by remember(comic.id) { mutableIntStateOf(session.chapterStart(chapter) + pageInChapter) }
    var menu by remember { mutableStateOf(false) }
    var showCatalog by remember { mutableStateOf(false) }
    var ready by remember(comic.id) { mutableIntStateOf(-1) }
    var seekTick by remember(comic.id) { mutableIntStateOf(0) }
    var ratioTick by remember(comic.id) { mutableIntStateOf(0) }

    val widthPx = with(LocalDensity.current) {
        LocalConfiguration.current.screenWidthDp.dp.roundToPx()
    }

    val startGlobal = session.chapterStart(chapter) + pageInChapter

    // 先读落点附近几页的尺寸就把画面放出来，剩下的在后台一页页补 —— 不用等整话都读完才显示。
    // 只以 chapter 为键：同一话内拖动进度条不打断后台续扫，由下面那个 effect 单独补落点周围。
    LaunchedEffect(chapter) {
        val start = session.chapterStart(chapter)
        val end = session.chapterEnd(chapter)
        val anchor = (start + pageInChapter).coerceIn(start, (end - 1).coerceAtLeast(start))
        val firstN = withContext(Dispatchers.IO) {
            session.prepareRange(anchor, minOf(anchor + FIRST_WINDOW, end))
        }
        ready = chapter
        if (firstN > 0) ratioTick++
        // 落点往后先补完，再回头补前面；长条本一话几百页时，越靠前的页越先有真实高度。
        var p = anchor
        while (p < end) {
            val n = withContext(Dispatchers.IO) {
                session.prepareRange(p, minOf(p + 6, end))
            }
            p += 6
            if (n > 0) ratioTick++
            yield()
        }
        p = start
        while (p < anchor) {
            val n = withContext(Dispatchers.IO) {
                session.prepareRange(p, minOf(p + 6, anchor))
            }
            p += 6
            if (n > 0) ratioTick++
            yield()
        }
    }

    // 进度条跳页 / 目录跳章：只补目标页附近几页的尺寸，不把整话的扫描从头重来。
    // 同一话内跳页不清 ready（清了以后 chapter 没变，上面的 effect 不会重跑，会一直转圈）。
    LaunchedEffect(chapter, seekTick) {
        if (seekTick == 0) return@LaunchedEffect
        val start = session.chapterStart(chapter)
        val end = session.chapterEnd(chapter)
        val target = (start + pageInChapter).coerceIn(start, (end - 1).coerceAtLeast(start))
        val n = withContext(Dispatchers.IO) {
            session.prepareRange(target, minOf(target + FIRST_WINDOW, end))
        }
        if (n > 0) ratioTick++
    }

    val items = remember(chapter, ready, ratioTick) {
        buildItems(session, chapter)
    }

    val mode = settings.readMode

    // 进度保存 + 当前页附近先加载：尺寸就近补齐，后面两页先解码，滑下去就是成品
    LaunchedEffect(currentPage, chapter) {
        val start = session.chapterStart(chapter)
        pageInChapter = (currentPage - start).coerceAtLeast(0)
        onProgress(
            chapter,
            pageInChapter,
            (currentPage + 1f) / session.pageCount.coerceAtLeast(1),
            session.pageCount,
            session.chapters.size
        )
        withContext(Dispatchers.IO) {
            session.prepareRange(currentPage, minOf(currentPage + 3, session.chapterEnd(chapter)))
        }
        // 让正在看的这几页先把图解出来，再预取下一页；否则预取会抢在眼前页前面
        delay(160)
        withContext(Dispatchers.IO) {
            items.filter { it.page == currentPage + 1 }.forEach { next ->
                ComicStore.prefetch(session, next.page, widthPx, next.tile, next.tiles)
            }
        }
    }

    fun goChapter(index: Int) {
        val target = index.coerceIn(0, chapterCount - 1)
        if (target == chapter) return
        chapter = target
        val start = session.chapterStart(target)
        pageInChapter = 0
        currentPage = start
        ready = -1
        seekTick++
    }

    Box(Modifier.fillMaxSize()) {
        if (ready != chapter) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Accent
                )
            }
        } else if (mode == ReadMode.VERTICAL) {
            key(chapter, seekTick) {
                VerticalReader(
                    session = session,
                    items = items,
                    widthPx = widthPx,
                    startPage = startGlobal,
                    jumpTick = seekTick,
                    hasNextChapter = chapter < chapterCount - 1,
                    onPage = { currentPage = it },
                    onNextChapter = { goChapter(chapter + 1) },
                    onTap = { menu = !menu }
                )
            }
        } else {
            key(chapter, seekTick) {
                HorizontalReader(
                    session = session,
                    items = items,
                    widthPx = widthPx,
                    startPage = startGlobal,
                    onPage = { currentPage = it },
                    onTap = { menu = !menu }
                )
            }
        }

        if (menu) {
            ReaderMenu(
                comic = comic,
                session = session,
                chapter = chapter,
                currentPage = currentPage,
                mode = mode,
                onBack = onBack,
                onToggleFavorite = onToggleFavorite,
                onToggleMode = {
                    onSettings(
                        settings.copy(
                            readMode = if (mode == ReadMode.VERTICAL) ReadMode.HORIZONTAL
                            else ReadMode.VERTICAL
                        )
                    )
                    menu = false
                },
                onPrevChapter = { goChapter(chapter - 1) },
                onNextChapter = { goChapter(chapter + 1) },
                onCatalog = {
                    menu = false
                    showCatalog = true
                },
                onSeek = { global ->
                    // 同一话内跳页不能把 ready 清掉：chapter 没变时重载 effect 不会重跑，
                    // 之前就是这样一拖进度条（尤其拖到最后一页）就一直转圈「正在读取画面…」。
                    val target = global.coerceIn(0, (session.pageCount - 1).coerceAtLeast(0))
                    val ch = session.chapterOf(target)
                    if (ch != chapter) {
                        chapter = ch
                        ready = -1
                    }
                    pageInChapter = (target - session.chapterStart(ch)).coerceAtLeast(0)
                    currentPage = target
                    seekTick++
                    menu = false
                }
            )
        }

        if (showCatalog) {
            CatalogSheet(
                session = session,
                current = chapter,
                onClose = { showCatalog = false },
                onPick = { index ->
                    showCatalog = false
                    goChapter(index)
                }
            )
        }
    }
}

/** 按页宽高比切块：普通页一块，长条图切成多块，避免一次解码几十 MB 卡成黑屏 */
private fun buildItems(session: ComicSession, chapter: Int): List<PageItem> {
    val c = session.chapters.getOrNull(chapter) ?: return emptyList()
    val out = ArrayList<PageItem>()
    for (p in c.start until c.end) {
        val r = session.ratio(p).coerceIn(0.25f, 40f)
        val tiles = ceil(r / ComicSession.MAX_TILE_RATIO).toInt().coerceIn(1, 8)
        repeat(tiles) { t ->
            out.add(PageItem(p, t, tiles, r / tiles))
        }
    }
    return out
}

@Composable
private fun VerticalReader(
    session: ComicSession,
    items: List<PageItem>,
    widthPx: Int,
    startPage: Int,
    jumpTick: Int,
    hasNextChapter: Boolean,
    onPage: (Int) -> Unit,
    onNextChapter: () -> Unit,
    onTap: () -> Unit
) {
    val listState = rememberLazyListState()
    var landedTick by remember(session.comic.id) { mutableIntStateOf(-1) }

    // 落点对齐：以「全局页号」找块。列表会随着宽高比补到、长图切块数变化而重建，
    // 所以每次 items 变了都按新下标重新对齐目标页，直到这次跳页真正落稳；
    // 落稳之后不再抢滚动，后面继续补尺寸时靠稳定的 item key 锚住当前页。
    LaunchedEffect(items, jumpTick, startPage) {
        if (items.isEmpty() || landedTick == jumpTick) return@LaunchedEffect
        val idx = items.indexOfFirst { it.page == startPage && it.tile == 0 }
        if (idx >= 0) {
            listState.scrollToItem(idx)
            landedTick = jumpTick
            onPage(startPage)
        }
    }

    // 落稳前不上报页码，避免列表还在第 0 项时把目标页码冲回 0。
    // 页码从可见项的 key（"页:块"）里解析，而不是拿下标去新 items 里查 ——
    // items 刚重建时下标可能还是旧的，按 key 读到的始终是屏幕上真正显示的那一页。
    //
    // 滑到底时不能只取第一个可见项：最后一页常常比屏幕矮（或刚好铺满），
    // 列表滚到底后上一页会露出一小条成为第一项，页码就会永远停在倒数第二页
    // （比如显示着第 27 页却写着 26/27、96%，让人以为最后一页没加载、也滑不动了）。
    // 到底后改取最后一个带页码的可见项；没到底时仍按最上面那页算。
    LaunchedEffect(listState, jumpTick) {
        snapshotFlow {
            val landed = landedTick == jumpTick
            val key = if (!landed) null else {
                val keys = listState.layoutInfo.visibleItemsInfo
                    .mapNotNull { it.key as? String }
                    .filter { it.substringBefore(':').toIntOrNull() != null }
                if (!listState.canScrollForward) keys.lastOrNull() else keys.firstOrNull()
            }
            landed to key
        }.collect { (landed, key) ->
            if (landed && key != null) {
                key.substringBefore(':').toIntOrNull()?.let { onPage(it) }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures { onTap() }
            }
    ) {
        // key 不带 tiles：宽高比补到后长图被切成更多块，第一块的 key 保持稳定，
        // LazyColumn 才能锚在这页上，不会被前面多出来的块把画面顶到别的页。
        itemsIndexed(items, key = { _, it -> "${it.page}:${it.tile}" }) { _, item ->
            PageView(session, item, widthPx, Modifier.fillMaxWidth())
        }
        if (hasNextChapter) {
            item(key = "next-chapter") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .clickable { onNextChapter() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("下一话", color = Accent, fontSize = 13.sp)
                }
            }
        }
        item(key = "footer") { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun HorizontalReader(
    session: ComicSession,
    items: List<PageItem>,
    widthPx: Int,
    startPage: Int,
    onPage: (Int) -> Unit,
    onTap: () -> Unit
) {
    val pageItems = remember(items) { items.filter { it.tile == 0 }.sortedBy { it.page } }
    val initial = remember(pageItems, startPage) {
        pageItems.indexOfFirst { it.page == startPage }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(
        initialPage = initial,
        pageCount = { pageItems.size }
    )
    LaunchedEffect(pagerState.currentPage, pageItems) {
        pageItems.getOrNull(pagerState.currentPage)?.let { onPage(it.page) }
    }

    HorizontalPager(
        state = pagerState,
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onTap() } }
    ) { index ->
        val item = pageItems.getOrNull(index) ?: return@HorizontalPager
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            PageView(
                session = session,
                item = item.copy(tile = 0, tiles = 1),
                widthPx = widthPx,
                modifier = Modifier.fillMaxSize(),
                fitHeight = true
            )
        }
    }
}

@Composable
private fun PageView(
    session: ComicSession,
    item: PageItem,
    widthPx: Int,
    modifier: Modifier = Modifier,
    fitHeight: Boolean = false
) {
    val bmp by produceState<Bitmap?>(null, item.page, item.tile, item.tiles, widthPx) {
        value = withContext(Dispatchers.IO) {
            ComicStore.bitmap(session, item.page, widthPx, item.tile, item.tiles)
        }
    }

    val ratio by animateFloatAsState(if (bmp != null) 1f else 0f, tween(140), label = "page")

    Box(
        modifier = modifier
            .then(
                if (fitHeight) Modifier else Modifier.aspectRatio(1f / item.ratio.coerceAtLeast(0.05f))
            )
            .background(if (bmp != null) PageBg else PageSkeleton),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = ratio },
                contentScale = if (fitHeight) ContentScale.Fit else ContentScale.FillWidth
            )
        }
    }
}

/** 阅读菜单：顶栏 + 底部（上一话 / 目录 / 下一话 + 总进度条） */
@Composable
private fun ReaderMenu(
    comic: Comic,
    session: ComicSession,
    chapter: Int,
    currentPage: Int,
    mode: ReadMode,
    onBack: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleMode: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onCatalog: () -> Unit,
    onSeek: (Int) -> Unit
) {
    var slider by remember(currentPage) { mutableFloatStateOf(currentPage.toFloat()) }
    val total = session.pageCount.coerceAtLeast(1)

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(ReaderBar)
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, "返回", tint = Color(0xFFEDEDED))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    comic.title, color = Color(0xFFEDEDED), fontSize = 14.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    session.chapterTitle(chapter), color = ReaderTextSub, fontSize = 10.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onToggleMode) {
                Icon(
                    if (mode == ReadMode.VERTICAL) Icons.Rounded.SwapVert else Icons.Rounded.SwapHoriz,
                    "切换阅读方向",
                    tint = Color(0xFFEDEDED)
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    if (comic.favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    "收藏",
                    tint = if (comic.favorite) Color(0xFFE2685F) else Color(0xFFEDEDED)
                )
            }
        }

        Spacer(Modifier.weight(1f))

        Column(
            Modifier
                .fillMaxWidth()
                .background(ReaderBar)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "${Txt.percentText((currentPage + 1f) / total)}",
                    color = ReaderTextSub, fontSize = 10.5.sp
                )
                ReaderSeekBar(
                    value = slider,
                    max = total,
                    onValueChange = { slider = it },
                    onFinished = { onSeek(slider.toInt()) },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp)
                )
                Text(
                    "${currentPage + 1}/$total",
                    color = ReaderTextSub, fontSize = 10.5.sp
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onPrevChapter) {
                    Text("上一话", color = Color(0xFFCFCFCF), fontSize = 12.5.sp)
                }
                TextButton(onClick = onCatalog) {
                    Icon(
                        Icons.Rounded.Menu, null,
                        tint = Color(0xFFCFCFCF), modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.size(5.dp))
                    Text("目录", color = Color(0xFFCFCFCF), fontSize = 12.5.sp)
                }
                TextButton(onClick = onNextChapter) {
                    Text("下一话", color = Color(0xFFCFCFCF), fontSize = 12.5.sp)
                }
            }
        }
    }
}

/**
 * 阅读进度条：一条 8dp 的圆头轨道 + 一个 20dp 的圆形滑块。
 * 不用 Material 的胶囊形滑块（又高又厚，像贴了个按钮），也不做细线 ——
 * 轨道要够粗、看得见已读部分，滑块就是个规规矩矩的圆。
 */
@Composable
private fun ReaderSeekBar(
    value: Float,
    max: Int,
    onValueChange: (Float) -> Unit,
    onFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val range = (max - 1).coerceAtLeast(1).toFloat()
    val thumbPx = with(LocalDensity.current) { 20.dp.toPx() }
    val trackPx = with(LocalDensity.current) { 8.dp.toPx() }
    var width by remember { mutableIntStateOf(0) }

    fun valueAt(x: Float): Float {
        if (width <= 0) return value
        val usable = (width - thumbPx).coerceAtLeast(1f)
        val f = ((x - thumbPx / 2f) / usable).coerceIn(0f, 1f)
        return f * range
    }

    Box(
        modifier
            .height(30.dp)
            .onSizeChanged { width = it.width }
            .pointerInput(range, width) {
                // 一个手势循环同时处理「点一下就跳」和「按住拖动」，
                // 拖的时候只更新位置，松手才真正跳页，不会一路解码一路跳。
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onValueChange(valueAt(down.position.x))
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        onValueChange(valueAt(change.position.x))
                        change.consume()
                    }
                    onFinished()
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = thumbPx / 2f
            val th = trackPx
            val cy = size.height / 2f
            val frac = if (range <= 0f) 0f else (value / range).coerceIn(0f, 1f)
            val x = r + (size.width - 2 * r) * frac

            drawRoundRect(
                color = Color(0x40FFFFFF),
                topLeft = Offset(0f, cy - th / 2f),
                size = Size(size.width, th),
                cornerRadius = CornerRadius(th / 2f)
            )
            drawRoundRect(
                color = Accent,
                topLeft = Offset(0f, cy - th / 2f),
                size = Size(x.coerceAtLeast(th / 2f), th),
                cornerRadius = CornerRadius(th / 2f)
            )
            drawCircle(color = Accent, radius = r, center = Offset(x, cy))
        }
    }
}

/** 目录：话列表 */
@Composable
private fun CatalogSheet(
    session: ComicSession,
    current: Int,
    onClose: () -> Unit,
    onPick: (Int) -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .clickable { onClose() }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = 90.dp, bottom = 40.dp)
                .padding(horizontal = 16.dp)
                .background(Color(0xFF17171C), RoundedCornerShape(16.dp))
                .pointerInput(Unit) { detectTapGestures { } }
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "目录 · 共 ${session.chapters.size} 话",
                    color = Color(0xFFEDEDED), fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "关闭", color = ReaderTextSub, fontSize = 12.sp,
                    modifier = Modifier
                        .clickable { onClose() }
                        .padding(6.dp)
                )
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(session.chapters.size) { index ->
                    val c = session.chapters[index]
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onPick(index) }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            c.title,
                            color = if (index == current) Accent else Color(0xFFD6D6D6),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "${c.count} 页",
                            color = ReaderTextSub,
                            fontSize = 10.5.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderImmersive() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = view.context.findActivityWindow()?.window
        val controller = window?.let { WindowInsetsControllerCompat(it, view) }
        controller?.let {
            it.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private fun Context.findActivityWindow(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
