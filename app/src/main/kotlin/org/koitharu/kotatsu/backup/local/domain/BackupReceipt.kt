package org.koitharu.kotatsu.backup.local.domain

import okio.ByteString.Companion.toByteString
import java.io.InputStream
import java.security.MessageDigest

internal fun backupReceiptKey(treeDocumentUri: String, name: String): String =
	"$treeDocumentUri\u0000$name".toByteArray().toByteString().sha256().hex()

internal fun backupReceiptTime(receipt: String?): Long? {
	if (receipt == null) return null
	val digest = receipt.substringAfter(':', "")
	if (digest.length != 64 || digest.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
	return receipt.substringBefore(':').toLongOrNull()?.takeIf { it > 0 }
}

internal fun matchesBackupReceipt(input: InputStream, expected: String): Boolean {
	val digest = MessageDigest.getInstance("SHA-256")
	val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
	while (true) {
		val count = input.read(buffer)
		if (count == -1) break
		digest.update(buffer, 0, count)
	}
	return digest.digest().toByteString().hex() == expected
}
