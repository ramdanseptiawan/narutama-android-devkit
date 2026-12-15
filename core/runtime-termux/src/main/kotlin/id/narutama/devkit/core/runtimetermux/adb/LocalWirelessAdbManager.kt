package id.narutama.devkit.core.runtimetermux.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Base64
import id.narutama.devkit.core.common.SecretRedactor
import id.narutama.devkit.core.security.PinnedLoopbackTls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

enum class WirelessAdbConnectionStatus(val label: String) {
    DISCONNECTED("Disconnected"),
    DISCOVERING("Discovering"),
    PAIRING("Pairing"),
    CONNECTING("Connecting"),
    CONNECTED("Connected"),
    ERROR("Error")
}

data class WirelessAdbState(
    val status: WirelessAdbConnectionStatus = WirelessAdbConnectionStatus.DISCONNECTED,
    val discoveredPairingPort: Int? = null,
    val discoveredConnectPort: Int? = null,
    val connectedEndpoint: String? = null,
    val lastMessage: String? = null,
    val isPaired: Boolean = false
)

/**
 * Wire-level ADB protocol packet codec (CNXN, AUTH, STLS, OPEN, OKAY, WRTE, CLSE).
 */
data class AdbPacket(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val data: ByteArray = ByteArray(0)
) {
    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(command)
        buf.putInt(arg0)
        buf.putInt(arg1)
        buf.putInt(data.size)
        buf.putInt(checksum(data))
        buf.putInt(command xor -1)
        if (data.isNotEmpty()) buf.put(data)
        return buf.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdbPacket) return false
        return command == other.command && arg0 == other.arg0 && arg1 == other.arg1 && data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var r = command
        r = 31 * r + arg0
        r = 31 * r + arg1
        r = 31 * r + data.contentHashCode()
        return r
    }

    companion object {
        const val A_CNXN = 0x4e584e43 // "CNXN"
        const val A_AUTH = 0x48545541 // "AUTH"
        const val A_STLS = 0x534c5453 // "STLS"
        const val A_OPEN = 0x4e45504f // "OPEN"
        const val A_OKAY = 0x59414b4f // "OKAY"
        const val A_CLSE = 0x45534c43 // "CLSE"
        const val A_WRTE = 0x45545257 // "WRTE"

        const val VERSION = 0x01000001
        const val MAX_PAYLOAD = 1024 * 1024
        const val STLS_VERSION = 0x01000000

        fun checksum(data: ByteArray): Int {
            var sum = 0
            for (b in data) sum += (b.toInt() and 0xFF)
            return sum
        }

        fun readFrom(input: DataInputStream): AdbPacket {
            val header = ByteArray(24)
            input.readFully(header)
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = buf.int
            val arg0 = buf.int
            val arg1 = buf.int
            val length = buf.int
            val crc = buf.int
            val magic = buf.int
            require(magic == (command xor -1)) { "Invalid ADB packet magic" }
            require(length in 0..(4 * 1024 * 1024)) { "Invalid ADB payload length: $length" }
            val payload = ByteArray(length)
            if (length > 0) input.readFully(payload)
            return AdbPacket(command, arg0, arg1, payload)
        }
    }
}

/**
 * Parses flexible user input from the Direct Reply pairing notification or pairing dialog.
 * Supports: "123456" (uses discovered port), "123456:37123", "37123:123456", or "37123 123456".
 */
object PairingInputParser {
    data class ParsedPairing(val pairingCode: String, val port: Int?)

    fun parse(rawInput: String, fallbackPort: Int? = null): ParsedPairing? {
        val input = rawInput.trim()
        if (code.matches(input)) {
            if (fallbackPort != null && fallbackPort !in 1..65535) return null
            return ParsedPairing(input, fallbackPort)
        }
        val (first, second) = pair.matchEntire(input)?.destructured ?: return null
        val (digits, port) = if (code.matches(first)) first to second else second to first
        if (!code.matches(digits) || port.length > 5) return null
        return ParsedPairing(digits, port.toInt().takeIf { it in 1..65535 } ?: return null)
    }

