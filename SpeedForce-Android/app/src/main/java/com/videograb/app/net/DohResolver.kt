package com.videograb.app.net

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Looks up web addresses through Cloudflare (and Google as a spare) over an encrypted HTTPS
 * connection, instead of asking the internet provider. Providers block sites by answering
 * "no address" or a fake address; this way the real address comes back.
 * The servers are reached by their fixed numbers (1.1.1.1 ...), so no lookup is needed to find them.
 */
object DohResolver {
    private const val TAG = "DohResolver"

    private val servers = listOf(
        "https://1.1.1.1/dns-query",
        "https://1.0.0.1/dns-query",
        "https://8.8.8.8/resolve",
    )

    private val askPool = Executors.newCachedThreadPool { r -> Thread(r, "doh").apply { isDaemon = true } }

    private class Entry(val addrs: List<InetAddress>, val until: Long)
    private val cache = ConcurrentHashMap<String, Entry>()

    private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    fun isIpLiteral(host: String) = ipv4.matches(host) || host.contains(':')

    /** Addresses for [host]; falls back to the phone's normal lookup when the encrypted one fails. */
    fun resolve(host: String): List<InetAddress> {
        val h = host.trim('[', ']').lowercase()
        if (isIpLiteral(h) || h == "localhost") return listOf(InetAddress.getByName(h))
        val now = System.currentTimeMillis()
        cache[h]?.let { if (it.until > now) return it.addrs }
        var ttl = 300
        var found = emptyList<InetAddress>()
        for (type in listOf("A", "AAAA")) {
            val r = query(h, type) ?: continue
            if (r.first.isNotEmpty()) {
                found = r.first; ttl = r.second; break
            }
        }
        if (found.isEmpty()) {
            // Encrypted lookup unavailable: use the phone's own (may be blocked, but better than nothing)
            found = try { InetAddress.getAllByName(h).toList() } catch (e: Exception) { emptyList() }
            // Kept only briefly: it may be the provider's "blocked" answer, so the next try asks the encrypted servers again
            ttl = 10
        }
        if (found.isNotEmpty()) cache[h] = Entry(found, now + ttl.coerceIn(30, 3600) * 1000L)
        return found
    }

    /**
     * One question to the encrypted servers: addresses and how long they stay valid (seconds).
     * An empty answer is not taken at once: while a site moves to new servers, one service may
     * already say "no address" while another still has it (seen with some video hosts).
     */
    private fun query(host: String, type: String): Pair<List<InetAddress>, Int>? {
        // All servers at once, first real answer wins: some networks drop many new connections to
        // these servers, and asking them one after another made the first page load stall or fail.
        val cs = ExecutorCompletionService<Pair<List<InetAddress>, Int>?>(askPool)
        val asks = servers.map { s -> cs.submit(Callable { ask(s, host, type) }) }
        var empty: Pair<List<InetAddress>, Int>? = null
        val deadline = System.currentTimeMillis() + 9000
        try {
            repeat(asks.size) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) return empty
                val r = cs.poll(left, TimeUnit.MILLISECONDS)?.let { runCatching { it.get() }.getOrNull() } ?: return@repeat
                if (r.first.isNotEmpty()) return r
                empty = r
            }
        } finally {
            asks.forEach { it.cancel(false) }
        }
        return empty
    }

    private fun ask(s: String, host: String, type: String): Pair<List<InetAddress>, Int>? {
        val want = if (type == "A") 1 else 28
        run {
            try {
                val url = URL("$s?name=${URLEncoder.encode(host, "UTF-8")}&type=$type")
                // Never through our own relay: that would ask itself
                val c = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
                c.connectTimeout = 4000
                c.readTimeout = 4000
                c.setRequestProperty("Accept", "application/dns-json")
                var reuse = false
                try {
                    if (c.responseCode != 200) return null
                    val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    val ans = o.optJSONArray("Answer")
                    val list = ArrayList<InetAddress>()
                    var ttl = 3600
                    if (ans != null) for (i in 0 until ans.length()) {
                        val a = ans.getJSONObject(i)
                        if (a.optInt("type") != want) continue
                        val data = a.optString("data")
                        if (!isIpLiteral(data)) continue
                        list.add(InetAddress.getByName(data))
                        ttl = minOf(ttl, a.optInt("TTL", 300))
                    }
                    reuse = true
                    return list to ttl
                } finally {
                    // A fully read answer leaves the connection open for the next question (no new connection to set up)
                    if (!reuse) c.disconnect()
                }
            } catch (e: Exception) {
                Log.w(TAG, "lookup of $host at $s failed: ${e.message}")
            }
        }
        return null
    }
}
