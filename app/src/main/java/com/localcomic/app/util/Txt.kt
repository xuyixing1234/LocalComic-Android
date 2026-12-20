package com.localcomic.app.util

import com.localcomic.app.data.Comic
import com.localcomic.app.data.SortMode
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 排序与检索规则。
 *
 * 默认顺序：首字汉字按拼音、英文按 a-z → 标题越短越靠前 → 同名按末尾数字（第2话、第10话）。
 * 检索：搜索词拆成单字/数字/符号/字母，各自命中计分，含字量高的排前面，同分按默认顺序。
 */
object Txt {

    private val collator: Collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply {
        strength = Collator.PRIMARY
    }

    private val trailingNumber = Regex("(\\d+)\\s*$")

    private fun firstChar(title: String): String = title.trim().take(1).ifEmpty { " " }

    private fun tailNumber(title: String): Long =
        trailingNumber.find(title)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L

    val defaultComparator: Comparator<Comic> = Comparator { a, b ->
        var r = collator.compare(firstChar(a.title), firstChar(b.title))
        if (r == 0) r = a.title.trim().length.compareTo(b.title.trim().length)
        if (r == 0) r = tailNumber(a.title).compareTo(tailNumber(b.title))
        if (r == 0) r = collator.compare(a.title, b.title)
        if (r == 0) r = a.id.compareTo(b.id)
        r
    }

    fun sortComics(list: List<Comic>, mode: SortMode): List<Comic> = when (mode) {
        SortMode.DEFAULT -> list.sortedWith(defaultComparator)
        SortMode.RECENT -> list.sortedWith(
            compareByDescending<Comic> { it.modifiedAt }.thenByDescending { it.addedAt }
                .then(defaultComparator)
        )
        SortMode.READ_COUNT -> list.sortedWith(
            compareByDescending<Comic> { it.readCount }.then(defaultComparator)
        )
    }

    /** 命中计分：标题 + 文件夹里出现搜索字符的次数，整词命中额外加权 */
    fun searchScore(comic: Comic, query: String): Int {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return 1
        val hay = "${comic.title} ${comic.folder}".lowercase()
        var score = 0
        var counted = 0
        for (ch in needle) {
            if (ch.isWhitespace()) continue
            counted++
            score += hay.count { it == ch }
        }
        if (counted == 0) return 1
        if (hay.contains(needle)) score += 10
        if (hay.startsWith(needle)) score += 6
        return score
    }

    fun search(list: List<Comic>, query: String): List<Comic> {
        if (query.isBlank()) return list
        return list
            .map { it to searchScore(it, query) }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<Comic, Int>> { it.second }.thenComparator { a, b ->
                    defaultComparator.compare(a.first, b.first)
                }
            )
            .map { it.first }
    }

    fun formatSize(bytes: Long): String = when {
        bytes <= 0 -> "-"
        bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
        else -> String.format(Locale.US, "%d KB", bytes / 1024)
    }

    fun percentText(p: Float): String = "${(p.coerceIn(0f, 1f) * 100).toInt()}%"

    fun formatTime(ts: Long): String {
        if (ts <= 0) return ""
        val diff = System.currentTimeMillis() - ts
        return when {
            diff < 60_000 -> "刚刚"
            diff < 3_600_000 -> "${diff / 60_000} 分钟前"
            diff < 86_400_000 -> "${diff / 3_600_000} 小时前"
            diff < 7 * 86_400_000L -> "${diff / 86_400_000} 天前"
            else -> SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(ts))
        }
    }
}