    private val code = Regex("[0-9]{6}")
    private val pair = Regex("""([0-9]{1,6})(?:\s*[:/-]\s*|\s+)([0-9]{1,6})""")
}

internal object AdbEndpoint {
    fun local(host: String, port: Int): String {
        require(host == LocalWirelessAdbManager.LOOPBACK_HOST || host == "localhost") {
            "Wireless ADB is restricted to this device."
        }
        require(port in 1..65535) { "Invalid Wireless ADB port." }
        return "${LocalWirelessAdbManager.LOOPBACK_HOST}:$port"
    }

    // Some adb versions exit with status zero even when the connection failed.
    fun connected(output: String, endpoint: String): Boolean = output.lineSequence().any {
        it.trim() == "connected to $endpoint" || it.trim() == "already connected to $endpoint"
    }

    fun paired(output: String, endpoint: String): Boolean = output.lineSequence().any {
        it.trim().substringBefore(" [") == "Successfully paired to $endpoint"
    }
}

internal object AdbTarget {
    private val applicationId = Regex("""[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+""")

    fun validPackage(name: String): Boolean = applicationId.matches(name)

    fun processId(output: String): Int? = output.trim().toIntOrNull()?.takeIf { it > 0 }
}

internal fun AdbPacket.requireTlsUpgrade() {
    require(command == AdbPacket.A_STLS && arg0 == AdbPacket.STLS_VERSION) {
        "Wireless ADB requires a TLS upgrade."
    }
}

/**
 * Localhost Wireless ADB manager (Android 11+ API 30+ Wireless Debugging over 127.0.0.1).
 *
 * Handles:
 * - Automatic mDNS discovery of `_adb-tls-pairing._tcp.` and `_adb-tls-connect._tcp.` via NsdManager
 * - App-private RSA-2048 identity & self-signed X.509 certificate for TLS 1.3 ADB authentication
 * - Pairing through the bundled or system adb executable
 * - Pinned TLS 1.3 ADB `STLS` session for `pm install -r -t`, `am start`/`monkey`, and target `logcat --pid`
 */
