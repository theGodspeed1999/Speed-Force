package com.videograb.app.browser

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue

/** Simple list of browser tabs. */
class TabManager(private val context: Context, private val listener: TabListener) {
    companion object {
        private const val LIVE_BACKGROUND_TABS = 3
        const val INACTIVE_MS = 30L * 24 * 3600 * 1000
        fun isInactive(lastUsedAt: Long, now: Long = System.currentTimeMillis()): Boolean = now - lastUsedAt >= INACTIVE_MS
    }
    val tabs = mutableStateListOf<BrowserTab>()
    var currentIndex by mutableIntStateOf(0)
    private var nextId = 1

    val current: BrowserTab get() = tabs[currentIndex.coerceIn(0, tabs.size - 1)]

    /** A tab for a popup: made now, put on screen by [show] only if it turns out to be wanted. */
    fun popupTab(): BrowserTab = BrowserTab(nextId++, context, listener)

    fun show(tab: BrowserTab) {
        if (tabs.isNotEmpty()) { current.capture(); current.pause() }
        tabs.add(tab)
        currentIndex = tabs.size - 1
    }

    /** Adds [tab] without leaving the active tab. */
    fun showBackground(tab: BrowserTab) {
        tabs.add(tab)
    }

    fun newTab(url: String): BrowserTab {
        val tab = BrowserTab(nextId++, context, listener)
        if (tabs.isNotEmpty()) { current.capture(); current.pause(); current.lastUsedAt = System.currentTimeMillis() }
        tabs.add(tab)
        currentIndex = tabs.size - 1
        tab.load(url)
        sleepOld()
        return tab
    }

    /**
     * Bring back the tabs from last time. Only the front tab loads now; the others load
     * when you open them (so starting the app stays fast).
     */
    fun restore(urls: List<String>, front: Int, times: List<Long> = emptyList()) {
        val f = front.coerceIn(0, urls.size - 1)
        val now = System.currentTimeMillis()
        urls.forEachIndexed { i, u ->
            val tab = BrowserTab(nextId++, context, listener)
            tab.lastUsedAt = if (i == f) now else times.getOrElse(i) { now }
            tabs.add(tab)
            if (i == f) tab.load(u) else tab.loadLater(u)
        }
        currentIndex = f
    }

    fun select(index: Int) {
        if (index in tabs.indices) {
            if (index != currentIndex) { current.capture(); current.pause(); current.lastUsedAt = System.currentTimeMillis() }
            currentIndex = index
            tabs[index].lastUsedAt = System.currentTimeMillis()
            tabs[index].resume()
            tabs[index].loadPending()
            sleepOld()
        }
    }

    /** Only the most recently used background tabs keep their page loaded; dozens of live pages choke a phone. */
    private fun sleepOld(keep: Int = LIVE_BACKGROUND_TABS) {
        val live = tabs.filter { it !== current && it.hasWebView && it.pendingUrl == null && !it.awake && it.url.startsWith("http") && !it.url.startsWith(Diagnostic.BASE) }
        for (old in live.sortedByDescending { it.lastUsedAt }.drop(keep)) {
            val i = tabs.indexOf(old)
            val copy = BrowserTab(old.id, context, listener)
            old.sleepInto(copy)
            tabs[i] = copy
            old.destroy()
        }
    }

