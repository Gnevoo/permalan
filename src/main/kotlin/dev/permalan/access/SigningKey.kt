// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.access

import dev.permalan.PermaLan
import dev.permalan.util.AtomicFiles
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * This PC's key pair, made at random the first time it is needed. It never leaves the PC, unlike everything in the
 * world's cloud, which any player with the invite can read and write. ECDSA P-256: Java 8 has no Ed25519.
 */
class SigningKey private constructor(private val private: PrivateKey, val public: String) {
    /** A signature that is only worth for this world, [purpose] and [bytes]. */
    fun sign(cloudId: String, purpose: String, bytes: ByteArray): String {
        val signer = Signature.getInstance(ALGORITHM)
        signer.initSign(private)
        signer.update(message(cloudId, purpose, bytes))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    companion object {
        private const val ALGORITHM = "SHA256withECDSA"
        private const val CURVE = "secp256r1"

        fun generate(): SigningKey = parse(generatePair())

        /** Reads the key in [file], or makes one there. A damaged file is kept aside and replaced. */
        fun loadOrCreate(file: Path): SigningKey {
            if (Files.exists(file)) {
                try {
                    return parse(String(Files.readAllBytes(file), Charsets.US_ASCII))
                } catch (e: Exception) {
                    val aside = file.resolveSibling("${file.fileName}.damaged-${System.currentTimeMillis()}")
                    PermaLan.LOG.error("The key of this PC cannot be read; it is kept as {}: {}", aside, e.toString())
                    Files.move(file, aside)
                }
            }
            val text = generatePair()
            AtomicFiles.writeAtomic(file, text)
            return parse(text)
        }

        fun verify(cloudId: String, purpose: String, bytes: ByteArray, key: String, signature: String): Boolean = try {
            val public = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
            val verifier = Signature.getInstance(ALGORITHM)
            verifier.initVerify(public)
            verifier.update(message(cloudId, purpose, bytes))
            verifier.verify(Base64.getDecoder().decode(signature))
        } catch (_: Exception) {
            false
        }

        private fun message(cloudId: String, purpose: String, bytes: ByteArray): ByteArray =
            "PermaLAN\u0000$purpose\u0000$cloudId\u0000".toByteArray(Charsets.UTF_8) + bytes

        private fun generatePair(): String {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec(CURVE))
            val pair = generator.generateKeyPair()
            val encoder = Base64.getEncoder()
            return encoder.encodeToString(pair.private.encoded) + "\n" + encoder.encodeToString(pair.public.encoded) + "\n"
        }

        private fun parse(text: String): SigningKey {
            val (private, public) = text.trim().lines().map { it.trim() }
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(private)))
            return SigningKey(key, public)
        }
    }
}