class LocalWirelessAdbManager(
    private val context: Context,
    private val adbBinaryProvider: () -> File? = { null }
) {
    private val _state = MutableStateFlow(WirelessAdbState())
    val state: StateFlow<WirelessAdbState> = _state.asStateFlow()

    private val adbDir: File by lazy {
        File(context.filesDir, "narutama-adb").apply { mkdirs() }
    }
    private val pairedMarker: File get() = File(adbDir, ".paired")
    private val localIdCounter = AtomicInteger(1)

    private var nsdManager: NsdManager? = null
    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null

    private var activeSocket: Socket? = null
    private var activeInput: DataInputStream? = null
    private var activeOutput: OutputStream? = null
    private var activeEndpoint: String? = null
    private val connectionLock = Any()

    init {
        if (pairedMarker.exists()) {
            _state.update { it.copy(isPaired = true) }
        }
    }

    fun startDiscovery() {
        val manager = runCatching {
            context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return
        nsdManager = manager
        if (_state.value.status == WirelessAdbConnectionStatus.DISCONNECTED) {
            _state.update { it.copy(status = WirelessAdbConnectionStatus.DISCOVERING) }
        }
        stopDiscoveryListenersOnly()

        pairingListener = createDiscoveryListener(isPairing = true)
        connectListener = createDiscoveryListener(isPairing = false)

        runCatching {
            manager.discoverServices(SERVICE_TLS_PAIRING, NsdManager.PROTOCOL_DNS_SD, pairingListener)
        }
        runCatching {
            manager.discoverServices(SERVICE_TLS_CONNECT, NsdManager.PROTOCOL_DNS_SD, connectListener)
        }
    }

    fun stopDiscovery() {
        stopDiscoveryListenersOnly()
        if (_state.value.status == WirelessAdbConnectionStatus.DISCOVERING) {
            _state.update { it.copy(status = WirelessAdbConnectionStatus.DISCONNECTED) }
        }
    }

    private fun stopDiscoveryListenersOnly() {
        val manager = nsdManager ?: return
        pairingListener?.let { runCatching { manager.stopServiceDiscovery(it) } }
        connectListener?.let { runCatching { manager.stopServiceDiscovery(it) } }
        pairingListener = null
        connectListener = null
    }

    private fun createDiscoveryListener(isPairing: Boolean): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val manager = nsdManager ?: return
                @Suppress("DEPRECATION")
                runCatching {
                    manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) = Unit
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val port = info.port
                            if (port !in 1..65535) return
                            _state.update { cur ->
                                if (isPairing) {
                                    cur.copy(
                                        discoveredPairingPort = port,
                                        lastMessage = "Found Wireless Debugging pairing port $port"
                                    )
                                } else {
                                    cur.copy(
                                        discoveredConnectPort = port,
                                        lastMessage = cur.lastMessage ?: "Found Wireless ADB debug port $port"
                                    )
                                }
                            }
                        }
                    })
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                _state.update { cur ->
                    if (isPairing) cur.copy(discoveredPairingPort = null)
                    else cur.copy(discoveredConnectPort = null)
                }
            }
        }
    }

    suspend fun pair(pairingCode: String, port: Int? = null, host: String = LOOPBACK_HOST): Result<String> =
        withContext(Dispatchers.IO) {
            val targetPort = port ?: _state.value.discoveredPairingPort
                ?: return@withContext Result.failure(
                    IllegalStateException("Pairing port not found. Open Developer Options -> Wireless Debugging -> Pair with code, or enter code:port.")
                )
            val endpoint = runCatching { AdbEndpoint.local(host, targetPort) }
                .getOrElse { return@withContext Result.failure(it) }
            if (pairingCode.length != 6 || !pairingCode.all { it in '0'..'9' }) {
                return@withContext Result.failure(IllegalArgumentException("Pairing code must be 6 digits."))
            }
            _state.update {
                it.copy(status = WirelessAdbConnectionStatus.PAIRING, lastMessage = "Pairing with $endpoint...")
            }
            val result = runCatching {
                val adb = resolveAdbBinary() ?: error("Pairing requires an adb executable on this device.")
                ensureIdentity()
                val output = runAdbCli(adb, listOf("pair", endpoint, pairingCode), timeoutSec = 20)
                check(AdbEndpoint.paired(output.getOrNull().orEmpty(), endpoint)) {
                    "ADB pairing failed. Check the port and request a new pairing code."
                }
                pairedMarker.writeText("paired:${System.currentTimeMillis()}\n")
                _state.update {
                    it.copy(
                        isPaired = true,
                        status = WirelessAdbConnectionStatus.DISCONNECTED,
                        lastMessage = "Paired with Wireless Debugging on $endpoint"
                    )
                }
                "Paired with $endpoint"
            }.onFailure { error ->
                _state.update { it.copy(status = WirelessAdbConnectionStatus.ERROR, lastMessage = error.message) }
            }
            if (result.isSuccess) _state.value.discoveredConnectPort?.let { connect(it) }
            result
        }

    /** Direct STLS requires an independently verified pin. Pairing alone supplies no server certificate. */
    suspend fun connect(
        port: Int? = null,
        host: String = LOOPBACK_HOST,
        expectedCertSha256Hex: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val targetPort = port ?: _state.value.discoveredConnectPort
            ?: return@withContext Result.failure(IllegalStateException("Wireless ADB debug port not discovered yet."))
        val endpoint = runCatching { AdbEndpoint.local(host, targetPort) }
            .getOrElse { return@withContext Result.failure(it) }
        synchronized(connectionLock) {
            disconnectLocked()
            _state.update {
                it.copy(
                    status = WirelessAdbConnectionStatus.CONNECTING,
                    connectedEndpoint = null,
                    lastMessage = "Connecting to $endpoint..."
                )
            }
            runCatching {
                if (expectedCertSha256Hex != null) {
                    connectPinned(targetPort, expectedCertSha256Hex)
                } else {
                    val adb = resolveAdbBinary() ?: error("Wireless ADB unavailable. Use the Android APK installer.")
                    val output = runAdbCli(adb, listOf("connect", endpoint), timeoutSec = 15).getOrThrow()
                    check(AdbEndpoint.connected(output, endpoint)) { "ADB connection failed. Check pairing and port." }
                }
                pairedMarker.writeText("paired:${System.currentTimeMillis()}\n")
                activeEndpoint = endpoint
                _state.update {
                    it.copy(
                        status = WirelessAdbConnectionStatus.CONNECTED,
                        connectedEndpoint = endpoint,
                        isPaired = true,
                        lastMessage = "Connected to Wireless ADB ($endpoint)"
                    )
                }
                endpoint
            }.onFailure { error ->
                disconnectLocked()
                _state.update {
                    it.copy(status = WirelessAdbConnectionStatus.ERROR, lastMessage = "ADB connect failed: ${error.message}")
                }
            }
        }
    }

    private fun connectPinned(port: Int, pin: String) {
        val sslContext = buildTlsContext(pin)
        val raw = Socket()
        activeSocket = raw
        raw.connect(InetSocketAddress(LOOPBACK_HOST, port), 6000)
        raw.soTimeout = 15000
        val output = raw.getOutputStream()
        val banner = "host::features=cmd,stat_v2,ls_v2\u0000"
        output.write(AdbPacket(AdbPacket.A_CNXN, AdbPacket.VERSION, AdbPacket.MAX_PAYLOAD, banner.toByteArray()).encode())
        output.flush()
        AdbPacket.readFrom(DataInputStream(raw.getInputStream())).requireTlsUpgrade()
        output.write(AdbPacket(AdbPacket.A_STLS, AdbPacket.STLS_VERSION, 0).encode())
        output.flush()
        val tls = sslContext.socketFactory.createSocket(raw, LOOPBACK_HOST, port, true) as SSLSocket
        activeSocket = tls
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.useClientMode = true
        tls.startHandshake()
        val input = DataInputStream(tls.getInputStream())
        require(AdbPacket.readFrom(input).command == AdbPacket.A_CNXN) {
            "Device rejected ADB connection. Pair Wireless Debugging first."
        }
        activeInput = input
        activeOutput = tls.getOutputStream()
    }

    fun disconnect() {
        synchronized(connectionLock) {
            disconnectLocked()
        }
        _state.update {
            it.copy(
                status = WirelessAdbConnectionStatus.DISCONNECTED,
                connectedEndpoint = null,
                lastMessage = "Disconnected from Wireless ADB"
            )
        }
    }

    private fun disconnectLocked() {
        runCatching { activeSocket?.close() }
        activeSocket = null
        activeInput = null
        activeOutput = null
        activeEndpoint = null
    }

    fun isConnected(): Boolean = _state.value.status == WirelessAdbConnectionStatus.CONNECTED

    private fun cliEndpoint(): String? = synchronized(connectionLock) {
        activeEndpoint.takeIf { activeSocket == null }
    }

    private suspend fun runShellCommand(command: String, timeoutSec: Long = 20): Result<String> =
        withContext(Dispatchers.IO) {
            val endpoint = cliEndpoint()
            val adbBin = resolveAdbBinary()
            if (adbBin != null && endpoint != null) {
                return@withContext runAdbCli(adbBin, listOf("-s", endpoint, "shell", command), timeoutSec)
            }
            return@withContext executeAdbService("shell:$command")
        }

    suspend fun installAndLaunchApk(apkFile: File, packageName: String): Result<String> =
        withContext(Dispatchers.IO) {
            if (!AdbTarget.validPackage(packageName)) {
                return@withContext Result.failure(IllegalArgumentException("Invalid APK package name."))
            }
            if (!apkFile.isFile) return@withContext Result.failure(IllegalArgumentException("APK file not found: ${apkFile.name}"))
            val endpoint = cliEndpoint()
            val adbBin = resolveAdbBinary()

            val installOut = if (adbBin != null && endpoint != null) {
                runAdbCli(adbBin, listOf("-s", endpoint, "install", "-r", "-t", apkFile.absolutePath), timeoutSec = 90)
            } else {
                streamApkInstallOverTls(apkFile)
            }

            if (installOut.isFailure) return@withContext installOut
            val outputText = installOut.getOrThrow()
            if (!outputText.contains("Success", ignoreCase = true)) {
                return@withContext Result.failure(IllegalStateException("APK install failed: ${outputText.take(240)}"))
            }

            val launchCmd = "monkey -p $packageName -c android.intent.category.LAUNCHER 1"
            val launchRes = runShellCommand(launchCmd, timeoutSec = 10)
            if (launchRes.isFailure) {
                return@withContext Result.success("Installed ${apkFile.name} (launch manually: ${launchRes.exceptionOrNull()?.message})")
            }
            Result.success("Installed & launched $packageName via Wireless ADB")
        }

    private suspend fun targetPid(packageName: String): Result<Int> {
        if (!AdbTarget.validPackage(packageName)) {
            return Result.failure(IllegalArgumentException("Select a valid application package to read Logcat."))
        }
        return runShellCommand("pidof -s $packageName", timeoutSec = 5).mapCatching {
            AdbTarget.processId(it) ?: error("No running process for $packageName.")
        }
    }

    suspend fun readTargetLogcat(packageName: String, maxLines: Int = 250): Result<List<String>> {
        if (!isConnected()) return Result.failure(IllegalStateException("Wireless ADB not connected"))
        val pid = targetPid(packageName).getOrElse { return Result.failure(it) }
        val limit = maxLines.coerceIn(1, 2000)
        return runShellCommand("logcat -d -v time -t $limit --pid=$pid", timeoutSec = 10).map { raw ->
            raw.lines().filter(String::isNotBlank).takeLast(limit).map(SecretRedactor::redact)
        }
    }

    fun streamTargetLogcat(packageName: String): Flow<String> = callbackFlow {
        val endpoint = cliEndpoint() ?: error("Logcat streaming requires an adb CLI connection.")
        val adbBin = resolveAdbBinary() ?: error("ADB executable unavailable.")
        val pid = targetPid(packageName).getOrThrow()
        val process = adbProcess(adbBin, listOf("-s", endpoint, "logcat", "-v", "time", "-T", "100", "--pid=$pid"))
        val reader = launch {
            try {
                process.inputStream.bufferedReader().use { input ->
                    while (true) send(SecretRedactor.redact(input.readLine() ?: break))
                }
                close()
            } catch (e: java.io.IOException) {
                close(e)
            }
        }
        awaitClose {
            process.destroyForcibly()
            reader.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private fun executeAdbService(service: String): Result<String> = runCatching {
        synchronized(connectionLock) {
            val input = activeInput ?: error("Wireless ADB socket not connected")
            val output = activeOutput ?: error("Wireless ADB socket not connected")
            val localId = localIdCounter.getAndIncrement()
            output.write(AdbPacket(AdbPacket.A_OPEN, localId, 0, "$service\u0000".toByteArray()).encode())
            output.flush()

            val outBuf = ByteArrayOutputStream()
            var remoteId = 0
            while (true) {
                val pkt = AdbPacket.readFrom(input)
                when (pkt.command) {
                    AdbPacket.A_OKAY -> {
                        if (pkt.arg1 == localId) remoteId = pkt.arg0
                    }
                    AdbPacket.A_WRTE -> {
                        if (pkt.arg1 == localId) {
                            outBuf.write(pkt.data)
                            output.write(AdbPacket(AdbPacket.A_OKAY, localId, pkt.arg0).encode())
                            output.flush()
                        }
                    }
                    AdbPacket.A_CLSE -> {
                        if (pkt.arg1 == localId) {
                            if (remoteId != 0) {
                                output.write(AdbPacket(AdbPacket.A_CLSE, localId, remoteId).encode())
                                output.flush()
                            }
                            break
                        }
                    }
                }
            }
            outBuf.toString(Charsets.UTF_8.name())
        }
    }

    private fun streamApkInstallOverTls(apkFile: File): Result<String> = runCatching {
        synchronized(connectionLock) {
            val input = activeInput ?: error("Wireless ADB socket not connected")
            val output = activeOutput ?: error("Wireless ADB socket not connected")
            val localId = localIdCounter.getAndIncrement()
            val service = "exec:cmd package install -r -t -S ${apkFile.length()}\u0000"
            output.write(AdbPacket(AdbPacket.A_OPEN, localId, 0, service.toByteArray()).encode())
            output.flush()

            var remoteId = 0
            while (remoteId == 0) {
                val pkt = AdbPacket.readFrom(input)
                if (pkt.command == AdbPacket.A_OKAY && pkt.arg1 == localId) {
                    remoteId = pkt.arg0
                } else if (pkt.command == AdbPacket.A_CLSE && pkt.arg1 == localId) {
                    error("Device rejected APK install stream")
                }
            }

            apkFile.inputStream().use { apkIn ->
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val read = apkIn.read(chunk)
                    if (read <= 0) break
                    val slice = if (read == chunk.size) chunk else chunk.copyOf(read)
                    output.write(AdbPacket(AdbPacket.A_WRTE, localId, remoteId, slice).encode())
                    output.flush()
                    val ack = AdbPacket.readFrom(input)
                    if (ack.command == AdbPacket.A_CLSE) break
                }
            }

            val outBuf = ByteArrayOutputStream()
            while (true) {
                val pkt = AdbPacket.readFrom(input)
                when (pkt.command) {
                    AdbPacket.A_WRTE -> {
                        if (pkt.arg1 == localId) {
                            outBuf.write(pkt.data)
                            output.write(AdbPacket(AdbPacket.A_OKAY, localId, pkt.arg0).encode())
                            output.flush()
                        }
                    }
                    AdbPacket.A_CLSE -> {
                        if (pkt.arg1 == localId) break
                    }
                }
            }
            outBuf.toString(Charsets.UTF_8.name())
        }
    }

    private fun resolveAdbBinary(): File? {
        val provided = adbBinaryProvider()
        if (provided != null && provided.isFile && provided.canExecute()) return provided
        val systemAdb = File("/system/bin/adb")
        if (systemAdb.isFile && systemAdb.canExecute()) return systemAdb
        return null
    }

    private fun adbProcess(adbBin: File, args: List<String>): Process {
        val builder = ProcessBuilder(listOf(adbBin.absolutePath) + args).redirectErrorStream(true)
        builder.environment()["HOME"] = adbDir.absolutePath
        builder.environment()["ANDROID_VENDOR_KEYS"] = adbDir.absolutePath
        return builder.start()
    }

    private fun runAdbCli(adbBin: File, args: List<String>, timeoutSec: Long): Result<String> = runCatching {
        val process = adbProcess(adbBin, args)
        // Drain stdout concurrently so a full pipe cannot prevent the timeout from firing.
        val output = FutureTask { process.inputStream.bufferedReader().use { it.readText() } }
        Thread(output, "adb-output").apply { isDaemon = true }.start()
        try {
            check(process.waitFor(timeoutSec, TimeUnit.SECONDS)) { "adb timed out after ${timeoutSec}s" }
            val text = output.get(2, TimeUnit.SECONDS)
            check(process.exitValue() == 0) {
                SecretRedactor.redact(text.trim().take(512)).ifBlank { "adb exited with code ${process.exitValue()}" }
            }
            text
        } finally {
            if (process.isAlive) process.destroyForcibly()
            output.cancel(true)
        }
    }

    private fun ensureIdentity(): Pair<PrivateKey, X509Certificate> {
        val keyFile = File(adbDir, "adbkey.der")
        val certFile = File(adbDir, "adbcert.der")
        if (keyFile.isFile && certFile.isFile) {
            return runCatching {
                val kf = KeyFactory.getInstance("RSA")
                val privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val cf = CertificateFactory.getInstance("X.509")
                val cert = cf.generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
                privateKey to cert
            }.getOrElse { generateAndSaveIdentity(keyFile, certFile) }
        }
        return generateAndSaveIdentity(keyFile, certFile)
    }

    private fun generateAndSaveIdentity(keyFile: File, certFile: File): Pair<PrivateKey, X509Certificate> {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()
        val certBytes = SelfSignedCertDerBuilder.build(pair, "CN=NarutamaDevKit")
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate

        keyFile.writeBytes(pair.private.encoded)
        keyFile.setReadable(false, false)
        keyFile.setReadable(true, true)
        certFile.writeBytes(certBytes)

        // Also write PEM private key for external adb CLI compatibility
        val pemFile = File(adbDir, "adbkey")
        val pemBody = Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP)
            .chunked(64).joinToString("\n")
        pemFile.writeText("-----BEGIN PRIVATE KEY-----\n$pemBody\n-----END PRIVATE KEY-----\n")
        pemFile.setReadable(false, false)
        pemFile.setReadable(true, true)
        return pair.private to cert
    }

    private fun buildTlsContext(pin: String): SSLContext {
        val trustManager = PinnedLoopbackTls.trustManager(pin)
        val (privateKey, cert) = ensureIdentity()
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("adb", privateKey, CharArray(0), arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, CharArray(0))
        }
        return SSLContext.getInstance("TLSv1.3").apply {
            init(kmf.keyManagers, arrayOf(trustManager), SecureRandom())
        }
    }

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val SERVICE_TLS_PAIRING = "_adb-tls-pairing._tcp."
        const val SERVICE_TLS_CONNECT = "_adb-tls-connect._tcp."
    }
}

