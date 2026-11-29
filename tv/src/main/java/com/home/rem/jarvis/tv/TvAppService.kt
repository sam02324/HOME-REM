package com.home.rem.jarvis.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.home.rem.jarvis.bridge.AppBridge
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.security.auth.x500.X500Principal

internal object TvSetupState {
    data class Pairing(val code: String, val expiresAt: Long)

    @Volatile var pairing: Pairing? = null
    @Volatile var status = "App control is off."
    @Volatile var visible = false

    fun preferences(context: Context) = context.getSharedPreferences("app_control", Context.MODE_PRIVATE)

    fun start(context: Context) {
        val intent = Intent(context, TvAppService::class.java)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }

    fun currentPairing() = pairing?.takeIf { SystemClock.elapsedRealtime() < it.expiresAt }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED &&
            TvSetupState.preferences(context).getBoolean("enabled", false)
        ) runCatching { TvSetupState.start(context) }
    }
}

class TvAppService : Service() {
    @Volatile private var running = false
    @Volatile private var server: SSLServerSocket? = null
    @Volatile private var activeClient: SSLSocket? = null
    private var listener: Thread? = null
    private val apps by lazy { InstalledTvApps(this) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!TvSetupState.preferences(this).getBoolean("enabled", false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, notification())
        if (!running) {
            running = true
            TvSetupState.status = "Starting local app control…"
            listener = Thread(::listen, "Jarvis TV app control").apply { start() }
        }
        return START_STICKY
    }

    private fun listen() {
        try {
            val (context, fingerprint) = serverIdentity()
            (context.serverSocketFactory.createServerSocket(AppBridge.PORT, 4) as SSLServerSocket).use { socket ->
                server = socket
                socket.enabledProtocols = arrayOf("TLSv1.2")
                TvSetupState.status = "Local app control is running."
                while (running) {
                    (socket.accept() as SSLSocket).use { client ->
                        activeClient = client
                        val ip = client.inetAddress
                        if (ip.isLoopbackAddress || (ip is Inet4Address && (ip.isSiteLocalAddress || ip.isLinkLocalAddress))) {
                            runCatching { respond(client, fingerprint) }
                                .onFailure { Log.d("JarvisAppControl", "Connection closed: ${it.javaClass.simpleName}") }
                        }
                        activeClient = null
                    }
                }
            }
        } catch (error: Exception) {
            if (running) {
                Log.w("JarvisAppControl", "App control stopped: ${error.javaClass.simpleName}")
                TvSetupState.status = "Couldn’t start app control. Open this screen and try again."
                stopSelf()
            }
        }
    }

    private fun respond(socket: SSLSocket, fingerprint: String) {
        socket.soTimeout = 5_000
        socket.startHandshake()
        val input = DataInputStream(socket.inputStream.buffered())
        val output = DataOutputStream(socket.outputStream.buffered())
        if (input.readUTF() != AppBridge.MAGIC) return
        val command = input.readUTF()
        if (command == AppBridge.PAIR) {
            pair(input, output, fingerprint)
            return
        }
        val expected = TvSetupState.preferences(this).getString("token", null)
        val supplied = input.readUTF()
        if (expected == null || !AppBridge.matches(expected, supplied)) {
            output.error("Pair the phone with Jarvis TV Companion again.")
            return
        }
        when (command) {
            AppBridge.LIST -> {
                val catalog = apps.list().take(AppBridge.MAX_APPS)
                output.writeUTF(AppBridge.OK)
                output.writeInt(catalog.size)
                for (app in catalog) {
                    output.writeUTF(app.name.take(256))
                    output.writeUTF(app.packageName)
                }
                output.flush()
            }
            AppBridge.LAUNCH -> {
                val name = input.readUTF()
                val error = apps.launch(name)
                if (error == null) {
                    output.writeUTF(AppBridge.OK)
                    output.flush()
                } else output.error(error)
            }
        }
    }

    private fun pair(input: DataInputStream, output: DataOutputStream, fingerprint: String) {
        val clientNonce = input.readUTF()
        if (!AppBridge.isNonce(clientNonce)) return
        val pairing = TvSetupState.currentPairing() ?: return output.error("Show a new pairing code on the TV first.")
        val serverNonce = AppBridge.nonce()
        output.writeUTF(AppBridge.OK)
        output.writeUTF(serverNonce)
        output.writeUTF(AppBridge.proof(pairing.code, "tv", fingerprint, clientNonce, serverNonce))
        output.flush()

        val proof = input.readUTF()
        val expected = AppBridge.proof(pairing.code, "phone", fingerprint, clientNonce, serverNonce)
        if (TvSetupState.currentPairing() !== pairing || !AppBridge.matches(expected, proof)) {
            output.error("The TV pairing code did not match.")
            return
        }
        val token = AppBridge.nonce()
        TvSetupState.preferences(this).edit().putString("token", token).apply()
        TvSetupState.pairing = null
        output.writeUTF(AppBridge.OK)
        output.writeUTF(token)
        output.flush()
    }

    private fun DataOutputStream.error(message: String) {
        writeUTF("error")
        writeUTF(message)
        flush()
    }

    private fun serverIdentity(): Pair<SSLContext, String> {
        val alias = "jarvis-tv-apps"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(alias)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                        KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512, KeyProperties.DIGEST_SHA1)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                    .setCertificateSubject(X500Principal("CN=Jarvis TV"))
                    .build())
                generateKeyPair()
            }
        }
        val certificate = store.getCertificate(alias) as X509Certificate
        val keys = ServerKey(alias, store.getKey(alias, null) as PrivateKey, certificate)
        val context = SSLContext.getInstance("TLSv1.2").apply { init(arrayOf(keys), null, null) }
        return context to AppBridge.fingerprint(certificate.encoded)
    }

    private class ServerKey(private val alias: String, private val key: PrivateKey, private val cert: X509Certificate) : X509KeyManager {
        override fun getClientAliases(keyType: String, issuers: Array<Principal>?) = null
        override fun chooseClientAlias(keyType: Array<String>, issuers: Array<Principal>?, socket: Socket?) = null
        override fun getServerAliases(keyType: String, issuers: Array<Principal>?) =
            if (keyType.startsWith("RSA")) arrayOf(alias) else null
        override fun chooseServerAlias(keyType: String, issuers: Array<Principal>?, socket: Socket?) =
            alias.takeIf { keyType.startsWith("RSA") }
        override fun getCertificateChain(alias: String?) = if (alias == this.alias) arrayOf(cert) else null
        override fun getPrivateKey(alias: String?) = key.takeIf { alias == this.alias }
    }

    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val channel = "jarvis-tv-connection"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(channel, "Jarvis TV app control", NotificationManager.IMPORTANCE_LOW))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_menu_slideshow)
            .setContentTitle("Jarvis TV app control")
            .setContentText("Waiting for your paired phone on the home network")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, TvSetupActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        runCatching { activeClient?.close() }
        runCatching { server?.close() }
        listener?.interrupt()
        if (TvSetupState.status == "Local app control is running.") TvSetupState.status = "App control is off."
        super.onDestroy()
    }
}
