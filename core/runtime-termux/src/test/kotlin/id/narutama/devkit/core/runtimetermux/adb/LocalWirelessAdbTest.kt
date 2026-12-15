package id.narutama.devkit.core.runtimetermux.adb

import id.narutama.devkit.core.common.Sha256Hasher
import id.narutama.devkit.core.security.PinnedLoopbackTls
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.security.KeyPairGenerator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWirelessAdbTest {

    @Test
    fun adbPacketRoundTripPreservesHeaderPayloadAndChecksum() {
        val payload = "shell:logcat -d\u0000".toByteArray()
        val packet = AdbPacket(AdbPacket.A_OPEN, 7, 0, payload)
        val encoded = packet.encode()
        val decoded = AdbPacket.readFrom(DataInputStream(ByteArrayInputStream(encoded)))

        assertEquals(AdbPacket.A_OPEN, decoded.command)
        assertEquals(7, decoded.arg0)
        assertEquals(0, decoded.arg1)
        assertArrayEquals(payload, decoded.data)
    }

    @Test
    fun pairingInputParserAcceptsFlexibleFormats() {
        assertEquals(
            PairingInputParser.ParsedPairing("123456", 37123),
            PairingInputParser.parse("123456", fallbackPort = 37123)
        )
        assertEquals(
            PairingInputParser.ParsedPairing("654321", 41234),
            PairingInputParser.parse("654321:41234")
        )
        assertEquals(
            PairingInputParser.ParsedPairing("654321", 41234),
            PairingInputParser.parse("41234 654321")
        )
        assertNull(PairingInputParser.parse("12345"))
        assertNull(PairingInputParser.parse("abcdef:37123"))
    }

    @Test
    fun pairingRejectsAmbiguousCodesAndInvalidPorts() {
        assertNull(PairingInputParser.parse("123456:000123"))
        assertNull(PairingInputParser.parse("123456", fallbackPort = 65536))
        assertNull(PairingInputParser.parse("123456:-7"))
        assertNull(PairingInputParser.parse("１２３４５６"))
    }

    @Test
    fun wirelessAdbAcceptsOnlyLocalEndpointsAndExplicitSuccess() {
        assertEquals("127.0.0.1:40000", AdbEndpoint.local("localhost", 40000))
        assertThrows(IllegalArgumentException::class.java) { AdbEndpoint.local("192.0.2.1", 40000) }
        assertThrows(IllegalArgumentException::class.java) { AdbEndpoint.local("127.0.0.1", 0) }
        val endpoint = AdbEndpoint.local("127.0.0.1", 40000)
        assertTrue(AdbEndpoint.connected("already connected to $endpoint", endpoint))
        assertTrue(AdbEndpoint.connected("connected to $endpoint", endpoint))
        assertTrue(AdbEndpoint.paired("Successfully paired to $endpoint [guid=example]", endpoint))
        assertFalse(AdbEndpoint.connected("failed to connect to $endpoint", endpoint))
        assertFalse(AdbEndpoint.connected("connected to ${endpoint}1", endpoint))
        assertFalse(AdbEndpoint.paired("Failed to pair to $endpoint", endpoint))
    }

    @Test
    fun directAdbRequiresTlsAndAnExactCertificatePin() {
        assertThrows(IllegalArgumentException::class.java) {
            AdbPacket(AdbPacket.A_CNXN, 0, 0).requireTlsUpgrade()
        }
        AdbPacket(AdbPacket.A_STLS, AdbPacket.STLS_VERSION, 0).requireTlsUpgrade()

        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val der = SelfSignedCertDerBuilder.build(keyPair, "CN=LocalTest")
        val leaf = CertificateFactory.getInstance("X.509")
            .generateCertificate(der.inputStream()) as X509Certificate
        val manager = PinnedLoopbackTls.trustManager(Sha256Hasher.sha256Hex(der))
        manager.checkServerTrusted(arrayOf(leaf), "RSA")
        assertThrows(CertificateException::class.java) {
            PinnedLoopbackTls.trustManager("0".repeat(64)).checkServerTrusted(arrayOf(leaf), "RSA")
        }
        assertThrows(CertificateException::class.java) { manager.checkServerTrusted(emptyArray(), "RSA") }
        assertThrows(CertificateException::class.java) { manager.checkClientTrusted(arrayOf(leaf), "RSA") }
        assertThrows(IllegalArgumentException::class.java) { PinnedLoopbackTls.trustManager("x".repeat(64)) }
    }

    @Test
    fun logcatRequiresOnePositivePidAndAValidPackage() {
        assertTrue(AdbTarget.validPackage("com.example.myApp_debug"))
        assertFalse(AdbTarget.validPackage("com.example.app; exit"))
        assertFalse(AdbTarget.validPackage(""))
        assertEquals(42, AdbTarget.processId("42\n"))
        for (value in listOf("", "0", "-1", "42 43", "not running")) {
            assertNull(AdbTarget.processId(value))
        }
    }
}
