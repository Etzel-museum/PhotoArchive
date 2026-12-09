package com.davidlevi.photoarchive

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the PC password with a key that lives in the phone's secure key store (Android Keystore):
 * the key never leaves it, so the saved text is useless anywhere else.
 */
object Secret {
    private const val ALIAS = "backup-password"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return g.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String? = runCatching {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12))
        String(c.doFinal(all, 12, all.size - 12))
    }.getOrNull()
}

/** Home-network checks: the backup never connects anywhere outside the local network. */
object Lan {
    /** True for addresses that can only be on the local network (192.168.x.x, 10.x.x.x, 172.16–31.x.x, fe80::, fd00::). */
    fun isLocal(a: InetAddress): Boolean =
        a.isSiteLocalAddress || a.isLinkLocalAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)

    /** Resolves [host] and returns its address only if it is on the local network. */
    fun resolveLocal(host: String): InetAddress? =
        runCatching { InetAddress.getAllByName(host.trim()).firstOrNull { isLocal(it) } }.getOrNull()

    /** The phone's own IPv4 address on the WiFi, e.g. 192.168.1.23. */
    private fun ownAddress(): ByteArray? =
        NetworkInterface.getNetworkInterfaces()?.toList()
            ?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.toList() }
            ?.firstOrNull { it.address.size == 4 && it.isSiteLocalAddress }?.address

    /** Computers on the home network that accept shared-folder connections (port 445), with their names if known. */
    fun findPcs(): List<Pair<String, String?>> {
        val me = ownAddress() ?: return emptyList()
        val pool = Executors.newFixedThreadPool(48)
        val tasks = (1..254).filter { it != (me[3].toInt() and 0xFF) }.map { last ->
            pool.submit<Pair<String, String?>?> {
                val ip = "${me[0].toInt() and 0xFF}.${me[1].toInt() and 0xFF}.${me[2].toInt() and 0xFF}.$last"
                try {
                    Socket().use { it.connect(InetSocketAddress(ip, 445), 500) }
                    val name = runCatching { InetAddress.getByName(ip).canonicalHostName }.getOrNull()?.takeIf { it != ip }
                    ip to name
                } catch (e: Exception) {
                    null
                }
            }
        }
        val out = tasks.mapNotNull { runCatching { it.get(5, TimeUnit.SECONDS) }.getOrNull() }
        pool.shutdownNow()
        return out
    }
}
