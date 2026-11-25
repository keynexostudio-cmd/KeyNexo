package com.androidremote.data.security

import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.util.BigIntegers
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Arrays
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

sealed interface PairingResult {
    data class Success(
        val receiverId: String,
        val displayName: String,
        val pinnedSpkiSha256: String
    ) : PairingResult

    data class InvalidCode(val attemptsRemaining: Int) : PairingResult
    data object AttemptsExhausted : PairingResult
    data object Expired : PairingResult
    data object NotEnabledOnWindows : PairingResult
    data object RejectedByUser : PairingResult
    data object ChannelMismatch : PairingResult
    data class Failed(val reason: String) : PairingResult
}

/**
 * Canonical J-PAKE (NIST_3072) + HKDF-SHA256 + TLS SPKI channel binding + ECDSA P-256 PoP
 * pairing protocol client, 100% wire-compatible with Windows PairingCryptoHelper & TcpRemoteServer.
 */
object PairingCryptoClient {

    private const val PROTOCOL_VERSION = "1"
    private const val SERVER_ID = "server"
    private const val CLIENT_ID = "client"

    fun computeSpkiSha256Hex(cert: X509Certificate): String {
        val spki = cert.publicKey.encoded
        val hash = MessageDigest.getInstance("SHA-256").digest(spki)
        return hash.joinToString("") { "%02x".format(it) }
    }

    fun sha256HexLower(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        return hash.joinToString("") { "%02x".format(it) }
    }

    fun sha256HexLower(utf8: String): String =
        sha256HexLower(utf8.toByteArray(StandardCharsets.UTF_8))