/**
 * Minimal pure-Kotlin DER-encoded X.509v3 self-signed certificate generator (SHA256withRSA).
 * Avoids bundling BouncyCastle solely for loopback ADB TLS 1.3 client certificates.
 */
internal object SelfSignedCertDerBuilder {
    fun build(keyPair: KeyPair, cn: String): ByteArray {
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 60_000L)
        val notAfter = Date(now + 10L * 365 * 24 * 60 * 60 * 1000L)

        val version = derExplicit(0, derInteger(BigInteger.valueOf(2))) // v3
        val serial = derInteger(BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE))
        val sigAlg = derSha256WithRsaAlgId()
        val name = derName(cn.removePrefix("CN="))
        val validity = derSequence(derUtcTime(notBefore), derUtcTime(notAfter))
        val spki = keyPair.public.encoded // Already DER-encoded SubjectPublicKeyInfo

        val tbsCertificate = derSequence(version, serial, sigAlg, name, validity, name, spki)

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCertificate)
        val signatureBytes = signer.sign()

        return derSequence(tbsCertificate, sigAlg, derBitString(signatureBytes))
    }

    private fun derSha256WithRsaAlgId(): ByteArray {
        // OID 1.2.840.113549.1.1.11 (sha256WithRSAEncryption) + NULL
        val oid = byteArrayOf(0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
        val nul = byteArrayOf(0x05, 0x00)
        return derSequence(oid, nul)
    }

    private fun derName(commonName: String): ByteArray {
        // OID 2.5.4.3 (commonName)
        val cnOid = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
        val utf8 = derTag(0x0C, commonName.toByteArray(Charsets.UTF_8))
        val attr = derSequence(cnOid, utf8)
        val rdn = derTag(0x31, attr)
        return derSequence(rdn)
    }

    private fun derUtcTime(date: Date): ByteArray {
        val fmt = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        return derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val out = ByteArray(bytes.size + 1)
        out[0] = 0x00
        System.arraycopy(bytes, 0, out, 1, bytes.size)
        return derTag(0x03, out)
    }

    private fun derExplicit(tagNumber: Int, content: ByteArray): ByteArray =
        derTag(0xA0 or tagNumber, content)

    private fun derSequence(vararg items: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) out.write(item)
        return derTag(0x30, out.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> { out.write(0x81); out.write(len) }
            len < 0x10000 -> { out.write(0x82); out.write(len shr 8); out.write(len and 0xFF) }
            else -> { out.write(0x83); out.write(len shr 16); out.write((len shr 8) and 0xFF); out.write(len and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }
}
