package com.home.rem.jarvis

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.home.rem.jarvis.bridge.AppBridge
import com.home.rem.jarvis.bridge.TvAppEntry
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import org.json.JSONArray

internal object InstalledApps {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val launchSequence = AtomicInteger()
    private val methods = Regex("^(?:(?:turn on|wake) (?:the )?tv and )?(?:open|launch|start) (.+?)(?: on (?:the |my )?tv| on the television)?$")
    private val accents = Regex("\\p{M}")
    private val separators = Regex("[^\\p{L}\\p{N}]+")

    fun requestedName(command: String): String? =
        methods.matchEntire(TvRequest.requestWords(command))?.groupValues?.get(1)?.take(256)

    fun normalizedName(name: String): String = Normalizer.normalize(name.lowercase(Locale.ROOT).replace("+", " plus "), Normalizer.Form.NFD)
        .replace(accents, "").replace(separators, " ").trim()

    fun paired(context: Context, tv: WakeTarget) = credential(context, tv) != null

    fun cached(context: Context, tv: WakeTarget): List<TvAppEntry> = runCatching {
        val entries = JSONArray(storage(context).getString("${tv.macAddress}.catalog", "[]"))
        List(entries.length()) { index ->
            val app = entries.getJSONArray(index)
            TvAppEntry(app.getString(0), app.getString(1))
        }
    }.getOrDefault(emptyList())

    fun voiceNames(context: Context, tv: WakeTarget): Map<String, String> {
        if (!paired(context, tv)) return emptyMap()
        return cached(context, tv).groupBy { normalizedName(it.name) }
            .asSequence().filter { (label, matches) -> label.isNotBlank() && matches.size == 1 }
            .take(200).associate { (label, apps) -> "jarvis open $label" to apps.single().packageName }
    }

    fun pair(context: Context, tv: WakeTarget, entered: String, done: (Result<List<TvAppEntry>>) -> Unit) {
        val code = entered.uppercase(Locale.ROOT).filterNot { it.isWhitespace() || it == '-' }
        if (!AppBridge.validCode(code)) {
            done(Result.failure(BridgeProblem("Enter the 14-character code shown on the TV.")))
            return
        }
        worker.execute {
            val outcome = runCatching {
                val tvCredential = connect(context, tv, AppBridge.PAIR, null) { input, output, fingerprint ->
                    val client = AppBridge.nonce()
                    output.writeUTF(client)
                    output.flush()
                    input.expectOk()
                    val server = input.readUTF()
                    val proof = input.readUTF()
                    if (!AppBridge.isNonce(server) ||
                        !AppBridge.matches(AppBridge.proof(code, "tv", fingerprint, client, server), proof)
                    ) throw BridgeProblem("The code didn’t match. Show a new code on the TV and try again.")
                    output.writeUTF(AppBridge.proof(code, "phone", fingerprint, client, server))
                    output.flush()
                    input.expectOk()
                    val token = input.readUTF()
                    if (!AppBridge.isNonce(token)) throw BridgeProblem("The TV returned an invalid pairing response.")
                    Credential(fingerprint, token)
                }
                storage(context).edit().putString("${tv.macAddress}.fingerprint", tvCredential.fingerprint)
                    .putString("${tv.macAddress}.token", tvCredential.token).apply()
                sync(context, tv, tvCredential)
            }
            outcome.exceptionOrNull()?.let { Log.d("JarvisAppControl", "Companion pairing: ${it.javaClass.simpleName}") }
            main.post { done(outcome) }
        }
    }

    fun refresh(context: Context, tv: WakeTarget, done: (Result<List<TvAppEntry>>) -> Unit) {
        worker.execute {
            val outcome = runCatching { sync(context, tv, requireCredential(context, tv)) }
            main.post { done(outcome) }
        }
    }

    fun launch(context: Context, tv: WakeTarget, name: String, done: (String) -> Unit) {
        val app = context.applicationContext
        val request = launchSequence.incrementAndGet()
        worker.execute {
            launchWhenReady(app, tv, name, request, null, done)
        }
    }

    fun cancelLaunch() { launchSequence.incrementAndGet() }

    private fun launchWhenReady(context: Context, tv: WakeTarget, name: String, request: Int, deadline: Long?, done: (String) -> Unit) {
        fun finish(message: String) { main.post { done(message) } }
        if (launchSequence.get() != request) return finish("The pending app launch was cancelled.")
        try {
            val saved = requireCredential(context, tv)
            val catalog = sync(context, tv, saved)
            val wanted = normalizedName(name)
            val entry = catalog.firstOrNull { it.packageName.equals(name, ignoreCase = true) } ?: run {
                val matches = catalog.filter { normalizedName(it.name) == wanted }
                when {
                    matches.isEmpty() -> throw BridgeProblem("“$name” isn’t in the TV’s launchable apps. Open Installed TV apps to see its exact name.")
                    matches.size > 1 -> throw BridgeProblem("More than one app is called “$name”. Choose one in Installed TV apps.")
                    else -> matches.single()
                }
            }
            connect(context, tv, AppBridge.LAUNCH, saved) { input, output, _ ->
                if (launchSequence.get() != request) throw BridgeProblem("The pending app launch was cancelled.")
                output.writeUTF(entry.packageName)
                output.flush()
                input.expectOk()
            }
            finish("Sent the request to open ${entry.name}. Check the TV screen.")
        } catch (_: TvUnavailable) {
            fun retry(until: Long) {
                worker.schedule({ launchWhenReady(context, tv, name, request, until, done) }, 2, TimeUnit.SECONDS)
            }
            if (deadline == null) {
                val until = SystemClock.elapsedRealtime() + 90_000L
                main.post {
                    if (launchSequence.get() != request) finish("The pending app launch was cancelled.")
                    else TvWake.requestSignal(context, tv) { problem -> if (problem == null) retry(until) else finish(problem) }
                }
            } else if (SystemClock.elapsedRealtime() < deadline) retry(deadline)
            else finish("Jarvis TV Companion stayed offline. Check that the TV is on and app control is enabled.")
        } catch (error: Exception) {
            finish(message(error))
        }
    }

