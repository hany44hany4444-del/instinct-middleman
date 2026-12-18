package com.instinct.middleman.crypto

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end encryption for the relay. The relay only ever sees a room id, an
 * auth token and a base64 blob; the key never leaves the phone or the client.
 *
 * The pairing code is `<salt>.<secret>`, both base64url without padding. The salt
 * is random per install, so two phones with the same secret would still derive
 * different keys.
 *
 *   key   = PBKDF2-SHA256(secret, salt, 100000) -> 32 bytes
 *   room  = base64url( HMAC-SHA256(secret, "room")[0..16] )
 *   token = base64url( HMAC-SHA256(secret, "auth")[0..16] )
 *   frame = base64url( nonce[12] || AES-256-GCM(plaintext) ), AAD = room
 */
object Box {

    private const val ITERATIONS = 100_000
    private const val TAG_BITS = 128
    private const val NONCE_BYTES = 12

    class Code(val salt: String, val secret: String)

    fun parse(code: String): Code {
        val trimmed = code.trim()
        val dot = trimmed.indexOf('.')
        require(dot > 0 && dot < trimmed.length - 1) {
            "pairing code must look like <salt>.<secret>"
        }
        return Code(trimmed.substring(0, dot), trimmed.substring(dot + 1))
    }

    fun deriveKey(code: String): SecretKeySpec {
        val parsed = parse(code)
        val salt = b64d(parsed.salt)
        require(salt.size >= 8) { "salt too short" }
        val secret = b64d(parsed.secret)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(
            b64e(secret).toCharArray(),
            salt,
            ITERATIONS,
            256
        )
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    fun roomId(code: String): String = deriveTag(code, "room")

    fun authToken(code: String): String = deriveTag(code, "auth")

    private fun deriveTag(code: String, label: String): String {
        val secret = b64d(parse(code).secret)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val digest = mac.doFinal(label.toByteArray(Charsets.UTF_8))
        return b64e(digest.copyOfRange(0, 16))
    }

    fun seal(key: SecretKeySpec, plaintext: String, aad: String): String {
        val nonce = ByteArray(NONCE_BYTES)
        SecureRandom().nextBytes(nonce)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        val body = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val out = ByteArray(nonce.size + body.size)
        System.arraycopy(nonce, 0, out, 0, nonce.size)
        System.arraycopy(body, 0, out, nonce.size, body.size)
        return b64e(out)
    }

    fun open(key: SecretKeySpec, frame: String, aad: String): String {
        val raw = b64d(frame)
        require(raw.size > NONCE_BYTES) { "frame too short" }
        val nonce = raw.copyOfRange(0, NONCE_BYTES)
        val body = raw.copyOfRange(NONCE_BYTES, raw.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private fun b64e(raw: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

    private fun b64d(text: String): ByteArray =
        Base64.getUrlDecoder().decode(text + "=".repeat((4 - text.length % 4) % 4))
}