    /** Release off-screen bitmaps and background WebViews when the system asks for memory. */
    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            tabs.forEach { if (it !== current) it.dropThumb() }
        }
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            val keep = if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) 0 else 1
            sleepOld(keep)
        }
    }

    private val crashTimes = ArrayDeque<Long>()

    /**
     * The page engine died, usually because the phone ran out of memory. Every tab dies with it, so
     * each one is replaced where it was. Only the tab in front reloads (reloading all of them at once
     * is what would run out of memory again); after repeated crashes it doesn't reload by itself either.
     * Returns false when the page was not reloaded.
     */
    fun replaceCrashed(old: BrowserTab, homeUrl: String): Boolean {
        val index = tabs.indexOf(old)
        if (index < 0) return true
        val url = old.pendingUrl ?: old.url
        val tab = BrowserTab(nextId++, context, listener)
        tabs[index] = tab
        old.destroy()
        if (index != currentIndex) { if (url.isNotBlank()) tab.loadLater(url); return true }
        val now = System.currentTimeMillis()
        crashTimes.addLast(now)
        while (crashTimes.first() < now - 60_000) crashTimes.removeFirst()
        if (crashTimes.size > 2) { tab.load(homeUrl); return false }
        tab.load(url.ifBlank { homeUrl })
        return true
    }

    /** Addresses of all open tabs. */
    fun urls(): List<String> = tabs.map { it.pendingUrl ?: it.url }

    fun times(): List<Long> = tabs.map { it.lastUsedAt }

    /** The tabs worth reopening next time: background advert tabs are not brought back. */
    private fun kept() = tabs.filterIndexed { i, t -> t.adSince == 0L || i == currentIndex }
    fun savedUrls(): List<String> = kept().map { it.pendingUrl ?: it.url }
    fun savedTimes(): List<Long> = kept().map { it.lastUsedAt }
    fun savedFront(): Int = if (tabs.isEmpty()) 0 else kept().indexOf(current).coerceAtLeast(0)

    /**
     * Closes advert tabs older than [limitMs] (never the one you are looking at: it goes once you leave it).
     * Their sites\' cookies and history lines go too, unless you trust the site or have it open yourself.
     */
    fun closeExpiredAdTabs(limitMs: Long, homeUrl: String, now: Long = System.currentTimeMillis()): Int {
        val due = tabs.filterIndexed { i, t -> i != currentIndex && t.adSince > 0 && now - t.adSince >= limitMs }
        if (due.isEmpty()) return 0
        val stillOpen = tabs.filter { it !in due && it.adSince == 0L }.map { it.pendingUrl ?: it.url }
        val gone = HashSet<String>()
        for (t in due) {
            val sites = t.visited + listOfNotNull(com.videograb.app.util.UrlUtils.host(t.url))
            if (t.hasWebView) t.webView.evaluateJavascript("try{localStorage.clear();sessionStorage.clear()}catch(e){}", null)
            for (h in sites) {
                if (CookieGuard.trusted(h) || stillOpen.any { com.videograb.app.util.UrlUtils.sameSite(it, "https://$h/") }) continue
                CookieGuard.forget(h)
                gone.add(h)
            }
            close(tabs.indexOf(t), homeUrl)
        }
        com.videograb.app.Prefs.forgetHistory(gone)
        return due.size
    }

    fun inactiveTabs(now: Long = System.currentTimeMillis()): List<BrowserTab> =
        tabs.filterIndexed { i, t -> i != currentIndex && isInactive(t.lastUsedAt, now) }

    fun closeInactive(homeUrl: String, now: Long = System.currentTimeMillis()) {
        for (i in tabs.indices.reversed()) {
            if (i != currentIndex && isInactive(tabs[i].lastUsedAt, now)) close(i, homeUrl)
        }
    }

    fun hasOpener(tab: BrowserTab): Boolean = tab.openerId?.let { id -> tabs.any { it.id == id } } == true

    fun backToOpener(tab: BrowserTab, homeUrl: String) {
        val openerIdx = tab.openerId?.let { id -> tabs.indexOfFirst { it.id == id } } ?: -1
        val idx = tabs.indexOf(tab)
        if (idx < 0) return
        if (openerIdx >= 0) {
            currentIndex = openerIdx
            tabs[openerIdx].resume()
            tabs[openerIdx].loadPending()
        }
        close(idx, homeUrl)
    }

    fun close(index: Int, homeUrl: String) {
        if (index !in tabs.indices) return
        val closing = tabs.removeAt(index)
        CookieGuard.tabClosed(closing.visited, urls())
        closing.destroy()
        if (tabs.isEmpty()) newTab(homeUrl)
        if (index < currentIndex) currentIndex--
        currentIndex = currentIndex.coerceIn(0, tabs.size - 1)
        tabs[currentIndex].loadPending()
    }

    fun destroyAll() {
        tabs.forEach { it.destroy() }
        tabs.clear()
    }
}
