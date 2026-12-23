package io.github.tommo1818.t3talkie

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import io.github.tommo1818.t3talkie.core.HostMemory
import io.github.tommo1818.t3talkie.core.Model
import io.github.tommo1818.t3talkie.core.Recap
import io.github.tommo1818.t3talkie.core.Tell
import io.github.tommo1818.t3talkie.core.WalkSettings
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class TalkieApp : Application() {
    val store by lazy { Store(this) }
    val voiceFiles by lazy { VoiceFiles(java.io.File(filesDir, "voice")) }
    val natural by lazy { NaturalVoice(voiceFiles) }
}

val Context.app get() = applicationContext as TalkieApp
val Context.store get() = (applicationContext as TalkieApp).store

enum class MicChoice { Headphones, Phone }
enum class PressMode { Smart, Off }

class Store(context: Context) : HostMemory {
    private val prefs = context.getSharedPreferences("t3talkie", Context.MODE_PRIVATE)

    var address: String?
        get() = prefs.getString("address", null)
        set(v) = prefs.edit().putString("address", v).apply()

    /** The T3 sign-in, encrypted with a key that never leaves the phone's keystore. */
    var token: String?
        get() = prefs.getString("token", null)?.let { runCatching { decrypt(it) }.getOrNull() }
        set(v) = prefs.edit().putString("token", v?.let(::encrypt)).apply()

    var threadIds: Set<String>
        get() = prefs.getStringSet("threads", null)?.toSet().orEmpty()
        set(v) = prefs.edit().putStringSet("threads", v).apply()

    override var hostThread: String?
        get() = prefs.getString("hostThread", null)
        set(v) = prefs.edit().putString("hostThread", v).apply()

    override var hostModel: Model?
        get() {
            val provider = prefs.getString("modelProvider", null) ?: return null
            return Model(provider, prefs.getString("modelId", null) ?: return null, prefs.getString("modelLabel", null).orEmpty())
        }
        set(v) {
            // A thread keeps its model, so a new choice needs a new host thread.
            if (v?.key != hostModel?.key) hostThread = null
            prefs.edit().putString("modelProvider", v?.provider).putString("modelId", v?.id).putString("modelLabel", v?.label).apply()
        }

    var roundupMinutes: Int
        get() = prefs.getInt("roundup", 10)
        set(v) = prefs.edit().putInt("roundup", v).apply()
    var speakWhenFinished: Boolean
        get() = prefs.getBoolean("finished", true)
        set(v) = prefs.edit().putBoolean("finished", v).apply()
    /** Which natural voice, or -1 for the phone's basic one. */
    var voice: Int
        get() = prefs.getInt("voice", 0)
        set(v) = prefs.edit().putInt("voice", v).apply()
    var asides: Boolean
        get() = prefs.getBoolean("asides", true)
        set(v) = prefs.edit().putBoolean("asides", v).apply()
    var tell: Tell
        get() = Tell.valueOf(prefs.getString("tell", null) ?: Tell.Voice.name)
        set(v) = prefs.edit().putString("tell", v.name).apply()
    var buzz: Boolean
        get() = prefs.getBoolean("buzz", true)
        set(v) = prefs.edit().putBoolean("buzz", v).apply()
    var headphonesOnly: Boolean
        get() = prefs.getBoolean("headphonesOnly", false)
        set(v) = prefs.edit().putBoolean("headphonesOnly", v).apply()
    var mic: MicChoice
        get() = MicChoice.valueOf(prefs.getString("mic", null) ?: MicChoice.Headphones.name)
        set(v) = prefs.edit().putString("mic", v.name).apply()
    var press: PressMode
        get() = PressMode.valueOf(prefs.getString("press", null) ?: PressMode.Smart.name)
        set(v) = prefs.edit().putString("press", v.name).apply()

    var palette: Palette
        get() = Palette.entries.firstOrNull { it.name == prefs.getString("palette", null) } ?: Palette.Wallpaper
        set(v) = prefs.edit().putString("palette", v.name).apply()
    var brightness: Brightness
        get() = Brightness.entries.firstOrNull { it.name == prefs.getString("brightness", null) } ?: Brightness.Phone
        set(v) = prefs.edit().putString("brightness", v.name).apply()

    /** What happened on the last walk, until the user has read it. */
    var recap: Recap?
        get() = prefs.getString("recap", null)?.let(Recap::parse)
        set(v) = prefs.edit().putString("recap", v?.toJson()).apply()

    fun walkSettings() = WalkSettings(threadIds.toList(), roundupMinutes * 60_000L, speakWhenFinished, asides = asides, tell = tell)

    fun forgetServer() {
        prefs.edit().remove("token").remove("threads").remove("hostThread").remove("modelProvider").remove("modelId").remove("modelLabel").remove("recap").apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return c.doFinal(b, 12, b.size - 12).decodeToString()
    }

    private companion object { const val KEY = "t3talkie-token" }
}