    fun message(error: Throwable): String = when (error) {
        is BridgeProblem -> error.message.orEmpty()
        is TvUnavailable -> "Can’t reach Jarvis TV Companion. Open it on the TV and check the Wi‑Fi and TV IP."
        else -> "Couldn’t connect to Jarvis TV Companion. Check the TV’s IP or pair again."
    }

    private fun sync(context: Context, tv: WakeTarget, selected: Credential): List<TvAppEntry> =
        connect(context, tv, AppBridge.LIST, selected) { input, output, _ ->
            output.flush()
            input.expectOk()
            val size = input.readInt()
            if (size !in 0..AppBridge.MAX_APPS) throw BridgeProblem("The TV returned an invalid app list.")
            val apps = List(size) { TvAppEntry(input.readUTF(), input.readUTF()) }
            val encoded = JSONArray()
            for (entry in apps) encoded.put(JSONArray().put(entry.name).put(entry.packageName))
            storage(context).edit().putString("${tv.macAddress}.catalog", encoded.toString()).apply()
            apps
        }

    private fun DataInputStream.expectOk() {
        if (readUTF() != AppBridge.OK) throw BridgeProblem(readUTF().take(450))
    }

    @Suppress("DEPRECATION")
    private fun <T> connect(
        context: Context,
        target: WakeTarget,
        command: String,
        credential: Credential?,
        read: (DataInputStream, DataOutputStream, String) -> T,
    ): T {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val wifi = manager.allNetworks.firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                manager.getLinkProperties(network)?.linkAddresses?.any { link ->
                    val address = link.address as? Inet4Address ?: return@any false
                    subnetBroadcast(address, link.prefixLength, target.address) != null
                } == true
        } ?: throw BridgeProblem("Connect the phone to the same Wi‑Fi as the TV and check the TV IP.")
        val sslContext = SSLContext.getInstance("TLSv1.2").apply { init(null, arrayOf(TvTrust(credential?.fingerprint)), null) }
        return wifi.socketFactory.createSocket().use { raw ->
            try {
                raw.connect(InetSocketAddress(target.address, AppBridge.PORT), 2_000)
            } catch (error: IOException) {
                if (error is ConnectException || error is SocketTimeoutException || error is NoRouteToHostException) throw TvUnavailable(error)
                throw error
            }
            (sslContext.socketFactory.createSocket(raw, target.address.hostAddress, AppBridge.PORT, true) as SSLSocket).use { link ->
                link.enabledProtocols = arrayOf("TLSv1.2")
                link.soTimeout = 5_000
                link.startHandshake()
                val fingerprint = AppBridge.fingerprint(link.session.peerCertificates.first().encoded)
                val input = DataInputStream(link.inputStream.buffered())
                val output = DataOutputStream(link.outputStream.buffered())
                output.writeUTF(AppBridge.MAGIC)
                output.writeUTF(command)
                credential?.let { output.writeUTF(it.token) }
                read(input, output, fingerprint)
            }
        }
    }

    private class TvTrust(private val fingerprint: String?) : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Client only")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val certificate = chain.firstOrNull() ?: throw CertificateException("Missing TV certificate")
            certificate.checkValidity()
            if (fingerprint != null && !AppBridge.matches(fingerprint, AppBridge.fingerprint(certificate.encoded))) {
                throw CertificateException("TV certificate changed")
            }
        }
    }

    private fun storage(context: Context) = context.getSharedPreferences("installed_tv_apps", Context.MODE_PRIVATE)
    private fun credential(context: Context, tv: WakeTarget): Credential? {
        val preferences = storage(context)
        val fingerprint = preferences.getString("${tv.macAddress}.fingerprint", null) ?: return null
        val token = preferences.getString("${tv.macAddress}.token", null) ?: return null
        return Credential(fingerprint, token)
    }
    private fun requireCredential(context: Context, tv: WakeTarget) =
        credential(context, tv) ?: throw BridgeProblem("Pair Jarvis TV Companion in Settings → Installed TV apps first.")

    private data class Credential(val fingerprint: String, val token: String)
    private class BridgeProblem(message: String) : IOException(message)
    private class TvUnavailable(cause: IOException) : IOException(cause)
}
