package com.home.rem.jarvis

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.Closeable
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

// Protocol fields follow the documented schemas in tronikos/androidtvremote2.
internal object TvRemote {
    private const val KEY_ALIAS = "jarvis_android_tv_remote"
    private const val REMOTE_PORT = 6466
    private const val PAIRING_PORT = 6467
    private val io = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var awaitingCode: Pairing? = null // Accessed only on the I/O thread.
    @Volatile private var waitingForApp: AppLaunch? = null

    fun paired(context: Context, target: WakeTarget) = pin(context, target) != null

    fun beginPairing(context: Context, target: WakeTarget, result: (String?) -> Unit) {
        val app = context.applicationContext
        io.execute {
            finishWaiting()
            val error = runCatching {
                val client = clientKey()
                val link = open(app, target, PAIRING_PORT, client, null)
                try {
                    val encoding = TvWire().number(1, 3).number(2, 6) // Six hexadecimal symbols.
                    link.exchange(10, TvWire().text(1, "atvremote").text(2, "Jarvis"), 11)
                    link.exchange(20, TvWire().child(1, encoding).number(3, 1), 20)
                    link.exchange(30, TvWire().child(1, encoding).number(2, 1), 31)
                    val session = Pairing(target, link, client.certificate.publicKey as RSAPublicKey)
                    awaitingCode = session
                    io.schedule({ if (awaitingCode === session) finishWaiting() }, 90, TimeUnit.SECONDS)
                } catch (exception: Exception) {
                    runCatching { link.close() }
                    throw exception
                }
            }.exceptionOrNull()
            main.post { result(if (error != null) explain(error, "Could not start pairing. Turn on the TV and check its address.") else null) }
        }
    }

