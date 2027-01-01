package ru.r3x.websdr

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/** Домашняя сеть этого устройства. */
data class LanNet(val iface: String, val address: String, val prefix: Int) {
    private val mask get() = -1 shl (32 - prefix)
    val subnet: String get() = (bits(address) and mask).let { b -> listOf(24, 16, 8, 0).joinToString(".") { ((b ushr it) and 255).toString() } } + "/$prefix"
    /** Чужих сетей не слушаем и туда не звоним. */
    operator fun contains(other: String) = runCatching { bits(other) and mask == bits(address) and mask }.getOrDefault(false)

    companion object {
        private fun bits(a: String) = a.split('.').map { it.toInt() }.also { p -> require(p.size == 4 && p.all { it in 0..255 }) }.fold(0) { s, x -> (s shl 8) or x }
        /** Мобильный интернет, VPN и сети виртуальных машин не домашние. */
        private val NOT_HOME = listOf("rmnet", "ccmni", "pdp", "v4-", "clat", "tun", "tap", "ppp", "ipsec", "wg")

        fun find(): LanNet? = runCatching {
            val main = runCatching { DatagramSocket().use { it.connect(InetAddress.getByName("192.0.2.1"), 9); it.localAddress.hostAddress } }.getOrNull() // ничего не отправляет, только выбирает путь
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { n -> runCatching { n.isUp && !n.isLoopback && !n.isPointToPoint }.getOrDefault(false) && NOT_HOME.none { n.name.startsWith(it) } }
                .flatMap { n -> n.interfaceAddresses.filterNotNull().mapNotNull { a -> (a.address as? Inet4Address)?.takeIf { it.isSiteLocalAddress && a.networkPrefixLength in 8..30 }?.let { LanNet(n.name, it.hostAddress!!, a.networkPrefixLength.toInt()) } } }
                .minByOrNull { if (it.address == main) 0 else if (it.address.startsWith("192.168.")) 1 else 2 }
        }.getOrNull()
    }
}

/** Ключ этого устройства: пара P-256 и свой сертификат, создаются один раз. Другое устройство запоминает отпечаток и пускает только его. */
class LanKey private constructor(private val key: PrivateKey, private val cert: X509Certificate) {
    val print: String = print(cert)
    fun encode() = b64(key.encoded) to b64(cert.encoded)

    /** TLS пропускает любой сертификат: рукопожатие доказывает, что ключ у другой стороны есть, а знаком ли он, решает отпечаток. */
    private val context by lazy { SSLContext.getInstance("TLS").apply { init(arrayOf(Keys()), arrayOf(AnyCert), SecureRandom()) } }

    fun secure(s: Socket, client: Boolean): SSLSocket = (context.socketFactory.createSocket(s, s.inetAddress.hostAddress, s.port, true) as SSLSocket).apply {
        useClientMode = client
        if (!client) needClientAuth = true
        enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        startHandshake()
    }

    private inner class Keys : X509ExtendedKeyManager() {
        private val name = "sdr3x"
        override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf(name)
        override fun getServerAliases(t: String?, i: Array<out Principal>?) = arrayOf(name)
        override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = name
        override fun chooseEngineClientAlias(t: Array<out String>?, i: Array<out Principal>?, e: SSLEngine?) = name
        override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) = name.takeIf { t == null || t.startsWith("EC") }
        override fun chooseEngineServerAlias(t: String?, i: Array<out Principal>?, e: SSLEngine?) = chooseServerAlias(t, i, null)
        override fun getCertificateChain(a: String?) = arrayOf(cert)
        override fun getPrivateKey(a: String?) = key
    }

    private object AnyCert : X509ExtendedTrustManager() {
        private fun check(c: Array<out X509Certificate>?) { if (c.isNullOrEmpty()) throw CertificateException("no certificate") }
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) = check(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?) = check(c)
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?, s: Socket?) = check(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?, s: Socket?) = check(c)
        override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?, e: SSLEngine?) = check(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, t: String?, e: SSLEngine?) = check(c)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        fun create(): LanKey = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), SecureRandom()) }.generateKeyPair().let { LanKey(it.private, parse(sign(it.private, it.public.encoded))) }
        fun decode(key: String, cert: String): LanKey? = runCatching { LanKey(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(key))), parse(Base64.getDecoder().decode(cert))) }.getOrNull()
        fun print(c: Certificate) = sha(c.encoded).hex()
        fun sha(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
        fun random() = ByteArray(16).also(SecureRandom()::nextBytes).hex()
        fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        /** Шесть цифр на обоих экранах: из обоих ключей и обоих случайных чисел. */
        fun code(caller: String, answerer: String, callerNumber: String, answererNumber: String) =
            "%06d".format(java.util.Locale.US, sha("SDR3X pair|$caller|$answerer|$callerNumber|$answererNumber".toByteArray()).take(6).fold(0L) { a, x -> (a shl 8) or (x.toLong() and 255) } % 1_000_000)

        private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
        private fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        // Сертификат собираем сами: открытого способа создать его ни в Java, ни в Android нет
        private fun der(tag: Int, vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            val n = parts.sumOf { it.size }
            write(tag)
            if (n < 0x80) write(n) else if (n < 0x100) { write(0x81); write(n) } else { write(0x82); write(n shr 8); write(n and 255) }
            parts.forEach { write(it) }
        }.toByteArray()
        private fun sign(key: PrivateKey, pub: ByteArray): ByteArray {
            val alg = der(0x30, der(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 4, 3, 2)))
            val name = der(0x30, der(0x31, der(0x30, der(0x06, byteArrayOf(0x55, 4, 3)), der(0x0C, "SDR3X".toByteArray()))))
            val serial = ByteArray(12).also(SecureRandom()::nextBytes).also { it[0] = ((it[0].toInt() and 0x3F) or 0x40).toByte() }
            val tbs = der(0x30, der(0xA0, der(2, byteArrayOf(2))), der(2, serial), alg, name, der(0x30, der(0x17, "200101000000Z".toByteArray()), der(0x17, "491231235959Z".toByteArray())), name, pub)
            return der(0x30, tbs, alg, der(3, byteArrayOf(0), Signature.getInstance("SHA256withECDSA").apply { initSign(key); update(tbs) }.sign()))
        }
    }
}
