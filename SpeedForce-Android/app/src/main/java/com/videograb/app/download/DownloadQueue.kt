package com.videograb.app.download

import androidx.compose.runtime.mutableStateListOf
import com.videograb.app.engine.RequestContext

/** One video collected in multiple download mode. [url] is empty until its address has been found. */
data class QueuedVideo(
    val key: String,
    val title: String,
    val url: String = "",
    val ctx: RequestContext? = null,
    val pageUrl: String = "",
)

/** Multiple download mode: videos you tapped, waiting for "Download all". Used on the main thread only. */
object DownloadQueue {
    const val MAX = 50
    val items = mutableStateListOf<QueuedVideo>()

    /** False when this video is in the list already or the list is full. */
    fun add(key: String, title: String, pageUrl: String = ""): Boolean {
        if (items.size >= MAX || items.any { it.key == key }) return false
        items.add(QueuedVideo(key, title.trim().ifEmpty { "Video" }, pageUrl = pageUrl))
        return true
    }

    /** The address was found. Two taps that turn out to be the same video stay one entry. */
    fun resolved(key: String, url: String, ctx: RequestContext, pageUrl: String = "") {
        val i = items.indexOfFirst { it.key == key }
        if (i < 0) return
        if (items.any { it.url == url }) items.removeAt(i)
        else items[i] = items[i].copy(url = url, ctx = ctx, pageUrl = pageUrl.ifBlank { items[i].pageUrl })
    }

    fun remove(key: String) {
        items.removeAll { it.key == key }
    }

    fun clear() = items.clear()
}