    fun enterCode(context: Context, code: String, result: (String?) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val pending = awaitingCode
            val error = when {
                pending == null -> "Pairing expired. Start pairing again on the TV."
                else -> runCatching {
                    val server = pending.link.peer.publicKey as RSAPublicKey
                    val client = pending.publicKey
                    val secret = tvPairingSecret(code, client.modulus, client.publicExponent, server.modulus, server.publicExponent)
                    if (secret == null) return@runCatching "That code did not match. Check all six characters on the TV."
                    try {
                        pending.link.exchange(40, TvWire().bytes(1, secret), 41)
                        val hash = sha256(pending.link.peer)
                        preferences(app).edit().putString(pending.target.macAddress, Base64.encodeToString(hash, Base64.NO_WRAP)).apply()
                        null
                    } finally {
                        finishWaiting()
                    }
                }.getOrElse { explain(it, "Pairing did not finish. Start pairing again.") }
            }
            main.post { result(error) }
        }
    }

    fun cancelPairing() { io.execute(::finishWaiting) }

    fun request(context: Context, target: WakeTarget, action: TvRemoteAction, result: (String) -> Unit) {
        val app = context.applicationContext
        io.execute {
            if (action is TvRemoteAction.Launch || action == TvRemoteAction.Key.Standby) {
                waitingForApp?.let { finishLaunch(it, "The pending app launch was cancelled.") }
            }
            if (action is TvRemoteAction.Launch) {
                val launch = AppLaunch(app, target, action, result)
                waitingForApp = launch
                tryLaunch(launch)
            } else {
                val response = runCatching {
                    val standbyConfirmed = withLink(app, target) { link ->
                        val sent = link.frames.send(action)
                        action == TvRemoteAction.Key.Standby && (!sent || link.confirmStandby())
                    }
                    when (action) {
                        TvRemoteAction.Key.Standby -> if (standbyConfirmed) "The TV reported standby."
                            else "Standby command sent. Check whether the picture turned off."
                        is TvRemoteAction.SetVolume -> "The TV confirmed volume ${action.level}."
                        else -> "Sent the ${action.label.lowercase()} command to the TV."
                    }
                }.getOrElse { explain(it, "Couldn’t send the command. Check that the TV is on and connected.") }
                main.post { result(response) }
            }
        }
    }

    private fun send(context: Context, target: WakeTarget, action: TvRemoteAction): Boolean =
        withLink(context, target) { it.frames.send(action) }

    private fun <T> withLink(context: Context, target: WakeTarget, use: (Link) -> T): T {
        val trusted = pin(context, target) ?: throw RemoteProblem("Open Jarvis Settings → Pair TV to enable power off, Home, and volume.")
        return open(context, target, REMOTE_PORT, clientKey(), trusted).use(use)
    }

    private fun tryLaunch(launch: AppLaunch) {
        if (waitingForApp !== launch) return
        val sent = try {
            send(launch.context, launch.target, launch.action)
        } catch (_: RemoteUnavailable) {
            false
        } catch (exception: Exception) {
            finishLaunch(launch, explain(exception, "Couldn’t send the request to open ${launch.action.appName}."))
            return
        }
        val deadline = launch.wakeDeadline
        when {
            sent -> finishLaunch(launch, "Sent the request to open ${launch.action.appName}. Check the TV screen.")
            deadline == null -> {
                launch.wakeDeadline = SystemClock.elapsedRealtime() + 90_000L
                main.post {
                    if (waitingForApp !== launch) return@post
                    TvWake.requestSignal(launch.context, launch.target) { problem ->
                        io.execute {
                            if (waitingForApp === launch) {
                                if (problem == null) retryLaunch(launch) else finishLaunch(launch, problem)
                            }
                        }
                    }
                }
            }
            SystemClock.elapsedRealtime() >= deadline ->
                finishLaunch(launch, "The TV didn’t come online in time to open ${launch.action.appName}. Try again after the picture appears.")
            else -> retryLaunch(launch)
        }
    }

    private fun retryLaunch(launch: AppLaunch) {
        io.schedule({ tryLaunch(launch) }, 2, TimeUnit.SECONDS)
    }

    private fun finishLaunch(launch: AppLaunch, message: String) {
        waitingForApp = null
        main.post { launch.result(message) }
    }

    private fun finishWaiting() {
        val old = awaitingCode
        awaitingCode = null
        runCatching { old?.link?.close() }
    }

    private fun preferences(context: Context) = context.getSharedPreferences("tv_pairing", Context.MODE_PRIVATE)

    private fun pin(context: Context, target: WakeTarget): ByteArray? =
        preferences(context).getString(target.macAddress, null)?.let { Base64.decode(it, Base64.NO_WRAP) }

    private fun explain(error: Throwable, fallback: String) = when (error) {
        is RemoteProblem, is UnsupportedTvAction -> error.message ?: fallback
        else -> fallback
    }

    @Suppress("DEPRECATION") // The relevant Wi-Fi can be active while mobile data is the default route.
    private fun open(context: Context, target: WakeTarget, port: Int, client: ClientKey, pinned: ByteArray?): Link {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager.allNetworks.firstOrNull { candidate ->
            manager.getNetworkCapabilities(candidate)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                manager.getLinkProperties(candidate)?.linkAddresses?.any { link ->
                    val local = link.address as? Inet4Address ?: return@any false
                    subnetBroadcast(local, link.prefixLength, target.address) != null
                } == true
        } ?: throw RemoteProblem("Connect the phone to the same Wi-Fi as the TV.")
        val sslContext = SSLContext.getInstance("TLSv1.2").apply {
            init(arrayOf(client), arrayOf(TvCertificateTrust(pinned)), null)
        }
        val raw = network.socketFactory.createSocket()
        try {
            try {
                raw.connect(InetSocketAddress(target.address, port), 3_000)
            } catch (exception: IOException) {
                if (port == REMOTE_PORT &&
                    (exception is ConnectException || exception is SocketTimeoutException || exception is NoRouteToHostException)
                ) {
                    throw RemoteUnavailable(exception)
                }
                throw exception
            }
            val tls = sslContext.socketFactory.createSocket(raw, target.address.hostAddress, port, true) as SSLSocket
            tls.enabledProtocols = arrayOf("TLSv1.2")
            tls.soTimeout = 5_000
            tls.startHandshake()
            return Link(tls, tls.session.peerCertificates.first() as X509Certificate)
        } catch (exception: Exception) {
            runCatching { raw.close() }
            throw exception
        }
    }

    private fun clientKey(): ClientKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(KEY_ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
                initialize(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2_048)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setCertificateSubject(X500Principal("CN=Jarvis"))
                    .build())
                generateKeyPair()
            }
        }
        return ClientKey(store.getKey(KEY_ALIAS, null) as PrivateKey, store.getCertificate(KEY_ALIAS) as X509Certificate)
    }

    private class ClientKey(private val key: PrivateKey, val certificate: X509Certificate) : X509KeyManager {
        override fun getClientAliases(keyType: String, issuers: Array<Principal>?) =
            if (keyType.startsWith("RSA")) arrayOf(KEY_ALIAS) else null
        override fun chooseClientAlias(keyType: Array<String>, issuers: Array<Principal>?, socket: Socket?) =
            KEY_ALIAS.takeIf { keyType.any { name -> name.startsWith("RSA") } }
        override fun getServerAliases(keyType: String, issuers: Array<Principal>?) = null
        override fun chooseServerAlias(keyType: String, issuers: Array<Principal>?, socket: Socket?) = null
        override fun getCertificateChain(alias: String?) = if (alias == KEY_ALIAS) arrayOf(certificate) else null
        override fun getPrivateKey(alias: String?) = key.takeIf { alias == KEY_ALIAS }
    }

    private class TvCertificateTrust(private val pinned: ByteArray?) : X509TrustManager {
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("Jarvis only connects as a client")
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val cert = chain.firstOrNull() ?: throw CertificateException("Missing TV certificate")
            cert.checkValidity()
            if (cert.publicKey !is RSAPublicKey) throw CertificateException("Unsupported TV certificate")
            // During explicit pairing the code verifies both keys before a certificate is saved.
            // Every later connection requires the exact certificate that the user paired.
            if (pinned != null && !MessageDigest.isEqual(pinned, sha256(cert))) {
                throw CertificateException("The TV certificate changed")
            }
        }
    }

    private class Link(private val socket: SSLSocket, val peer: X509Certificate) : Closeable {
        val frames = TvFrames(socket.inputStream, socket.outputStream)
        override fun close() = socket.close()

        fun confirmStandby(): Boolean {
            socket.soTimeout = 3_000
            return frames.confirmStandby()
        }

        fun exchange(field: Int, body: TvWire, expected: Int) {
            frames.write(TvWire().number(1, 2).number(2, 200).child(field, body))
            val response = frames.read()
            if (response.number(2) != 200 || response.child(expected) == null) throw IOException("Unexpected pairing response")
        }

    }

    private data class Pairing(val target: WakeTarget, val link: Link, val publicKey: RSAPublicKey)
    private class AppLaunch(
        val context: Context,
        val target: WakeTarget,
        val action: TvRemoteAction.Launch,
        val result: (String) -> Unit,
        var wakeDeadline: Long? = null,
    )
    private class RemoteUnavailable(cause: IOException) : IOException(cause)
    private class RemoteProblem(override val message: String) : IOException(message)

    private fun sha256(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
}
