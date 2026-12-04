package com.videograb.app.download

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Some sites refuse the download engine when it reads their page, yet show it to a browser.
 * This opens the page in a hidden browser (same cookies, same user agent) and reads the video links
 * the page itself carries, so the download can start from a link instead of the page.
 */
object PageScrape {
    private const val TAG = "PageScrape"

    data class Found(val url: String, val height: Int)

    // Runs inside the page: the player's list of video links, plus any playlist link written into the page text
    private const val JS = """(function(){
var out=[],seen={};
function add(u,h){if(!u||typeof u!=='string')return;u=u.replace(/\\\//g,'/');if(!/^https?:/.test(u)||seen[u])return;seen[u]=1;out.push([u,h|0]);}
try{for(var k in window){if(k.indexOf('flashvars')===0){var d=window[k]&&window[k].mediaDefinitions;
 if(d)for(var i=0;i<d.length;i++){var m=d[i];if(m&&m.videoUrl&&/m3u8|\.mp4/.test(m.videoUrl))add(m.videoUrl,parseInt(m.quality)||m.height||0);}}}}catch(e){}
try{var t=document.documentElement.outerHTML,re=/https?:[^"'\s<>]*?\.m3u8[^"'\s<>]*/g,x;
 while((x=re.exec(t))&&out.length<40){var q=/(\d{3,4})[pP]/.exec(x[0]);add(x[0],q?q[1]:0);}}catch(e){}
return JSON.stringify(out);})()"""

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun find(context: Context, pageUrl: String, userAgent: String?): List<Found> {
        var view: WebView? = null
        try {
            var finished = false
            withContext(Dispatchers.Main) {
                val w = WebView(context.applicationContext)
                view = w
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                userAgent?.let { w.settings.userAgentString = it }
                w.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView?, url: String?) { finished = true }
                }
                w.loadUrl(pageUrl)
            }
            // up to about 30 s for the page, then up to 6 s more for its player scripts
            var waited = 0
            while (!finished && waited < 30_000) { delay(500); waited += 500 }
            var found = emptyList<Found>()
            for (i in 0 until 6) {
                found = read(view!!)
                if (found.isNotEmpty()) break
                delay(1000)
            }
            return found
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "page read failed: $e")
            return emptyList()
        } finally {
            val w = view
            if (w != null) Handler(Looper.getMainLooper()).post { runCatching { w.stopLoading(); w.destroy() } }
        }
    }

    private suspend fun read(w: WebView): List<Found> = withContext(Dispatchers.Main) {
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            w.evaluateJavascript(JS) { raw ->
                val list = try {
                    // evaluateJavascript hands back a JSON string literal holding our JSON text
                    val text = JSONArray("[$raw]").getString(0)
                    val arr = JSONArray(text)
                    (0 until arr.length()).map { arr.getJSONArray(it) }.map { Found(it.getString(0), it.optInt(1)) }
                } catch (e: Throwable) { emptyList() }
                if (cont.isActive) cont.resume(list) {}
            }
        }
    }

    /** The link for the quality asked for (e.g. "720p"), else the best one not above it, else the biggest. */
    fun choose(found: List<Found>, wantedLabel: String): Found? {
        val playlists = found.filter { it.url.contains(".m3u8", ignoreCase = true) }.ifEmpty { found }
        if (playlists.isEmpty()) return null
        val wanted = Regex("(\\d{3,4})").find(wantedLabel)?.value?.toIntOrNull() ?: 720
        return playlists.filter { it.height in 1..wanted }.maxByOrNull { it.height }
            ?: playlists.maxByOrNull { it.height }
    }
}
