package cn.rok.oneline.standalone

import android.content.Context
import androidx.core.content.edit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import okhttp3.HttpUrl

internal enum class Mode(val label: String, val hint: String) {
    Mac("Mac 中转", "上传录音到现有 OneLineServer，由 Mac 调用 OpenAI。"),
    Direct("API Key 直连", "手机直接连接 OpenAI。个人密钥加密保存在本机，使用时仍有暴露风险。"),
    Token("服务器授权", "向授权服务获取临时凭证，录音直接发送到 OpenAI。"),
}

internal class Profile(val mode: Mode, val address: HttpUrl?, val secret: String) {
    companion object {
        fun parse(mode: Mode, address: String, secret: String): Profile? {
            val value = secret.trim()
            if (value.any { it.code !in 33..126 }) return null
            if (mode == Mode.Direct) {
                return if (value.startsWith("sk-") && value.length >= 24) Profile(mode, null, value) else null
            }
            val url = parseServerAddress(address) ?: return null
            if (mode == Mode.Token && !url.isHttps) return null
            if (value.startsWith("sk-") || value.startsWith("ek_")) return null
            if ((url.isHttps || value.isNotEmpty()) && value.length < 24) return null
            return Profile(mode, url, value)
        }
    }
}

// Each secret is bound to its mode and destination. Never reuse an old token on a changed host.
internal class Profiles(context: Context) {
    private val prefs = context.getSharedPreferences("standalone_connections", Context.MODE_PRIVATE)
    val selected get() = Mode.entries.find { it.name == prefs.getString("mode", null) } ?: Mode.Mac
    fun address(mode: Mode) = prefs.getString("address_$mode", "").orEmpty()
    fun saved(mode: Mode) = prefs.contains("secret_$mode")

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "oneline-standalone-profile"
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun load(mode: Mode): Profile? {
        val encoded = prefs.getString("secret_$mode", null) ?: return null
        val address = address(mode)
        val bytes = Base64.getDecoder().decode(encoded)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD("$mode|$address".toByteArray())
        return Profile.parse(mode, address, cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
    }

    fun save(profile: Profile) {
        val address = profile.address?.toString()?.trimEnd('/').orEmpty()
        val mode = profile.mode
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD("$mode|$address".toByteArray())
        val encoded = Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(profile.secret.toByteArray()))
        prefs.edit {
            putString("mode", mode.name)
            putString("address_$mode", address)
            putString("secret_$mode", encoded)
        }
    }

    fun clear(mode: Mode) {
        prefs.edit {
            remove("secret_$mode")
            remove("address_$mode")
        }
    }
}
