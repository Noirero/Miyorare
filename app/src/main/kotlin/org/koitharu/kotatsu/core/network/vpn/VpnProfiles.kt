package org.koitharu.kotatsu.core.network.vpn

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.wireguard.config.Config
import com.wireguard.config.Interface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class VpnProfile(val id: UUID, val country: String, val lastTest: VpnLastTest?)
internal data class VpnCatalog(val profiles: List<VpnProfile> = emptyList(), val selected: UUID? = null)

internal object VpnConfig {
	const val LIMIT = 64 * 1024

	fun read(input: InputStream): ByteArray {
		val out = ByteArrayOutputStream()
		val buffer = ByteArray(4096)
		while (true) {
			val count = input.read(buffer)
			if (count < 0) return out.toByteArray()
			require(out.size() + count <= LIMIT)
			out.write(buffer, 0, count)
		}
	}

	// Validate locally. Ignore any app allow/deny lists in an imported file and rebuild the
	// interface with exactly our installed package, including debug application ID suffixes.
	fun parse(bytes: ByteArray, packageName: String): Config {
		require(bytes.size in 1..LIMIT)
		val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
		val sections = text.lineSequence().map { it.substringBefore('#').trim() }
			.filter { it.startsWith('[') }.map { it.lowercase(Locale.ROOT) }.toList()
		require(sections == listOf("[interface]", "[peer]"))
		val config = Config.parse(text.reader().buffered())
		val source = config.`interface`
		val peer = config.peers.single()
		require(peer.endpoint.isPresent && peer.endpoint.get().port > 0)
		require(source.dnsServers.isNotEmpty() && source.addresses.isNotEmpty())
		val defaults = peer.allowedIps.filter { it.mask == 0 }.map { it.address.javaClass }.toSet()
		require(defaults.isNotEmpty())
		// GoBackend blocks an absent address family for a single peer with a default route.
		require(source.addresses.all { it.address.javaClass in defaults })
		require(source.dnsServers.all {
			!it.isLoopbackAddress && !it.isAnyLocalAddress && !it.isMulticastAddress &&
				it.javaClass in defaults && source.addresses.any { a -> a.address.javaClass == it.javaClass }
		})
		val app = Interface.Builder().setKeyPair(source.keyPair).addAddresses(source.addresses)
			.addDnsServers(source.dnsServers).includeApplication(packageName)
		source.mtu.ifPresent { app.setMtu(it) }
		source.listenPort.ifPresent { app.setListenPort(it) }
		return Config.Builder().setInterface(app.build()).addPeer(peer).build()
	}
}

/** An authenticated, versioned envelope. AndroidKeyStore supplies a fresh nonce for every write. */
internal class VpnEnvelope(private val key: () -> SecretKey) {
	fun seal(data: ByteArray): ByteArray {
		val cipher = Cipher.getInstance("AES/GCM/NoPadding")
		cipher.init(Cipher.ENCRYPT_MODE, key())
		check(cipher.iv.size == 12)
		return cipher.iv + cipher.doFinal(data)
	}

	fun open(data: ByteArray): ByteArray {
		require(data.size >= 28)
		val cipher = Cipher.getInstance("AES/GCM/NoPadding")
		cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
		return cipher.doFinal(data, 12, data.size - 12)
	}
}

internal class VpnProfiles(context: Context) {
	private val packageName = context.packageName
	private val file = AtomicFile(File(context.noBackupFilesDir, "vpn-profiles-v1"))
	private val envelope = VpnEnvelope {
		val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
		store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
			init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
				.setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
				.setKeySize(256).build())
			generateKey()
		}
	}
	private val state = MutableStateFlow(VpnCatalog())
	val catalog = state.asStateFlow()

	private class Entry(val info: VpnProfile, val bytes: ByteArray)

	// IO callers only. Never retain raw configuration in the catalog, saved state or exceptions.
	@Synchronized
	private fun <T> access(write: Boolean, block: (MutableList<Entry>) -> T): T {
		val items = mutableListOf<Entry>()
		try {
			if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
				val clear = envelope.open(file.readFully())
				try {
					DataInputStream(ByteArrayInputStream(clear)).use { input ->
						repeat(input.readInt().also { require(it in 0..MAX_PROFILES) }) {
							val id = UUID.fromString(input.readUTF())
							val country = input.readUTF()
							val test = if (input.readBoolean()) {
								VpnLastTest(input.readLong(), input.readUTF().takeIf { it.isNotEmpty() }?.let(VpnFailure::valueOf))
							} else null
							val data = ByteArray(input.readInt().also { require(it in 1..VpnConfig.LIMIT) })
							input.readFully(data)
							items.add(Entry(VpnProfile(id, country, test), data))
						}
						check(input.read() == -1)
					}
				} finally { clear.fill(0) }
			}
			val result = block(items)
			if (write) save(items)
			state.value = VpnCatalog(items.map { it.info }, items.firstOrNull()?.info?.id)
			return result
		} finally {
			items.forEach { it.bytes.fill(0) }
		}
	}

	private fun save(items: List<Entry>) {
		val buffer = ByteArrayOutputStream()
		DataOutputStream(buffer).use { output ->
			output.writeInt(items.size)
			for (entry in items) {
				val info = entry.info
				val bytes = entry.bytes
				output.writeUTF(info.id.toString())
				output.writeUTF(info.country)
				output.writeBoolean(info.lastTest != null)
				info.lastTest?.let {
					output.writeLong(it.finishedAtMillis)
					output.writeUTF(it.failure?.name.orEmpty())
				}
				output.writeInt(bytes.size)
				output.write(bytes)
			}
		}
		val clear = buffer.toByteArray()
		val sealed = try { envelope.seal(clear) } finally { clear.fill(0) }
		val out = file.startWrite()
		try {
			out.write(sealed)
			file.finishWrite(out)
		} catch (e: Exception) {
			file.failWrite(out)
			throw e
		}
	}

	fun load() = access(false) { Unit }

	fun add(country: String, config: Config) = access(true) { items ->
		require(country in Locale.getISOCountries() && items.size < MAX_PROFILES)
		val data = config.toWgQuickString().encodeToByteArray()
		require(data.size <= VpnConfig.LIMIT)
		items.add(Entry(VpnProfile(UUID.randomUUID(), country, null), data))
	}

	fun select(id: UUID) = access(true) { items ->
		val entry = items.single { it.info.id == id }
		items.remove(entry)
		items.add(0, entry)
	}

	fun delete(id: UUID) = access(true) { items ->
		val entry = items.single { it.info.id == id }
		items.remove(entry)
		entry.bytes.fill(0)
	}

	fun config(id: UUID) = access(false) { items -> VpnConfig.parse(items.single { it.info.id == id }.bytes, packageName) }

	fun record(id: UUID, test: VpnLastTest, current: () -> Boolean) = access(true) { items ->
		val i = items.indexOfFirst { it.info.id == id }
		if (i >= 0 && current()) items[i] = Entry(items[i].info.copy(lastTest = test), items[i].bytes)
	}

	private companion object {
		const val ALIAS = "miyorare.vpn.profiles.v1"
		const val MAX_PROFILES = 128
	}
}
