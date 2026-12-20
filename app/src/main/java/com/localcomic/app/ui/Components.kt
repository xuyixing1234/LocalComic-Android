package com.localcomic.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localcomic.app.comic.CoverCache
import com.localcomic.app.data.Comic
import com.localcomic.app.data.SortMode

private val palettes = listOf(
    intArrayOf(0xFFD9A05B.toInt(), 0xFF8C5A2B.toInt()),
    intArrayOf(0xFF7C9EB2.toInt(), 0xFF3F5F72.toInt()),
    intArrayOf(0xFFB48EAE.toInt(), 0xFF6E4B6B.toInt()),
    intArrayOf(0xFF8FA97B.toInt(), 0xFF4E6440.toInt()),
    intArrayOf(0xFFC98D8D.toInt(), 0xFF7E4A4A.toInt()),
    intArrayOf(0xFF9A93C4.toInt(), 0xFF565083.toInt()),
    intArrayOf(0xFFD4B483.toInt(), 0xFF87643A.toInt()),
    intArrayOf(0xFF7FA6A0.toInt(), 0xFF41605C.toInt())
)

private fun paletteOf(key: String): IntArray {
    var h = 7
    for (c in key) h = h * 31 + c.code
    return palettes[Math.abs(h) % palettes.size]
}

/** 漫画封面：读书里的第一页；读不到就用「按标题生成的渐变默认封面」 */
@Composable
fun ComicCover(
    comic: Comic,
    modifier: Modifier = Modifier,
    corner: Dp = 10.dp,
    charSize: Int = 24
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, comic.id, comic.modifiedAt) {
        value = CoverCache.get(context, comic)
    }
    val p = paletteOf(comic.title)
    // 封面出来的时候淡入，别硬切
    val alpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "cover"
    )

    Box(
        modifier
            .clip(RoundedCornerShape(corner))
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(p[0]), Color(p[1])),
                    start = Offset.Zero,
                    end = Offset(400f, 560f)
                )
            )
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = comic.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { this.alpha = alpha }
            )
            Text(
                text = comic.typeLabel,
                color = Color.White.copy(alpha = 0.9f * alpha),
                fontSize = 8.sp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 5.dp, bottom = 4.dp)
                    .background(Color(0x99000000).copy(alpha = 0.6f * alpha), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            )
        } else {
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = comic.title.trim().take(2).ifEmpty { "漫" },
                    color = Color.White.copy(alpha = 0.95f),
                    fontSize = charSize.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = (charSize + 3).sp,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    comic.typeLabel,
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 8.sp
                )
            }
        }
    }
}

/** 顶部搜索栏（带搜索图标）+ 排序入口 */
@Composable
fun HomeTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    sortMode: SortMode,
    onSortModeChange: (SortMode) -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(HomeBg)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)
    ) {
        Surface(color = CardBg, shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .height(40.dp)
                    .padding(start = 12.dp, end = 10.dp)
            ) {
                Icon(
                    Icons.Rounded.Search, "搜索",
                    tint = TextSub, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(7.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text("搜索漫画名、文件夹", color = TextSub, fontSize = 13.5.sp)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = TextMain, fontSize = 13.5.sp),
                        cursorBrush = SolidColor(Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x12000000))
                            .clickable { onQueryChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Close, "清空",
                            tint = TextSub, modifier = Modifier.size(12.dp)
                        )
                    }
                }
            }
        }
        Box {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { menuOpen = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.SwapVert, "排序",
                    tint = if (sortMode == SortMode.DEFAULT) TextSub else Accent,
                    modifier = Modifier.size(21.dp)
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                SortMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    mode.label,
                                    color = if (mode == sortMode) Accent else TextMain,
                                    fontSize = 13.5.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                if (mode == sortMode) {
                                    Icon(Icons.Rounded.Check, null, Modifier.size(15.dp), tint = Accent)
                                }
                            }
                        },
                        onClick = {
                            onSortModeChange(mode)
                            menuOpen = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun EmptyHint(title: String, subtitle: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            Icons.Rounded.Image, null,
            tint = Color(0xFFDED8CE),
            modifier = Modifier.size(56.dp)
        )
        Spacer(Modifier.height(14.dp))
        Text(title, color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Text(
            subtitle,
            color = TextSub,
            fontSize = 12.5.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )
    }
}

@Composable
fun BottomTabBar(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(HomeBg)
            .height(52.dp)
    ) {
        TabItem(0, "漫画", Icons.Rounded.Image, selected, onSelect, Modifier.weight(1f))
        TabItem(1, "导入", Icons.Rounded.Download, selected, onSelect, Modifier.weight(1f))
        TabItem(2, "收藏", Icons.Rounded.Bookmark, selected, onSelect, Modifier.weight(1f))
    }
}

@Composable
private fun TabItem(
    index: Int,
    label: String,
    icon: ImageVector,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val active = selected == index
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxSize()
            .clickable { onSelect(index) }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) Accent else TextSub,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            color = if (active) Accent else TextSub,
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal
        )
    }
}
