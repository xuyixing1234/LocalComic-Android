package com.localcomic.app

import android.Manifest
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import com.localcomic.app.data.Comic
import com.localcomic.app.comic.ComicSource
import com.localcomic.app.data.Repo
import com.localcomic.app.ui.Accent
import com.localcomic.app.ui.BottomTabBar
import com.localcomic.app.ui.CardBg
import com.localcomic.app.ui.ComicGrid
import com.localcomic.app.ui.ComicReaderScreen
import com.localcomic.app.ui.EmptyHint
import com.localcomic.app.ui.HomeBg
import com.localcomic.app.ui.HomeTopBar
import com.localcomic.app.ui.ImportScreen
import com.localcomic.app.ui.LocalComicTheme
import com.localcomic.app.ui.Stroke
import com.localcomic.app.ui.TextMain
import com.localcomic.app.ui.TextSub
import com.localcomic.app.util.Txt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Repo.init(applicationContext)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.WHITE))

        setContent {
            LocalComicTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = HomeBg) {
                    App()
                }
            }
        }
    }
}

@Composable
private fun App() {
    val data by Repo.data.collectAsState()

    var tab by rememberSaveable { mutableStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var readingId by rememberSaveable { mutableStateOf<String?>(null) }
    var manage by remember { mutableStateOf<Comic?>(null) }
    var renameTarget by remember { mutableStateOf<Comic?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    LaunchedEffect(Unit) {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(perms)
    }

    // 启动后按当前规则静默重扫一遍：老版本按「一话一本」留下的记录会被合并 / 清掉，
    // 用户不用自己去点「扫描新增」。
    // 稍微等一下再扫：先把书架上那几个封面读出来，别让扫描的目录查询把 IO 抢满。
    var autoScanned by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(data.folderUri) {
        if (!autoScanned && data.folderUri != null) {
            autoScanned = true
            delay(1200)
            runCatching { Repo.scanFolder() }
        }
    }

    val all = remember(data.comics, data.sortMode, query) {
        val sorted = Txt.sortComics(data.comics, data.sortMode)
        if (query.isBlank()) sorted else Txt.search(sorted, query)
    }
    val favorites = remember(data.comics, data.sortMode, query) {
        val only = Txt.sortComics(data.comics.filter { it.favorite }, data.sortMode)
        if (query.isBlank()) only else Txt.search(only, query)
    }

    val reading = readingId?.let { id -> data.comics.firstOrNull { it.id == id } }

    if (reading != null) {
        BackHandler { readingId = null }
        ComicReaderScreen(
            comic = reading,
            settings = data.reader,
            onSettings = { Repo.setReader(it) },
            onBack = { readingId = null },
            onToggleFavorite = { Repo.toggleFavorite(reading.id) },
            onProgress = { chapter, page, progress, pages, chapters ->
                Repo.saveProgress(reading.id, chapter, page, progress, pages, chapters)
            }
        )
    } else {
        Scaffold(
            containerColor = HomeBg,
            topBar = {
                Column(Modifier.statusBarsPadding()) {
                    if (tab == 0) {
                        HomeTopBar(
                            query = query,
                            onQueryChange = { query = it },
                            sortMode = data.sortMode,
                            onSortModeChange = { Repo.setSortMode(it) }
                        )
                        if (query.isNotBlank()) {
                            Text(
                                "找到 ${all.size} 本",
                                color = TextSub,
                                fontSize = 11.5.sp,
                                modifier = Modifier.padding(start = 18.dp, bottom = 2.dp)
                            )
                        }
                    } else {
                        SimpleTopBar(if (tab == 1) "导入" else "收藏")
                    }
                }
            },
            bottomBar = {
                Column(Modifier.navigationBarsPadding()) {
                    BottomTabBar(selected = tab, onSelect = { tab = it })
                }
            }
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .background(HomeBg)
            ) {
                when (tab) {
                    0 -> if (all.isEmpty()) {
                        EmptyHint(
                            title = if (query.isBlank()) "书架还是空的" else "没有匹配的漫画",
                            subtitle = if (query.isBlank())
                                "去「导入」页选一个漫画文件夹，或者直接选 CBZ / PDF 文件"
                            else "换个关键词试试，搜索支持漫画名和文件夹名"
                        )
                    } else {
                        ComicGrid(
                            comics = all,
                            onOpen = { comic ->
                                Repo.openForRead(comic.id)
                                readingId = comic.id
                            },
                            onLongPress = { manage = it }
                        )
                    }

                    1 -> ImportScreen()

                    else -> if (favorites.isEmpty()) {
                        EmptyHint("还没有收藏", "阅读页右上角的爱心，或长按书架上的漫画都可以收藏")
                    } else {
                        ComicGrid(
                            comics = favorites,
                            onOpen = { comic ->
                                Repo.openForRead(comic.id)
                                readingId = comic.id
                            },
                            onLongPress = { manage = it }
                        )
                    }
                }
            }
        }
    }

    manage?.let { comic ->
        AlertDialog(
            onDismissRequest = { manage = null },
            containerColor = Color.White,
            title = {
                Text(
                    comic.title,
                    color = TextMain,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Column {
                    Text(
                        buildString {
                            append(comic.typeLabel)
                            if (comic.chapterCount > 0) append(" · ${comic.chapterCount} 话")
                            if (comic.pageCount > 0) append(" · ${comic.pageCount} 页")
                            append("\n已读 ${comic.readCount} 次")
                            if (comic.readProgress > 0.001f) {
                                append(" · 进度 ${Txt.percentText(comic.readProgress)}")
                            }
                            // 合并规则出问题时，这行能直接看出文件在哪一层
                            val path = ComicSource.uriPath(comic.uri)
                            if (path.isNotBlank()) {
                                append("\n")
                                append(path.substringAfter(':'))
                            }
                        },
                        color = TextSub,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(12.dp))
                    ManageRow(if (comic.favorite) "取消收藏" else "加入收藏") {
                        Repo.toggleFavorite(comic.id)
                        manage = null
                    }
                    ManageRow("修改标题") {
                        manage = null
                        renameTarget = comic
                    }
                    ManageRow("清空阅读进度") {
                        Repo.updateComic(comic.id) {
                            it.copy(chapterIndex = 0, pageIndex = 0, readProgress = 0f)
                        }
                        manage = null
                    }
                    ManageRow("从书架移除", danger = true) {
                        Repo.deleteComic(comic.id)
                        manage = null
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { manage = null }) {
                    Text("关闭", color = TextSub, fontSize = 13.sp)
                }
            }
        )
    }

    renameTarget?.let { comic ->
        var name by remember(comic.id) { mutableStateOf(comic.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = Color.White,
            title = { Text("修改标题", fontSize = 15.sp, color = TextMain) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val t = name.trim()
                    if (t.isNotEmpty()) {
                        Repo.updateComic(comic.id) { it.copy(title = t) }
                    }
                    renameTarget = null
                }) { Text("保存", color = Accent, fontSize = 13.sp) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("取消", color = TextSub, fontSize = 13.sp)
                }
            }
        )
    }
}

@Composable
private fun ManageRow(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text = label,
        color = if (danger) Color(0xFFD9534F) else TextMain,
        fontSize = 13.5.sp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 11.dp)
    )
}

@Composable
private fun SimpleTopBar(title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .background(HomeBg)
            .padding(horizontal = 18.dp)
    ) {
        Text(title, color = TextMain, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f))
        Surface(color = CardBg, shape = RoundedCornerShape(50)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Box(
                    Modifier
                        .width(5.dp)
                        .height(5.dp)
                        .background(Stroke, RoundedCornerShape(50))
                )
                Spacer(Modifier.width(6.dp))
                Text("本地", color = TextSub, fontSize = 10.5.sp)
            }
        }
    }
}