    fun buildAuthChallengeTranscript(
        serverSpkiSha256Hex: String,
        receiverId: String,
        clientDeviceId: String,
        nonceBase64: String
    ): ByteArray {
        val canonical = listOf(
            "AndroidRemote-Auth-v1",
            "ver=$PROTOCOL_VERSION",
            "server_spki=${serverSpkiSha256Hex.lowercase()}",
            "receiver_id=$receiverId",
            "client_id=$clientDeviceId",
            "nonce=$nonceBase64"
        ).joinToString("\n")
        return canonical.toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Executes a single provisional-TLS J-PAKE 3-digit pairing transaction.
     * Never sends remote input commands; persists trust ONLY after verifying PAIR_AUTHORIZED.
     */
    suspend fun executePairing(
        host: String,
        port: Int,
        threeDigitCode: String,
        keystoreManager: DeviceKeystoreManager,
        trustStore: TrustedReceiverStore,
        onWaitingWindowsApproval: () -> Unit
    ): PairingResult = withContext(Dispatchers.IO) {
        if (threeDigitCode.length != 3 || !threeDigitCode.all { it.isDigit() }) {
            return@withContext PairingResult.Failed("Código inválido.")
        }

        val codeChars = threeDigitCode.toCharArray()
        var bindKey: ByteArray? = null
        var commitKey: ByteArray? = null

        try {
            val clientDeviceId = trustStore.getOrCreateClientDeviceId()
            val clientPubSpki = keystoreManager.getPublicKeySpkiBytes()
            val clientPubSpkiB64 = Base64.encodeToString(clientPubSpki, Base64.NO_WRAP)
            val clientPubSpkiSha256 = sha256HexLower(clientPubSpki)
            val deviceName = resolveAndroidDeviceName()
            val deviceNameB64 = Base64.encodeToString(deviceName.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)

            // Provisional TLS TrustManager ONLY for initial pairing (captures observed server SPKI
            // which is then cryptographically authenticated via J-PAKE + HMAC channel binding).
            var observedServerSpkiHex: String? = null
            val provisionalTm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    val leaf = chain?.firstOrNull()
                        ?: throw java.security.cert.CertificateException("Empty server certificate chain")
                    observedServerSpkiHex = computeSpkiSha256Hex(leaf)
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }

            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(provisionalTm), SecureRandom())

            val rawSocket = Socket()
            rawSocket.tcpNoDelay = true
            rawSocket.connect(InetSocketAddress(host, port), 5000)

            val sslSocket = (sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket).apply {
                enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                soTimeout = 10_000
            }

            sslSocket.use { sock ->
                sock.startHandshake()
                val serverSpkiHex = observedServerSpkiHex
                    ?: return@withContext PairingResult.Failed("No se pudo obtener el certificado del receptor.")

                val reader = BufferedReader(InputStreamReader(sock.inputStream, StandardCharsets.UTF_8))
                val writer = BufferedWriter(OutputStreamWriter(sock.outputStream, StandardCharsets.UTF_8))

                fun sendLine(line: String) {
                    writer.write(line)
                    writer.write("\n")
                    writer.flush()
                }

                // 1) PAIR_INIT
                sendLine("PAIR_INIT|$PROTOCOL_VERSION|$clientDeviceId|$deviceNameB64")

                val r1Line = reader.readLine()
                    ?: return@withContext PairingResult.Failed("Conexión cerrada durante vinculación.")
                val r1Parts = r1Line.trim().split("|")
                if (r1Parts.firstOrNull() == "PAIR_FAIL") {
                    return@withContext mapPairFail(r1Parts)
                }
                if (r1Parts.size != 7 || r1Parts[0] != "PAIR_R1" || r1Parts[1] != PROTOCOL_VERSION) {
                    return@withContext PairingResult.Failed("Respuesta PAIR_R1 inesperada.")
                }

                val pairingSessionId = r1Parts[2]
                val txId = r1Parts[3]
                val receiverId = r1Parts[4]
                val serverDisplayName = try {
                    String(Base64.decode(r1Parts[5], Base64.NO_WRAP), StandardCharsets.UTF_8).trim().ifEmpty { host }
                } catch (_: Exception) {
                    host
                }
                val r1ServerEnc = r1Parts[6]

                val jpake = JPAKEParticipant(
                    CLIENT_ID,
                    codeChars,
                    JPAKEPrimeOrderGroups.NIST_3072,
                    SHA256Digest(),
                    SecureRandom()
                )

                // 2) Enviar PAIR_R1 del cliente
                val r1ClientEnc = encodeRound1(jpake.createRound1PayloadToSend())
                jpake.validateRound1PayloadReceived(decodeRound1(SERVER_ID, r1ServerEnc))
                sendLine("PAIR_R1|$pairingSessionId|$txId|$r1ClientEnc")

                // 3) Recibir PAIR_R2 del servidor
                val r2Line = reader.readLine()
                    ?: return@withContext PairingResult.Failed("Conexión cerrada en Ronda 2.")
                val r2Parts = r2Line.trim().split("|")
                if (r2Parts.firstOrNull() == "PAIR_FAIL") {
                    return@withContext mapPairFail(r2Parts)
                }
                if (r2Parts.size != 4 || r2Parts[0] != "PAIR_R2" || r2Parts[1] != pairingSessionId || r2Parts[2] != txId) {
                    return@withContext PairingResult.Failed("Respuesta PAIR_R2 inesperada.")
                }
                val r2ServerEnc = r2Parts[3]

                // 4) En BouncyCastle J-PAKE, createRound2PayloadToSend() debe ejecutarse ANTES de validateRound2PayloadReceived()
                val r2ClientEnc = encodeRound2(jpake.createRound2PayloadToSend())
                jpake.validateRound2PayloadReceived(decodeRound2(SERVER_ID, r2ServerEnc))
                sendLine("PAIR_R2|$pairingSessionId|$txId|$r2ClientEnc")

                // 5) Derivar K_jpake -> K_bind, K_commit + R3 cliente + HMAC channel binding + ECDSA PoP
                val keyingMaterial = jpake.calculateKeyingMaterial()
                val derived = derivePairingKeys(keyingMaterial, pairingSessionId, txId)
                bindKey = derived.first
                commitKey = derived.second

                val r3ClientEnc = encodeSignedBigInt(jpake.createRound3PayloadToSend(keyingMaterial).macTag)
                val bindTranscript = buildClientBindTranscript(
                    pairingSessionId, txId, receiverId, serverSpkiHex,
                    clientDeviceId, clientPubSpkiSha256,
                    r1ServerEnc, r1ClientEnc, r2ServerEnc, r2ClientEnc
                )
                val bindTagB64 = Base64.encodeToString(hmacSha256(bindKey!!, bindTranscript), Base64.NO_WRAP)

                val popTranscript = buildPopTranscript(
                    pairingSessionId, txId, receiverId, serverSpkiHex, clientDeviceId, clientPubSpkiSha256
                )
                val popSigB64 = Base64.encodeToString(keystoreManager.signEcdsaSha256Der(popTranscript), Base64.NO_WRAP)

                sendLine("PAIR_CLIENT_CONFIRM|$pairingSessionId|$txId|$r3ClientEnc|$clientPubSpkiB64|$bindTagB64|$popSigB64")

                // 6) Esperar PAIR_WAITING_APPROVAL (o fallo de código/canal)
                val waitLine = reader.readLine()
                    ?: return@withContext PairingResult.Failed("Conexión cerrada al verificar código.")
                val waitParts = waitLine.trim().split("|")
                if (waitParts.firstOrNull() == "PAIR_FAIL") {
                    return@withContext mapPairFail(waitParts)
                }
                if (waitParts.size != 3 || waitParts[0] != "PAIR_WAITING_APPROVAL" ||
                    waitParts[1] != pairingSessionId || waitParts[2] != txId
                ) {
                    return@withContext PairingResult.Failed("Estado inesperado esperando aprobación.")
                }

                onWaitingWindowsApproval()

                // 7) Esperar autorización local en Windows (hasta 185 s para cubrir ventana máxima de 180 s)
                sock.soTimeout = 185_000
                val authLine = reader.readLine()
                    ?: return@withContext PairingResult.Failed("Conexión cerrada esperando autorización en Windows.")
                val authParts = authLine.trim().split("|")
                if (authParts.firstOrNull() == "PAIR_FAIL") {
                    return@withContext mapPairFail(authParts)
                }
                if (authParts.size != 5 || authParts[0] != "PAIR_AUTHORIZED" ||
                    authParts[1] != pairingSessionId || authParts[2] != txId
                ) {
                    return@withContext PairingResult.Failed("Respuesta PAIR_AUTHORIZED inválida.")
                }

                // 8) Verificar R3 del servidor + serverCommitTag en tiempo constante
                val r3Server = JPAKERound3Payload(SERVER_ID, decodeSignedBigInt(authParts[3]))
                jpake.validateRound3PayloadReceived(r3Server, keyingMaterial)

                val serverCommitTag = Base64.decode(authParts[4], Base64.NO_WRAP)
                val serverCommitTranscript = buildCommitTranscript(
                    "ServerCommit", pairingSessionId, txId, receiverId, serverSpkiHex, clientDeviceId, clientPubSpkiSha256
                )
                val expectedServerTag = hmacSha256(commitKey!!, serverCommitTranscript)
                if (!MessageDigest.isEqual(expectedServerTag, serverCommitTag)) {
                    return@withContext PairingResult.ChannelMismatch
                }

                // 9) Persistir confianza en estado PENDIENTE en Android ANTES de enviar PAIR_COMMIT autenticado
                val saved = trustStore.saveTrustedReceiver(
                    TrustedReceiverRecord(
                        receiverId = receiverId,
                        pinnedServerSpkiSha256 = serverSpkiHex,
                        clientDeviceId = clientDeviceId,
                        keyAlias = DeviceKeystoreManager.SIGNING_KEY_ALIAS,
                        displayName = serverDisplayName,
                        pairedAtEpochMs = System.currentTimeMillis(),
                        isPendingCommit = true
                    )
                )
                if (!saved) {
                    return@withContext PairingResult.Failed("No se pudo guardar la confianza criptográfica en Android.")
                }

                // 10) Enviar PAIR_COMMIT autenticado y verificar PAIR_COMPLETE autenticado
                sock.soTimeout = 10_000
                val clientCommitTranscript = buildCommitTranscript(
                    "ClientCommit", pairingSessionId, txId, receiverId, serverSpkiHex, clientDeviceId, clientPubSpkiSha256
                )
                val clientCommitTagB64 = Base64.encodeToString(hmacSha256(commitKey!!, clientCommitTranscript), Base64.NO_WRAP)
                sendLine("PAIR_COMMIT|$pairingSessionId|$txId|$clientCommitTagB64")

                val completeLine = reader.readLine()
                if (completeLine == null) {
                    // Escenario E/F: se perdió la conexión tras PAIR_COMMIT; dejar isPendingCommit=true
                    // para que la conexión TLS+ECDSA inmediata resuelva de forma segura (promueve si Windows guardó, limpia si no).
                    return@withContext PairingResult.Success(
                        receiverId = receiverId,
                        displayName = serverDisplayName,
                        pinnedSpkiSha256 = serverSpkiHex
                    )
                }

                val compParts = completeLine.trim().split("|")
                if (compParts.firstOrNull() == "PAIR_FAIL") {
                    trustStore.removeTrustedReceiver(receiverId)
                    return@withContext mapPairFail(compParts)
                }

                if (compParts.size != 4 || compParts[0] != "PAIR_COMPLETE" ||
                    compParts[1] != pairingSessionId || compParts[2] != txId
                ) {
                    trustStore.removeTrustedReceiver(receiverId)
                    return@withContext PairingResult.Failed("Respuesta PAIR_COMPLETE inválida.")
                }

                val serverCompleteTag = Base64.decode(compParts[3], Base64.NO_WRAP)
                val serverCompleteTranscript = buildCommitTranscript(
                    "ServerComplete", pairingSessionId, txId, receiverId, serverSpkiHex, clientDeviceId, clientPubSpkiSha256
                )
                val expectedCompleteTag = hmacSha256(commitKey!!, serverCompleteTranscript)
                if (!MessageDigest.isEqual(expectedCompleteTag, serverCompleteTag)) {
                    trustStore.removeTrustedReceiver(receiverId)
                    return@withContext PairingResult.ChannelMismatch
                }

                // Confirmación final autenticada verificada: promover registro a comprometido
                trustStore.markCommitted(receiverId)

                PairingResult.Success(
                    receiverId = receiverId,
                    displayName = serverDisplayName,
                    pinnedSpkiSha256 = serverSpkiHex
                )
            }
        } catch (e: Exception) {
            PairingResult.Failed(e.message ?: "Error de vinculación.")
        } finally {
            Arrays.fill(codeChars, '\u0000')
            bindKey?.let { Arrays.fill(it, 0.toByte()) }
            commitKey?.let { Arrays.fill(it, 0.toByte()) }
        }
    }

    private fun mapPairFail(parts: List<String>): PairingResult {
        return when (parts.getOrNull(1)?.uppercase()) {
            "INVALID_CODE" -> PairingResult.InvalidCode(parts.getOrNull(2)?.toIntOrNull() ?: 0)
            "ATTEMPTS_EXHAUSTED" -> PairingResult.AttemptsExhausted
            "EXPIRED" -> PairingResult.Expired
            "NOT_ENABLED" -> PairingResult.NotEnabledOnWindows
            "REJECTED_BY_USER" -> PairingResult.RejectedByUser
            "CHANNEL_MISMATCH" -> PairingResult.ChannelMismatch
            else -> PairingResult.Failed(parts.drop(1).joinToString(": ").ifBlank { "Error de vinculación." })
        }
    }

    private fun resolveAndroidDeviceName(): String {
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        val raw = when {
            model.isEmpty() -> "Android"
            manufacturer.isNotEmpty() && model.startsWith(manufacturer, ignoreCase = true) -> model
            manufacturer.isNotEmpty() -> "$manufacturer $model"
            else -> model
        }
        return raw.replace("|", "-").take(64)
    }

    private fun encodeUnsignedBigInt(value: BigInteger): String =
        Base64.encodeToString(BigIntegers.asUnsignedByteArray(value), Base64.NO_WRAP)

    private fun decodeUnsignedBigInt(base64: String): BigInteger {
        val raw = Base64.decode(base64, Base64.NO_WRAP)
        require(raw.isNotEmpty() && raw.size <= 512) { "Invalid BigInteger length" }
        return BigInteger(1, raw)
    }

    private fun encodeSignedBigInt(value: BigInteger): String =
        Base64.encodeToString(value.toByteArray(), Base64.NO_WRAP)

    private fun decodeSignedBigInt(base64: String): BigInteger {
        val raw = Base64.decode(base64, Base64.NO_WRAP)
        require(raw.isNotEmpty() && raw.size <= 512) { "Invalid BigInteger length" }
        return BigInteger(raw)
    }

    private fun encodeRound1(p: JPAKERound1Payload): String = listOf(
        encodeUnsignedBigInt(p.gx1),
        encodeUnsignedBigInt(p.gx2),
        encodeUnsignedBigInt(p.knowledgeProofForX1[0]),
        encodeUnsignedBigInt(p.knowledgeProofForX1[1]),
        encodeUnsignedBigInt(p.knowledgeProofForX2[0]),
        encodeUnsignedBigInt(p.knowledgeProofForX2[1])
    ).joinToString(",")

    private fun decodeRound1(id: String, s: String): JPAKERound1Payload {
        val p = s.split(",")
        require(p.size == 6) { "Invalid R1 field count" }
        return JPAKERound1Payload(
            id, decodeUnsignedBigInt(p[0]), decodeUnsignedBigInt(p[1]),
            arrayOf(decodeUnsignedBigInt(p[2]), decodeUnsignedBigInt(p[3])),
            arrayOf(decodeUnsignedBigInt(p[4]), decodeUnsignedBigInt(p[5]))
        )
    }

    private fun encodeRound2(p: JPAKERound2Payload): String = listOf(
        encodeUnsignedBigInt(p.a),
        encodeUnsignedBigInt(p.knowledgeProofForX2s[0]),
        encodeUnsignedBigInt(p.knowledgeProofForX2s[1])
    ).joinToString(",")

    private fun decodeRound2(id: String, s: String): JPAKERound2Payload {
        val p = s.split(",")
        require(p.size == 3) { "Invalid R2 field count" }
        return JPAKERound2Payload(
            id, decodeUnsignedBigInt(p[0]),
            arrayOf(decodeUnsignedBigInt(p[1]), decodeUnsignedBigInt(p[2]))
        )
    }

    private fun derivePairingKeys(
        jpakeKeyingMaterial: BigInteger,
        pairingSessionId: String,
        txId: String
    ): Pair<ByteArray, ByteArray> {
        val ikm = BigIntegers.asUnsignedByteArray(jpakeKeyingMaterial)
        return try {
            val salt = "AndroidRemote-PairSalt-v1|$pairingSessionId|$txId".toByteArray(StandardCharsets.UTF_8)
            val prk = hmacSha256(salt, ikm)
            try {
                val bindKey = hkdfExpand32(prk, "AndroidRemote-PairBindKey-v1".toByteArray(StandardCharsets.UTF_8))
                val commitKey = hkdfExpand32(prk, "AndroidRemote-PairCommitKey-v1".toByteArray(StandardCharsets.UTF_8))
                bindKey to commitKey
            } finally {
                Arrays.fill(prk, 0.toByte())
            }
        } finally {
            Arrays.fill(ikm, 0.toByte())
        }
    }

    private fun hkdfExpand32(prk: ByteArray, info: ByteArray): ByteArray {
        val input = ByteArray(info.size + 1)
        System.arraycopy(info, 0, input, 0, info.size)
        input[info.size] = 0x01
        return hmacSha256(prk, input)
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun buildClientBindTranscript(
        pairingSessionId: String,
        txId: String,
        receiverId: String,
        serverSpkiSha256Hex: String,
        clientDeviceId: String,
        clientPubKeySpkiSha256Hex: String,
        r1ServerEncoded: String,
        r1ClientEncoded: String,
        r2ServerEncoded: String,
        r2ClientEncoded: String
    ): ByteArray = listOf(
        "AndroidRemote-PairClientBind-v1",
        "ver=$PROTOCOL_VERSION",
        "session=$pairingSessionId",
        "tx=$txId",
        "receiver_id=$receiverId",
        "server_spki=${serverSpkiSha256Hex.lowercase()}",
        "client_id=$clientDeviceId",
        "client_spki=${clientPubKeySpkiSha256Hex.lowercase()}",
        "r1s=${sha256HexLower(r1ServerEncoded)}",
        "r1c=${sha256HexLower(r1ClientEncoded)}",
        "r2s=${sha256HexLower(r2ServerEncoded)}",
        "r2c=${sha256HexLower(r2ClientEncoded)}"
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    private fun buildPopTranscript(
        pairingSessionId: String,
        txId: String,
        receiverId: String,
        serverSpkiSha256Hex: String,
        clientDeviceId: String,
        clientPubKeySpkiSha256Hex: String
    ): ByteArray = listOf(
        "AndroidRemote-PairPoP-v1",
        "ver=$PROTOCOL_VERSION",
        "session=$pairingSessionId",
        "tx=$txId",
        "receiver_id=$receiverId",
        "server_spki=${serverSpkiSha256Hex.lowercase()}",
        "client_id=$clientDeviceId",
        "client_spki=${clientPubKeySpkiSha256Hex.lowercase()}"
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)

    private fun buildCommitTranscript(
        roleTag: String,
        pairingSessionId: String,
        txId: String,
        receiverId: String,
        serverSpkiSha256Hex: String,
        clientDeviceId: String,
        clientPubKeySpkiSha256Hex: String
    ): ByteArray = listOf(
        "AndroidRemote-Pair$roleTag-v1",
        "ver=$PROTOCOL_VERSION",
        "session=$pairingSessionId",
        "tx=$txId",
        "receiver_id=$receiverId",
        "server_spki=${serverSpkiSha256Hex.lowercase()}",
        "client_id=$clientDeviceId",
        "client_spki=${clientPubKeySpkiSha256Hex.lowercase()}"
    ).joinToString("\n").toByteArray(StandardCharsets.UTF_8)
}
