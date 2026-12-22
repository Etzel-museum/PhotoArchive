package com.davidlevi.photoarchive

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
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

/**
 * Local-network checks: the backup connects only to a computer on a network the phone itself is on –
 * the home WiFi, the phone's own hotspot, or a USB cable ("USB tethering") – never through the mobile
 * network, and never to an address outside the local network.
 */
object Lan {
    /** True for addresses that can only be on the local network (192.168.x.x, 10.x.x.x, 172.16–31.x.x, fe80::, fd00::). */
    fun isLocal(a: InetAddress): Boolean =
        a.isSiteLocalAddress || a.isLinkLocalAddress ||
            (a is Inet6Address && (a.address[0].toInt() and 0xFE) == 0xFC)

    /** Mobile-network names some phones use (also for the extra links the carrier adds). */
    private val MOBILE = Regex("^(rmnet|ccmni|v4-|clat|pdp|seth|wwan|rev_rmnet|tun|ipsec|dummy)")

    /**
     * Interfaces of the networks the phone joined (WiFi, mobile, VPN); with [mobileOnly], only mobile and VPN,
     * whose addresses may look local but are not. The phone's own hotspot and USB tethering are not among them.
     */
    @Suppress("DEPRECATION")
    private fun joinedIfaces(ctx: Context, mobileOnly: Boolean): Set<String> {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return emptySet()
        return cm.allNetworks.mapNotNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@mapNotNull null
            val mobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            if (mobile || !mobileOnly) cm.getLinkProperties(n)?.interfaceName else null
        }.toSet()
    }

    /** The phone's own addresses on local networks, with the interface each one is on. */
    private fun nets(ctx: Context): List<Pair<String, InterfaceAddress>> {
        val mobile = joinedIfaces(ctx, mobileOnly = true)
        return (NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .filter { it.name !in mobile && !MOBILE.containsMatchIn(it.name) }
            .flatMap { i -> i.interfaceAddresses.map { i.name to it } }
            .filter { it.second.address != null && isLocal(it.second.address) }
    }

    /** The phone's own addresses on local networks (WiFi, its hotspot, USB tethering), with their network size. */
    fun localNets(ctx: Context): List<InterfaceAddress> = nets(ctx).map { it.second }

    /** Networks the phone itself provides: its hotspot and USB tethering. */
    fun hostedNets(ctx: Context): List<InterfaceAddress> {
        val joined = joinedIfaces(ctx, mobileOnly = false)
        return nets(ctx).filter { it.first !in joined }.map { it.second }
    }

    /** A network as text, e.g. "10.211.101.0/24". */
    fun netName(n: InterfaceAddress): String {
        val b = n.address.address.copyOf()
        val bits = n.networkPrefixLength.toInt()
        for (i in b.indices) {
            val keep = (bits - i * 8).coerceIn(0, 8)
            b[i] = (b[i].toInt() and (0xFF shl (8 - keep))).toByte()
        }
        return InetAddress.getByAddress(b).hostAddress + "/" + bits
    }

    /** The network [ip] is on, as seen from the phone (see [netName]), or null if it isn't on one. */
    fun netOf(ctx: Context, ip: String): String? {
        val a = runCatching { InetAddress.getByName(ip) }.getOrNull() ?: return null
        return localNets(ctx).firstOrNull { samePrefix(it.address.address, a.address, it.networkPrefixLength.toInt()) }?.let { netName(it) }
    }

    private fun samePrefix(x: ByteArray, y: ByteArray, bits: Int): Boolean {
        if (x.size != y.size || bits <= 0) return false
        for (i in 0 until minOf(bits, x.size * 8)) {
            val m = 0x80 shr (i % 8)
            if ((x[i / 8].toInt() and m) != (y[i / 8].toInt() and m)) return false
        }
        return true
    }

    /** True if [a] is on a network the phone is on right now (so reaching it never uses the mobile network). */
    fun onLink(ctx: Context, a: InetAddress): Boolean =
        (a is Inet6Address && a.isLinkLocalAddress) ||
            localNets(ctx).any { samePrefix(it.address.address, a.address, it.networkPrefixLength.toInt()) }

    /** Resolves [host] and returns its address only if it is on a network the phone is on. */
    fun resolveLocal(ctx: Context, host: String): InetAddress? =
        runCatching { InetAddress.getAllByName(host.trim()).firstOrNull { isLocal(it) && onLink(ctx, it) } }.getOrNull()

    /**
     * Computers that accept shared-folder connections (port 445) on every network the phone is on,
     * with their names if known. Each network is searched up to 254 addresses around the phone's own.
     * [only] limits which networks are searched.
     */
    fun findPcs(ctx: Context, only: ((InterfaceAddress) -> Boolean)? = null): List<Pair<String, String?>> {
        val nets = localNets(ctx).filter { it.address.address.size == 4 && (only == null || only(it)) }
        val mine = nets.map { it.address.hostAddress }.toSet()
        val ips = LinkedHashSet<String>()
        for (n in nets) {
            val b = n.address.address.map { it.toInt() and 0xFF }
            val bits = n.networkPrefixLength.toInt().coerceIn(24, 30)
            val size = 1 shl (32 - bits)
            val start = b[3] and (256 - size)
            for (last in start + 1 until start + size - 1) ips += "${b[0]}.${b[1]}.${b[2]}.$last"
        }
        ips.removeAll(mine)
        if (ips.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(48)
        val tasks = ips.map { ip ->
            pool.submit<Pair<String, String?>?> {
                try {
                    Socket().use { it.connect(InetSocketAddress(ip, 445), 500) }
                    val name = runCatching { InetAddress.getByName(ip).canonicalHostName }.getOrNull()?.takeIf { it != ip }
                    ip to name
                } catch (e: Exception) {
                    null
                }
            }
        }
        val out = tasks.mapNotNull { runCatching { it.get(20, TimeUnit.SECONDS) }.getOrNull() }
        pool.shutdownNow()
        return out
    }
}
