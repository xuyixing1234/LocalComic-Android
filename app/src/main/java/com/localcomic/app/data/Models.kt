package com.localcomic.app.data

import org.json.JSONArray
import org.json.JSONObject

/** 一本本地漫画（元数据 + 阅读进度，持久化在应用私有目录） */
data class Comic(
    val id: String,
    val uri: String,
    val title: String,
    /** zip / folder / images / pdf */
    val type: String = "folder",
    val coverUri: String = "",
    val sizeBytes: Long = 0L,
    val addedAt: Long = 0L,
    val modifiedAt: Long = 0L,
    val readCount: Int = 0,
    val favorite: Boolean = false,
    val lastReadAt: Long = 0L,
    val chapterIndex: Int = 0,
    val pageIndex: Int = 0,
    val readProgress: Float = 0f,
    val pageCount: Int = 0,
    val chapterCount: Int = 0,
    val folder: String = ""
) {
    val typeLabel: String
        get() = when (type) {
            "zip" -> "CBZ"
            "pdf" -> "PDF"
            "images" -> "图片"
            "multi" -> "合集"
            else -> "文件夹"
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("uri", uri); put("title", title); put("type", type)
        put("coverUri", coverUri)
        put("sizeBytes", sizeBytes); put("addedAt", addedAt); put("modifiedAt", modifiedAt)
        put("readCount", readCount); put("favorite", favorite); put("lastReadAt", lastReadAt)
        put("chapterIndex", chapterIndex); put("pageIndex", pageIndex)
        put("readProgress", readProgress.toDouble())
        put("pageCount", pageCount); put("chapterCount", chapterCount)
        put("folder", folder)
    }

    companion object {
        fun fromJson(o: JSONObject) = Comic(
            id = o.optString("id"),
            uri = o.optString("uri"),
            title = o.optString("title"),
            type = o.optString("type", "folder"),
            coverUri = o.optString("coverUri"),
            sizeBytes = o.optLong("sizeBytes"),
            addedAt = o.optLong("addedAt"),
            modifiedAt = o.optLong("modifiedAt"),
            readCount = o.optInt("readCount"),
            favorite = o.optBoolean("favorite"),
            lastReadAt = o.optLong("lastReadAt"),
            chapterIndex = o.optInt("chapterIndex"),
            pageIndex = o.optInt("pageIndex"),
            readProgress = o.optDouble("readProgress", 0.0).toFloat(),
            pageCount = o.optInt("pageCount"),
            chapterCount = o.optInt("chapterCount"),
            folder = o.optString("folder")
        )
    }
}

/** 首页排序方式 */
enum class SortMode(val label: String) {
    DEFAULT("默认顺序"),
    RECENT("最近更新"),
    READ_COUNT("阅读次数")
}

/** 阅读方向 */
enum class ReadMode(val label: String) {
    VERTICAL("上下阅读"),
    HORIZONTAL("左右翻页")
}

/** 阅读器偏好 */
data class ReaderSettings(
    val readMode: ReadMode = ReadMode.VERTICAL
) {
    fun toJson(): JSONObject = JSONObject().apply { put("readMode", readMode.name) }

    companion object {
        fun fromJson(o: JSONObject): ReaderSettings = ReaderSettings(
            readMode = runCatching { ReadMode.valueOf(o.optString("readMode")) }
                .getOrDefault(ReadMode.VERTICAL)
        )
    }
}

data class AppData(
    val comics: List<Comic> = emptyList(),
    val folderUri: String? = null,
    val folderName: String? = null,
    val sortMode: SortMode = SortMode.DEFAULT,
    val reader: ReaderSettings = ReaderSettings()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("comics", JSONArray().apply { comics.forEach { put(it.toJson()) } })
        put("folderUri", folderUri ?: JSONObject.NULL)
        put("folderName", folderName ?: JSONObject.NULL)
        put("sortMode", sortMode.name)
        put("reader", reader.toJson())
    }

    companion object {
        fun fromJson(o: JSONObject): AppData {
            val list = mutableListOf<Comic>()
            o.optJSONArray("comics")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { list.add(Comic.fromJson(it)) }
                }
            }
            return AppData(
                comics = list,
                folderUri = if (o.isNull("folderUri")) null else o.optString("folderUri"),
                folderName = if (o.isNull("folderName")) null else o.optString("folderName"),
                sortMode = runCatching { SortMode.valueOf(o.optString("sortMode")) }
                    .getOrDefault(SortMode.DEFAULT),
                reader = o.optJSONObject("reader")?.let { ReaderSettings.fromJson(it) }
                    ?: ReaderSettings()
            )
        }
    }
}
