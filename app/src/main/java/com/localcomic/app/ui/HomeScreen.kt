package com.localcomic.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localcomic.app.data.Comic
import com.localcomic.app.util.Txt

/**
 * 书架：两列三行，一屏正好 6 本，不多露半行。
 *
 * 行高按可用高度三等分，所以封面是竖的（不再是被压扁的近正方形），
 * 书名占两行、字号也放大一点 —— 空间给名字，不再给封面里的空白。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ComicGrid(
    comics: List<Comic>,
    onOpen: (Comic) -> Unit,
    onLongPress: (Comic) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 6.dp)
    ) {
        val gap = 12.dp
        // 正好 3 行：行高均分，底部不留「第七本露一半」
        val itemH = (maxHeight - gap * 2) / 3
        val colW = (maxWidth - gap) / 2
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            contentPadding = PaddingValues(bottom = gap),
            modifier = Modifier.fillMaxSize()
        ) {
            items(comics, key = { it.id }) { comic ->
                Column(
                    modifier = Modifier
                        .height(itemH)
                        .combinedClickable(
                            onClick = { onOpen(comic) },
                            onLongClick = { onLongPress(comic) }
                        )
                ) {
                    ComicCover(
                        comic = comic,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .shadow(
                                elevation = 3.dp,
                                shape = RoundedCornerShape(12.dp),
                                clip = false
                            ),
                        corner = 12.dp,
                        charSize = (colW.value * 0.19f).toInt().coerceIn(18, 40)
                    )
                    Spacer(Modifier.height(7.dp))
                    // 书名固定占两行高度：标题长短不一时，封面高度仍然一样齐
                    Box(Modifier.height(34.dp)) {
                        Text(
                            text = comic.title,
                            color = TextMain,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitleOf(comic),
                        color = if (comic.readProgress > 0.001f) Accent else TextSub,
                        fontSize = 10.5.sp,
                        lineHeight = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

private fun subtitleOf(comic: Comic): String = when {
    comic.readProgress > 0.001f -> "已读 ${Txt.percentText(comic.readProgress)}"
    comic.chapterCount > 1 -> "${comic.chapterCount} 话"
    comic.pageCount > 0 -> "${comic.pageCount} 页"
    comic.type == "pdf" -> "PDF"
    else -> "未开始"
}
