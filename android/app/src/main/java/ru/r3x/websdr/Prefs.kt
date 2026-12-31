package ru.r3x.websdr

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Настройки. Пароль шифруется ключом из Android Keystore, который нельзя извлечь с телефона. */
class Prefs(c: Context) {
    private val p = c.applicationContext.getSharedPreferences("radio", Context.MODE_PRIVATE)

    /** Справочник источников. Пароли внутри зашифрованы. */
    var sources: List<Source>
        get() {
            val a = runCatching { JSONArray(p.getString("sources", null)) }.getOrNull() ?: return migrate()
            return (0 until a.length()).map { a.getJSONObject(it) }.map { j ->
                fun word(k: String) = j.optString(k).let { if (it.isEmpty()) "" else runCatching { decrypt(it) }.getOrDefault("") }
                Source(j.getString("id"), j.getString("name"), j.getString("url"), j.optString("user"), word("pass"), j.optString("owrxUser"), word("owrxPass"), word("key"), j.optString("type").ifEmpty { Source.OWRX }, j.optBoolean("fav"))
            }
        }
        set(v) {
            fun word(s: String) = if (s.isEmpty()) "" else encrypt(s)
            p.edit().putString("sources", JSONArray(v.map {
                JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("user", it.user).put("pass", word(it.pass))
                    .put("owrxUser", it.owrxUser).put("owrxPass", word(it.owrxPass)).put("key", word(it.key)).put("type", it.type).put("fav", it.fav)
            }).toString()).apply()
        }
    var sourceId: String
        get() = p.getString("source", null) ?: HOME
        set(v) = p.edit().putString("source", v).apply()

    /** Первый запуск: справочник пуст. После версии для одного приёмника его адрес, пароль и настройка становятся первым источником. */
    private fun migrate(): List<Source> {
        if (listOf("url", "user", "pass").none { p.contains(it) } && !configured) return emptyList<Source>().also { sources = it }
        val pass = p.getString("pass", null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: ""
        val l = listOf(Source(HOME, tr("Мой приёмник"), p.getString("url", null) ?: "https://sdr.qso-log.ru/", p.getString("user", null) ?: "", pass))
        sources = l
        setMemory(HOME, JSONObject().put("freq", p.getLong("freq", 0)).put("mod", p.getString("mod", null) ?: "nfm")
            .put("squelch", p.getInt("squelch", Radio.SQL_OFF)).put("bookmarks", JSONArray(p.getString("bookmarks", null) ?: "[]")))
        p.edit().apply { for (k in listOf("url", "user", "pass", "freq", "mod", "squelch", "bookmarks", "title")) remove(k) }.apply()
        return l
    }

    /** Память источника: freq, mod, squelch, profile, tunes {диапазон: [частота, вид, SQ]}, ranges {диапазон: [низ, верх]}, bookmarks. */
    fun memory(id: String): JSONObject = runCatching { JSONObject(p.getString("st.$id", null)!!) }.getOrDefault(JSONObject())
    fun setMemory(id: String, v: JSONObject?) = p.edit().putString("st.$id", v?.toString()).apply()

    /** 0 = сканировать закладки, иначе шаг сетки, Гц. */
    var scanStep: Int
        get() = p.getInt("scanStep", 0)
        set(v) = p.edit().putInt("scanStep", v).apply()
    /** Своя ширина фильтра: «usb:150:2350,cw:750:850». */
    var cuts: Map<String, Pair<Int, Int>>
        get() = (p.getString("cuts", null) ?: "").split(',').mapNotNull { s -> s.split(':').let { l -> if (l.size == 3) l[1].toIntOrNull()?.let { a -> l[2].toIntOrNull()?.let { b -> l[0] to (a to b) } } else null } }.toMap()
        set(v) = p.edit().putString("cuts", v.entries.joinToString(",") { (k, c) -> "$k:${c.first}:${c.second}" }).apply()
    /** Скорость телеграфа, WPM; 0: определять самим. */
    var cwSpeed: Int
        get() = p.getInt("cwSpeed", 0)
        set(v) = p.edit().putInt("cwSpeed", v).apply()
    var cwRus: Boolean
        get() = p.getBoolean("cwRus", false)
        set(v) = p.edit().putBoolean("cwRus", v).apply()
    /** Последний ответ о новой версии (version.json): меню показывает его без запроса в сеть. */
    var update: String
        get() = p.getString("update", null) ?: ""
        set(v) = p.edit().putString("update", v).apply()
    var nr: Int
        get() = p.getInt("nr", 0).coerceIn(0, 2)
        set(v) = p.edit().putInt("nr", v).apply()
    /** Язык: ru, en или пусто, если как в системе. */
    var lang: String
        get() = p.getString("lang", "") ?: ""
        @android.annotation.SuppressLint("ApplySharedPref") // сразу после записи программа перезапускается
        set(v) { p.edit().putString("lang", v).commit() }
    /** Отбор в базе: только работающие. */
    var liveOnly: Boolean
        get() = p.getBoolean("liveOnly", true)
        set(v) = p.edit().putBoolean("liveOnly", v).apply()
    /** Своё место: QTH-локатор или координаты. С телефона не отправляется. */
    var place: String
        get() = p.getString("place", null) ?: ""
        set(v) = p.edit().putString("place", v).apply()
    var configured: Boolean
        get() = p.getBoolean("configured", false)
        set(v) = p.edit().putBoolean("configured", v).apply()
    var autoplay: Boolean
        get() = p.getBoolean("autoplay", true)
        set(v) = p.edit().putBoolean("autoplay", v).apply()
    /** Свои закладки: JSON в том же виде, что у сервера. */
    var own: String
        get() = p.getString("own", null) ?: "[]"
        set(v) = p.edit().putString("own", v).apply()
    var alerts: Set<String>
        get() = p.getStringSet("alerts", null)?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("alerts", v).apply()
    var priority: Long
        get() = p.getLong("priority", 0)
        set(v) = p.edit().putLong("priority", v).apply()
    /** Пауза после конца передачи, с. */
    var hang: Int
        get() = p.getInt("hang", 3)
        set(v) = p.edit().putInt("hang", v).apply()
    /** Лимит стоянки сканера, с. 0 = без лимита. */
    var stay: Int
        get() = p.getInt("stay", 120)
        set(v) = p.edit().putInt("stay", v).apply()
    /** Тёмная или светлая подборка вслед за системой. */
    var autoTheme: Boolean
        get() = p.getBoolean("autoTheme", false)
        set(v) = p.edit().putBoolean("autoTheme", v).apply()
    /** Scheme.encode() */
    var colors: String
        get() = p.getString("colors", null) ?: ""
        set(v) = p.edit().putString("colors", v).apply()
    var invert: Boolean
        get() = p.getBoolean("invert", false)
        set(v) = p.edit().putBoolean("invert", v).apply()
    var palette: Int
        get() = p.getInt("palette", 0)
        set(v) = p.edit().putInt("palette", v).apply()
    var updateChecked: Long
        get() = p.getLong("updateChecked", 0)
        set(v) = p.edit().putLong("updateChecked", v).apply()
    var noScan: Set<String>
        get() = p.getStringSet("noScan", null)?.toSet() ?: emptySet()
        set(v) = p.edit().putStringSet("noScan", v).apply()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
            generateKey()
        }
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val raw = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12)) }
        return String(c.doFinal(raw, 12, raw.size - 12))
    }

    companion object {
        const val HOME = "home"
        private const val ALIAS = "websdr-password"
        private const val AES = "AES/GCM/NoPadding"
    }
}
