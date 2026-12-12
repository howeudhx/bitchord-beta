package com.music.bitchord.data.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The key [EncryptedArtworkVault] writes with: one AES-256 key, made on first
 * use and held by the keystore rather than by this app.
 *
 * The key never leaves the keystore's own storage — only a handle to it does —
 * so the ciphertext in `filesDir` is worthless to anything that copies the
 * directory off the device. Randomized encryption stays on (the default), which
 * is why the vault takes its IV from the cipher.
 *
 * A key can be lost: a restore to a new device installs the ciphertext without
 * the key, and some lock-screen changes invalidate it. That is why [key]
 * answers null instead of throwing and never blocks — a vault whose key is gone
 * reads nothing, and the entries it cannot open are dropped by
 * [EncryptedArtworkVault.get] on the first miss.
 */
object AndroidArtworkKeys : ArtworkKeySource {

    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "artwork-vault-v1"

    override fun key(): SecretKey? = runCatching {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: generate()
    }.getOrNull()

    private fun generate(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
        }.generateKey()
}
