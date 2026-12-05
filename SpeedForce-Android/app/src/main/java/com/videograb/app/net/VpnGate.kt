package com.videograb.app.net

import android.content.Context
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * The free public VPN servers of the VPN Gate project (University of Tsukuba, Japan), run by
 * volunteers. The list says each server's country, speed and its OpenVPN settings.
 */
object VpnGate {
    private const val TAG = "VpnGate"
    private const val LIST_URL = "https://www.vpngate.net/api/iphone/"
    private const val CACHE_MS = 30 * 60 * 1000L

    data class Server(
        val host: String, val ip: String, val score: Long, val ping: Int, val speed: Long,
        val country: String, val code: String, val sessions: Int,
        val proto: String, val port: Int, val config: String,
    )

    /** One country: its best servers, and how long the quickest one took to answer (ms; -1 = none answered). */
    data class Country(val code: String, val name: String, val servers: List<Server>, val ms: Int)

    suspend fun servers(context: Context, fresh: Boolean = false): List<Server> = withContext(Dispatchers.IO) {
        val cache = File(context.cacheDir, "vpngate.csv")
        val text = if (!fresh && cache.exists() && System.currentTimeMillis() - cache.lastModified() < CACHE_MS) {
            cache.readText()
        } else {
            val c = URL(LIST_URL).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            try {
                if (c.responseCode != 200) throw java.io.IOException("server list: HTTP ${c.responseCode}")
                c.inputStream.bufferedReader().readText().also { cache.writeText(it) }
            } finally { c.disconnect() }
        }
        parse(text)
    }

    fun parse(text: String): List<Server> = text.lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("*") && !it.startsWith("#") }
        .mapNotNull { line ->
            runCatching {
                val f = line.split(",")
                if (f.size < 15) return@runCatching null
                val cfg = String(Base64.decode(f.last(), Base64.DEFAULT))
                val remote = Regex("(?m)^\\s*remote\\s+(\\S+)\\s+(\\d+)").find(cfg) ?: return@runCatching null
                val proto = Regex("(?m)^\\s*proto\\s+(\\w+)").find(cfg)?.groupValues?.get(1)?.lowercase() ?: "udp"
                Server(
                    host = f[0], ip = f[1], score = f[2].toLongOrNull() ?: 0, ping = f[3].toIntOrNull() ?: 0,
                    speed = f[4].toLongOrNull() ?: 0, country = f[5], code = f[6], sessions = f[7].toIntOrNull() ?: 0,
                    proto = if (proto.startsWith("tcp")) "tcp" else "udp",
                    port = remote.groupValues[2].toInt(), config = cfg,
                )
            }.getOrNull()
        }.toList()

    /** Groups the servers by country and tries to reach the best few of each (only TCP ones can be tried quickly). */
    suspend fun testCountries(list: List<Server>, perCountry: Int = 3): List<Country> = coroutineScope {
        list.groupBy { it.code }.map { (code, all) ->
            async(Dispatchers.IO) {
                val best = all.sortedByDescending { it.score }.take(perCountry * 2)
                val tried = best.filter { it.proto == "tcp" }.take(perCountry).map { s -> s to reach(s) }
                val ok = tried.filter { it.second >= 0 }.sortedBy { it.second }
                // Servers that answered come first; UDP ones (not tried) after them
                val order = ok.map { it.first } + best.filter { s -> ok.none { it.first == s } }
                Country(code, all.first().country, order, ok.firstOrNull()?.second ?: -1)
            }
        }.awaitAll().sortedWith(compareBy<Country> { it.ms < 0 }.thenBy { it.ms })
    }

    private fun reach(s: Server): Int = try {
        val t0 = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(s.ip, s.port), 4000) }
        ((System.nanoTime() - t0) / 1_000_000).toInt()
    } catch (e: Exception) {
        Log.d(TAG, "${s.code} ${s.ip}:${s.port} unreachable: ${e.message}")
        -1
    }
}
