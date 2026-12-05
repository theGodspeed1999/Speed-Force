package com.videograb.app.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.videograb.app.MainActivity
import com.videograb.app.net.SfVpnService
import com.videograb.app.net.SfVpnService.State
import com.videograb.app.net.VpnGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL

/** What the VPN screen shows; kept while the app runs, so leaving the screen does not stop a check. */
object VpnPanel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    var countries by mutableStateOf<List<VpnGate.Country>>(emptyList())
    var busy by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    /** Result of "Find where this site opens", per country code. */
    val siteResult = mutableStateMapOf<String, String>()
    var checkedSite by mutableStateOf("")
    private var job: Job? = null

    fun findCountries(context: Context, fresh: Boolean = false) {
        if (job?.isActive == true) return
        job = scope.launch {
            error = null
            busy = "Getting the server list…"
            try {
                val list = VpnGate.servers(context, fresh)
                busy = "Trying ${list.map { it.code }.distinct().size} countries…"
                countries = VpnGate.testCountries(list)
            } catch (e: Exception) {
                error = "Could not get the server list: ${e.message}"
            } finally { busy = null }
        }
    }

    /** Connects to the country, trying its next server when one does not work. */
    fun connect(context: Context, c: VpnGate.Country) {
        job?.cancel()
        job = scope.launch {
            error = null
            val ok = connectAny(context, c)
            if (!ok) error = "No ${c.name} server worked. Try another country."
        }
    }

    private suspend fun connectAny(context: Context, c: VpnGate.Country): Boolean {
        for (s in c.servers.take(3)) {
            SfVpnService.start(context, s)
            // The service shows Connecting first; wait for the outcome of this attempt
            delay(500)
            val end = withTimeoutOrNull(45_000) {
                SfVpnService.state.first { it is State.Connected || it is State.Failed || it is State.Off }
            }
            if (end is State.Connected) { waitForVpnNetwork(context); return true }
            SfVpnService.stop(context)
            delay(800)
        }
        return false
    }

    /** Connects to each country in turn and tries to open [url]; shows where it opens. Ends disconnected. */
    fun findWhereSiteOpens(context: Context, url: String) {
        if (job?.isActive == true) return
        job = scope.launch {
            error = null
            checkedSite = url
            siteResult.clear()
            if (countries.isEmpty()) {
                busy = "Getting the server list…"
                runCatching { countries = VpnGate.testCountries(VpnGate.servers(context)) }
                    .onFailure { error = "Could not get the server list: ${it.message}" }
            }
            val pick = countries.filter { it.ms >= 0 }.take(8)
            try {
                for (c in pick) {
                    busy = "Trying ${c.name}…"
                    siteResult[c.code] = "Connecting…"
                    if (!connectAny(context, c)) { siteResult[c.code] = "No server worked"; continue }
                    siteResult[c.code] = "Opening the site…"
                    siteResult[c.code] = tryOpen(url)
                }
            } finally {
                SfVpnService.stop(context)
                busy = null
            }
        }
    }

    fun cancel(context: Context) {
        job?.cancel(); busy = null
        SfVpnService.stop(context)
    }

    /** OpenVPN reports "connected" a moment before Android moves this app onto the new VPN network. */
    private suspend fun waitForVpnNetwork(context: Context) {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        withTimeoutOrNull(8_000) {
            while (true) {
                val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) break
                delay(250)
            }
        }
        delay(1000)
    }

    /** Opens [url] once more when the first try fails (a fresh tunnel can drop the very first connection). */
    private suspend fun tryOpen(url: String): String =
        openOnce(url).let { first -> if (first == "Opens" || first.startsWith("Refused")) first else openOnce(url) }

    private suspend fun openOnce(url: String): String = withContext(Dispatchers.IO) {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept", "text/html,*/*")
            try {
                val code = c.responseCode
                if (code in 200..399) "Opens" else "Refused (HTTP $code)"
            } finally { c.disconnect() }
        } catch (e: Exception) {
            android.util.Log.w("VpnPanel", "site check of $url failed", e)
            "Did not open (${e.javaClass.simpleName.removeSuffix("Exception")})"
        }
    }
}

@Composable
fun VpnScreen(activity: MainActivity) {
    val state by SfVpnService.state.collectAsState()
    val p = VpnPanel
    val page = activity.tabs.current.url.takeIf { it.startsWith("http") }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                val (title, detail) = when (val s = state) {
                    is State.Connected -> "On: ${s.country}" to "Speed Force goes through a server in ${s.country}. Other apps are not affected."
                    is State.Connecting -> "Connecting to ${s.country}…" to s.step
                    is State.Failed -> "Could not connect to ${s.country}" to s.reason
                    State.Off -> "Off" to "Free VPN Gate servers, run by volunteers. Only Speed Force uses it."
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(detail, fontSize = 13.sp, color = Color.Gray)
                if (state is State.Connected || state is State.Connecting) {
                    OutlinedButton({ p.cancel(activity) }, Modifier.padding(top = 6.dp)) { Text("Disconnect") }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // While connected the test would measure through the VPN, so it waits until it is off
            Button(
                { p.findCountries(activity, fresh = p.countries.isNotEmpty()) },
                enabled = p.busy == null && state !is State.Connected && state !is State.Connecting,
            ) {
                Text(if (p.countries.isEmpty()) "Find countries" else "Test again")
            }
            if (page != null) {
                OutlinedButton(
                    { activity.withVpnPermission { p.findWhereSiteOpens(activity, page) } },
                    enabled = p.busy == null,
                ) { Text("Where does this site open?") }
            }
        }
        p.busy?.let { b ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(b, Modifier.weight(1f), fontSize = 13.sp)
                TextButton({ p.cancel(activity) }) { Text("Stop") }
            }
        }
        p.error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
        if (p.siteResult.isNotEmpty()) {
            Text("Site: ${p.checkedSite}", fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            "Servers are run by volunteers and can see traffic that is not encrypted (http pages). Secure (https) pages stay encrypted.",
            fontSize = 11.sp, color = Color.Gray,
        )

        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Countries where the site opened come first
            val list = if (p.siteResult.isEmpty()) p.countries
            else p.countries.sortedBy { if (p.siteResult[it.code] == "Opens") 0 else if (p.siteResult.containsKey(it.code)) 1 else 2 }
            items(list, key = { it.code }) { c ->
                val on = (state as? State.Connected)?.code == c.code
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                        val reach = if (c.ms >= 0) "answers in ${c.ms} ms" else "no quick answer"
                        Text("${c.servers.size} server${if (c.servers.size == 1) "" else "s"} · $reach", fontSize = 12.sp, color = Color.Gray)
                        p.siteResult[c.code]?.let { r ->
                            Text(r, fontSize = 12.sp, color = if (r == "Opens") Color(0xFF3DAA5C) else Color(0xFFD9822B))
                        }
                    }
                    if (on) Text("Connected", fontSize = 12.sp, color = Color(0xFF3DAA5C))
                    else TextButton({ activity.withVpnPermission { p.connect(activity, c) } }, enabled = p.busy == null) { Text("Connect") }
                }
            }
        }
    }
}
