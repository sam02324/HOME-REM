package com.home.rem.jarvis

import com.home.rem.jarvis.bridge.AppBridge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBridgeTest {
    @Test fun pairingProofIsBoundToTheTvCertificateAndBothFreshChallenges() {
        val code = AppBridge.makeCode()
        assertTrue(AppBridge.validCode(code))
        val fingerprint = AppBridge.fingerprint(byteArrayOf(42))
        val client = AppBridge.nonce()
        val server = AppBridge.nonce()
        assertTrue(AppBridge.isNonce(client))
        val proof = AppBridge.proof(code, "tv", fingerprint, client, server)
        assertTrue(AppBridge.matches(proof, AppBridge.proof(code, "tv", fingerprint, client, server)))
        assertFalse(AppBridge.matches(proof, AppBridge.proof(code, "phone", fingerprint, client, server)))
        assertFalse(AppBridge.matches(proof, AppBridge.proof(code, "tv", fingerprint, client, AppBridge.nonce())))
        val substitute = AppBridge.fingerprint(byteArrayOf(43))
        assertFalse(AppBridge.matches(proof, AppBridge.proof(code, "tv", substitute, client, server)))
    }
}
