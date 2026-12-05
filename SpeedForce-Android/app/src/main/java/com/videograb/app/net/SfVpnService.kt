package com.videograb.app.net

import android.content.Context
import android.content.Intent
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.FileDescriptor
import kotlin.concurrent.thread

/**
 * Connects Speed Force (and only Speed Force: other apps are not affected) to a VPN Gate server.
 *
 * The connection itself is made by OpenVPN (the program from "OpenVPN for Android", shipped as
 * libovpnexec.so + libopenvpn.so). This service starts it, answers its questions over its control
 * socket (keep this connection outside the VPN, open the VPN device, ...) and shows the state.
 */
class SfVpnService : VpnService() {

    sealed class State {
        object Off : State()
        data class Connecting(val country: String, val step: String) : State()
        data class Connected(val country: String, val code: String, val server: String) : State()
        data class Failed(val country: String, val reason: String) : State()
    }

    companion object {
        private const val TAG = "SfVpn"
        private const val EXTRA_CONFIG = "config"
        private const val EXTRA_COUNTRY = "country"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_SERVER = "server"
        private const val ACTION_STOP = "stop"

        private val _state = MutableStateFlow<State>(State.Off)
        val state: StateFlow<State> = _state

        fun start(context: Context, s: VpnGate.Server) {
            // At once, so callers waiting for the outcome never read the previous connection's state
            _state.value = State.Connecting(s.country, "Starting")
            context.startService(
                Intent(context, SfVpnService::class.java)
                    .putExtra(EXTRA_CONFIG, s.config).putExtra(EXTRA_COUNTRY, s.country)
                    .putExtra(EXTRA_CODE, s.code).putExtra(EXTRA_SERVER, s.ip)
            )
        }

        fun stop(context: Context) {
            if (_state.value is State.Off) return
            context.startService(Intent(context, SfVpnService::class.java).setAction(ACTION_STOP))
        }
    }

    private var process: Process? = null
    private var mgmt: LocalSocket? = null
    private var server: LocalServerSocket? = null
    private var tun: ParcelFileDescriptor? = null
    private val log = ArrayDeque<String>()
    private var country = ""
    private var code = ""
    private var serverIp = ""
    @Volatile private var stopping = false
    @Volatile private var generation = 0

