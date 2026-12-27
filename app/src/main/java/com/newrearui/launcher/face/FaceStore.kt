package com.newrearui.launcher.face

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Separate from PanelConfig, JSON export, backups and the Shizuku process. */
internal class FaceStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "rear-face-v1"))

    fun enrolled() = file.baseFile.isFile

    class Enrollment(val vector: FloatArray, val sealed: ByteArray)

    fun read(): Enrollment {
        val sealed = file.readFully()
        require(sealed.size == IV_BYTES + FaceEngine.DIMENSIONS * 4 + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyStore().getKey(ALIAS, null), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        val clear = cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        return try {
            val vector = FloatArray(FaceEngine.DIMENSIONS)
            ByteBuffer.wrap(clear).asFloatBuffer().get(vector)
            require(vector.all { it.isFinite() } && similarity(vector, vector) in 0.99f..1.01f)
            Enrollment(vector, sealed)
        } finally {
            clear.fill(0)
        }
    }

    // A replacement or removal during a scan invalidates that scan too.
    fun current(enrollment: Enrollment) = enrolled() && file.readFully().contentEquals(enrollment.sealed)

    fun save(vector: FloatArray) {
        require(vector.size == FaceEngine.DIMENSIONS && similarity(vector, vector) in 0.99f..1.01f)
        val key = keyStore().getKey(ALIAS, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build())
            }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        require(cipher.iv.size == IV_BYTES)
        val clear = ByteBuffer.allocate(vector.size * 4)
        clear.asFloatBuffer().put(vector)
        val sealed = try { cipher.iv + cipher.doFinal(clear.array()) } finally { clear.array().fill(0) }
        val out = file.startWrite()
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        check(file.readFully().contentEquals(sealed))
    }

    fun remove() {
        file.delete()
        keyStore().deleteEntry(ALIAS)
        check(!enrolled())
    }

    private fun keyStore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "tergo.rear.face.v1"
        const val IV_BYTES = 12
    }
}