    // Collected from OpenVPN's questions before it asks to open the VPN device
    private var ip: String? = null
    private var prefix = 32
    private var mtu = 1500
    private val dns = mutableListOf<String>()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(); _state.value = State.Off; stopSelf(); return START_NOT_STICKY
        }
        val cfg = intent?.getStringExtra(EXTRA_CONFIG) ?: return START_NOT_STICKY
        shutdown()
        country = intent.getStringExtra(EXTRA_COUNTRY) ?: ""
        code = intent.getStringExtra(EXTRA_CODE) ?: ""
        serverIp = intent.getStringExtra(EXTRA_SERVER) ?: ""
        stopping = false
        val gen = ++generation
        _state.value = State.Connecting(country, "Starting")
        thread(name = "vpn-run") { run(cfg, gen) }
        return START_NOT_STICKY
    }

    private fun run(serverConfig: String, gen: Int) {
        try {
            val sock = File(cacheDir, "vpnctl")
            sock.delete()
            val local = LocalSocket()
            local.bind(LocalSocketAddress(sock.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            server = LocalServerSocket(local.fileDescriptor)

            val lib = applicationInfo.nativeLibraryDir
            val pb = ProcessBuilder("$lib/libovpnexec.so", "--config", "stdin").redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = lib
            pb.environment()["TMPDIR"] = cacheDir.absolutePath
            val p = pb.start()
            process = p
            p.outputStream.use { it.write(buildConfig(serverConfig, sock.absolutePath).toByteArray()) }
            thread(name = "vpn-log") {
                runCatching { p.inputStream.bufferedReader().forEachLine { remember(it) } }
                if (gen == generation && !stopping) fail("OpenVPN stopped")
            }
            val s = server!!.accept()
            mgmt = s
            runCatching { server?.close() }
            control(s, gen)
        } catch (e: Exception) {
            Log.w(TAG, "vpn run", e)
            if (gen == generation && !stopping) fail(e.message ?: e.toString())
        }
    }

    private fun buildConfig(serverConfig: String, sockPath: String): String {
        // The server's own settings, minus lines that would fight with the ones below
        val drop = Regex("^\\s*(verb|management\\S*|auth-user-pass|script-security|up|down|route-up|dev-node|log\\S*)\\b.*", RegexOption.IGNORE_CASE)
        val own = serverConfig.lines().filterNot { drop.matches(it) }.joinToString("\n")
        return """
management $sockPath unix
management-client
management-query-passwords
management-hold
machine-readable-output
ifconfig-nowarn
verb 3
connect-retry-max 1
connect-timeout 15
resolv-retry 0
data-ciphers AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-128-CBC:AES-256-CBC
data-ciphers-fallback AES-128-CBC
auth-user-pass
$own
""".trimStart()
    }

    /** Reads OpenVPN's control socket line by line and answers it. */
    private fun control(s: LocalSocket, gen: Int) {
        val out = s.outputStream
        fun send(cmd: String) = synchronized(out) { out.write(cmd.toByteArray()); out.flush() }
        send("version 3\n")
        val inp = s.inputStream
        val buf = ByteArray(4096)
        val fds = ArrayDeque<FileDescriptor>()
        var pending = ""
        while (gen == generation) {
            val n = inp.read(buf)
            if (n < 0) break
            s.ancillaryFileDescriptors?.let { fds.addAll(it) }
            pending += String(buf, 0, n, Charsets.UTF_8)
            while (true) {
                val nl = pending.indexOf('\n')
                if (nl < 0) break
                val line = pending.substring(0, nl).trimEnd('\r')
                pending = pending.substring(nl + 1)
                handle(line, fds, s, ::send)
            }
        }
    }

    private fun handle(line: String, fds: ArrayDeque<FileDescriptor>, s: LocalSocket, send: (String) -> Unit) {
        when {
            line.startsWith(">HOLD:") -> { send("hold release\n"); send("state on\n") }
            line.startsWith(">LOG:") -> remember(line.substringAfter(">LOG:").split(",", limit = 3).getOrElse(2) { line })
            line.startsWith(">STATE:") -> {
                // >STATE:time,NAME,detail,local ip,remote ip,...
                val f = line.substringAfter(">STATE:").split(",")
                when (val name = f.getOrElse(1) { "" }) {
                    "CONNECTED" -> if (f.getOrElse(2) { "" } == "SUCCESS") _state.value = State.Connected(country, code, serverIp)
                        else fail("The server refused the connection")
                    "EXITING" -> if (!stopping) fail(lastError())
                    "RECONNECTING" -> _state.value = State.Connecting(country, "Reconnecting (${f.getOrElse(2) { "" }.lowercase()})")
                    else -> if (_state.value !is State.Connected) _state.value = State.Connecting(country, stepName(name))
                }
            }
            line.startsWith(">PASSWORD:") -> {
                // VPN Gate servers accept anyone; their documented user name and password are "vpn"
                if (line.contains("Need 'Auth'")) { send("username 'Auth' vpn\n"); send("password 'Auth' vpn\n") }
                else if (line.contains("Verification Failed")) fail("The server refused the login")
            }
            line.startsWith(">NEED-OK:") || line.startsWith("PROTECTFD:") -> {
                val what = Regex("'([^']+)'").find(line)?.groupValues?.get(1) ?: if (line.startsWith("PROTECTFD:")) "PROTECTFD" else ""
                val extra = line.substringAfter("MSG:", "").trim()
                var answer = "ok"
                when (what) {
                    "PROTECTFD" -> fds.removeFirstOrNull()?.let { fd ->
                        // Keep OpenVPN's own connection to the server outside the VPN
                        ParcelFileDescriptor.dup(fd).use { protect(it.fd) }
                        runCatching { android.system.Os.close(fd) }
                    }
                    "IFCONFIG" -> extra.split(" ").let { p ->
                        // ip, netmask (or peer address), mtu, topology
                        ip = p.getOrNull(0); mtu = p.getOrNull(2)?.toIntOrNull() ?: 1500
                        prefix = if (p.getOrNull(3) == "subnet") maskBits(p.getOrNull(1)) else 32
                    }
                    "DNSSERVER" -> dns += extra
                    "ROUTE", "ROUTE6", "IFCONFIG6", "DNS6SERVER", "DNSDOMAIN", "HTTPPROXY" -> {}
                    "PERSIST_TUN_ACTION" -> answer = "OPEN_BEFORE_CLOSE"
                    "OPENTUN" -> {
                        val pfd = openTun()
                        if (pfd == null) answer = "cancel" else {
                            s.setFileDescriptorsForSend(arrayOf(pfd.fileDescriptor))
                            send("needok 'OPENTUN' ok\n")
                            s.setFileDescriptorsForSend(null)
                            tun?.close(); tun = pfd
                            return
                        }
                    }
                }
                if (what.isNotEmpty() && line.startsWith(">NEED-OK:")) send("needok '$what' $answer\n")
            }
        }
    }

    private fun openTun(): ParcelFileDescriptor? {
        val addr = ip ?: return null.also { fail("The server gave no address") }
        return try {
            Builder()
                .setSession("Speed Force VPN · $country")
                .setMtu(mtu)
                .addAddress(addr, prefix)
                // Everything this app sends goes through the server
                .addRoute("0.0.0.0", 0)
                .apply { (dns.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }).forEach { runCatching { addDnsServer(it) } } }
                // Only this app: the rest of the phone keeps its normal connection
                .addAllowedApplication(packageName)
                .establish()
        } catch (e: Exception) {
            fail("Android refused the VPN: ${e.message}"); null
        }
    }

    private fun maskBits(mask: String?): Int =
        mask?.split(".")?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }
            ?.sumOf { Integer.bitCount(it) } ?: 32

    private fun stepName(s: String) = when (s) {
        "CONNECTING", "RESOLVE", "TCP_CONNECT" -> "Reaching the server"
        "WAIT" -> "Waiting for the server"
        "AUTH" -> "Logging in"
        "GET_CONFIG" -> "Getting settings"
        "ASSIGN_IP", "ADD_ROUTES" -> "Setting up"
        else -> s.lowercase().replaceFirstChar { it.uppercase() }
    }

    private fun remember(line: String) {
        synchronized(log) { log.addLast(line); while (log.size > 80) log.removeFirst() }
        Log.d(TAG, line)
    }

    private fun lastError(): String = synchronized(log) {
        log.lastOrNull { Regex("(?i)error|fail|refused|timeout|timed out|cannot|unreachable").containsMatchIn(it) }
            ?.replace(Regex("^\\S+,\\S+,"), "")?.take(160)
    } ?: "The connection ended"

    private fun fail(reason: String) {
        if (stopping) return
        Log.w(TAG, "failed: $reason")
        _state.value = State.Failed(country, reason)
        stopping = true
        thread { shutdown(); stopSelf() }
    }

    private fun shutdown() {
        stopping = true
        generation++
        runCatching { mgmt?.outputStream?.let { it.write("signal SIGTERM\n".toByteArray()); it.flush() } }
        val p = process
        if (p != null) {
            runCatching { if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) p.destroy() }
        }
        runCatching { mgmt?.close() }
        runCatching { server?.close() }
        runCatching { tun?.close() }
        process = null; mgmt = null; server = null; tun = null
        ip = null; dns.clear()
    }

    override fun onRevoke() {
        // Another VPN app took over, or the user turned it off in Android's settings
        shutdown(); _state.value = State.Off; stopSelf()
    }

    override fun onDestroy() {
        if (_state.value !is State.Failed) { shutdown(); _state.value = State.Off }
        super.onDestroy()
    }
}
