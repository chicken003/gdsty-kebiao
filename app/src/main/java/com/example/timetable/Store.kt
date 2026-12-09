package com.example.timetable

import android.content.Context
import android.content.SharedPreferences
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 把 OkHttp 的 cookie 持久化到 SharedPreferences，
 * 这样下次启动不用重新登录（会话没过期的话）。
 */
class PersistCookieJar(private val prefs: SharedPreferences) : CookieJar {

    private val store = HashMap<String, MutableMap<String, String>>() // domain -> name -> value

    init {
        runCatching {
            val raw = prefs.getString(KEY, "{}") ?: "{}"
            val o = JSONObject(raw)
            o.keys().forEach { domain ->
                val m = HashMap<String, String>()
                val sub = o.getJSONObject(domain)
                sub.keys().forEach { k -> m[k] = sub.getString(k) }
                store[domain] = m
            }
        }
    }

    @Synchronized
    private fun persist() {
        runCatching {
            val o = JSONObject()
            store.forEach { (d, m) ->
                val sub = JSONObject()
                m.forEach { (k, v) -> sub.put(k, v) }
                o.put(d, sub)
            }
            prefs.edit().putString(KEY, o.toString()).apply()
        }
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        cookies.forEach { c ->
            store.getOrPut(c.domain) { HashMap() }[c.name] = c.value
        }
        persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val host = url.host
        val out = ArrayList<Cookie>()
        store.forEach { (domain, map) ->
            if (host == domain || host.endsWith(".$domain")) {
                map.forEach { (name, value) ->
                    val b = Cookie.Builder().name(name).value(value).path("/")
                    if (domain.startsWith(".")) b.domain(domain.substring(1)) else b.domain(domain)
                    runCatching { out.add(b.build()) }
                }
            }
        }
        return out
    }

    @Synchronized
    fun clear() {
        store.clear()
        prefs.edit().remove(KEY).apply()
    }

    companion object {
        private const val KEY = "jar"
    }
}

/** 账号密码本地存储：密码用 Android Keystore 的 AES/GCM 加密，不落明文 */
object Creds {
    private const val NAME = "creds"
    private const val USER = "user"
    private const val PASS_ENC = "pass_enc"
    private const val REMEMBER = "remember"
    private const val LAST_USER = "last_user"

    // 1.0~1.4 的旧字段（简单 XOR 混淆），只用于一次性迁移
    private const val LEGACY_CAS_USER = "casUser"
    private const val LEGACY_CAS_PASS = "casPass"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun save(ctx: Context, vpnUser: String, vpnPass: String, casUser: String, casPass: String) {
        migrateLegacy(ctx)
        val p = prefs(ctx).edit()
        p.putString(USER, casUser)
        p.putBoolean(REMEMBER, true)
        if (casPass.isEmpty()) {
            p.remove(PASS_ENC)
        } else {
            val enc = SecureCreds.encrypt(casPass)
            if (enc.isNullOrEmpty()) {
                p.remove(PASS_ENC)
            } else {
                p.putString(PASS_ENC, enc)
            }
        }
        p.remove(LEGACY_CAS_USER)
        p.remove(LEGACY_CAS_PASS)
        p.remove("vpnUser")
        p.remove("vpnPass")
        p.apply()
    }

    /** 退出登录：清掉会话相关的一切（含用于备注归属的 last_user） */
    fun clear(ctx: Context) {
        prefs(ctx).edit().clear().apply()
    }

    /** 只清保存的账号密码，保留 last_user，避免已登录时备注串到空账号 */
    fun clearCredentials(ctx: Context) {
        prefs(ctx).edit()
            .remove(USER)
            .remove(PASS_ENC)
            .remove(REMEMBER)
            .remove(LEGACY_CAS_USER)
            .remove(LEGACY_CAS_PASS)
            .remove("vpnUser")
            .remove("vpnPass")
            .apply()
    }

    fun setActiveUser(ctx: Context, user: String) {
        if (user.isNotBlank()) prefs(ctx).edit().putString(LAST_USER, user).apply()
    }

    fun activeUser(ctx: Context): String {
        val last = prefs(ctx).getString(LAST_USER, "") ?: ""
        return if (last.isNotBlank()) last else username(ctx)
    }

    fun hasSaved(ctx: Context): Boolean {
        val p = prefs(ctx)
        return !p.getString(USER, "").isNullOrBlank() || !p.getString(PASS_ENC, "").isNullOrBlank()
    }

    fun read(ctx: Context): Array<String> {
        migrateLegacy(ctx)
        val p = prefs(ctx)
        val user = p.getString(USER, "") ?: ""
        val raw = p.getString(PASS_ENC, "") ?: ""
        val pass = if (raw.isEmpty()) "" else {
            val v = SecureCreds.decrypt(raw)
            if (v == null) {
                // Keystore 里的密钥失效或数据损坏：清掉坏数据，让用户重新输入
                p.edit().remove(PASS_ENC).apply()
                ""
            } else {
                v
            }
        }
        return arrayOf("", "", user, pass)
    }

    fun remember(ctx: Context): Boolean = prefs(ctx).getBoolean(REMEMBER, true)

    /** 只读学号，不解密密码，供备注等高频调用使用 */
    fun username(ctx: Context): String = prefs(ctx).getString(USER, "") ?: ""

    fun hasSavedPassword(ctx: Context): Boolean = read(ctx)[3].isNotEmpty()

    /** 把旧版 XOR 混淆的学号密码迁移成 Keystore 加密，迁移后删除旧字段 */
    private fun migrateLegacy(ctx: Context) {
        val p = prefs(ctx)
        if (!p.contains(LEGACY_CAS_PASS) && !p.contains(LEGACY_CAS_USER)) return
        val oldUser = deobf(p.getString(LEGACY_CAS_USER, "") ?: "")
        val oldPass = deobf(p.getString(LEGACY_CAS_PASS, "") ?: "")

        // 加密失败时保留旧字段，避免把唯一一份密码弄丢
        val enc = if (oldPass.isEmpty()) "" else SecureCreds.encrypt(oldPass)
        if (oldPass.isNotEmpty() && enc.isNullOrEmpty()) return

        val e = p.edit()
        if (oldUser.isNotEmpty()) e.putString(USER, oldUser)
        if (!enc.isNullOrEmpty()) e.putString(PASS_ENC, enc)
        e.remove(LEGACY_CAS_USER).remove(LEGACY_CAS_PASS)
            .remove("vpnUser").remove("vpnPass")
            .apply()
    }

    private const val XOR_KEY = "school-kb-2026"

    private fun obf(s: String): String {
        if (s.isEmpty()) return ""
        val bytes = s.toByteArray(Charsets.UTF_8)
        for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor XOR_KEY[i % XOR_KEY.length].code).toByte()
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun deobf(s: String): String {
        if (s.isEmpty()) return ""
        return runCatching {
            val bytes = android.util.Base64.decode(s, android.util.Base64.NO_WRAP)
            for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor XOR_KEY[i % XOR_KEY.length].code).toByte()
            String(bytes, Charsets.UTF_8)
        }.getOrDefault("")
    }
}

/**
 * Android Keystore 里的 AES/GCM 密钥，不可导出；密文格式为 Base64(IV + ciphertext)。
 * 这里不使用任何固定密钥，卸载重装或清除数据后旧密文自然失效。
 */
object SecureCreds {
    private const val ALIAS = "gdsty_cred_aes_v1"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    fun encrypt(plain: String): String? {
        if (plain.isEmpty()) return ""
        return runCatching {
            val cipher = javax.crypto.Cipher.getInstance(TRANSFORM)
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val out = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, out, 0, iv.size)
            System.arraycopy(ct, 0, out, iv.size, ct.size)
            android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP)
        }.getOrNull()
    }

    fun decrypt(encoded: String): String? {
        if (encoded.isEmpty()) return ""
        return runCatching {
            val data = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
            if (data.size <= 12) return null
            val iv = data.copyOfRange(0, 12)
            val ct = data.copyOfRange(12, data.size)
            val cipher = javax.crypto.Cipher.getInstance(TRANSFORM)
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun key(): java.security.Key {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val kg = javax.crypto.KeyGenerator.getInstance(
            android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = android.security.keystore.KeyGenParameterSpec.Builder(
            ALIAS,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }
}

/** 本地缓存：元信息 + 每周课表原始 JSON + 节次作息 */
object Cache {
    private const val NAME = "cache"
    private const val META = "meta"
    private const val PERIODS = "periods"
    private const val LAST_UPDATE = "last_update"
    private const val OWNER = "owner"

    private fun p(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun putMeta(ctx: Context, json: String) = p(ctx).edit().putString(META, json).apply()
    fun getMeta(ctx: Context): String? = p(ctx).getString(META, null)

    fun putPeriods(ctx: Context, json: String) = p(ctx).edit().putString(PERIODS, json).apply()
    fun getPeriods(ctx: Context): String? = p(ctx).getString(PERIODS, null)

    private fun weekKey(semester: String, week: Int) = "w_${semester}_$week"
    private fun rawKey(semester: String) = "raw_$semester"

    /** 整学期原始课表：一次请求就能缓存整学期，之后任何一周都能离线解析 */
    fun putSemesterRaw(ctx: Context, semester: String, raw: String) {
        p(ctx).edit()
            .putString(rawKey(semester), raw)
            .putLong(LAST_UPDATE, System.currentTimeMillis())
            .apply()
    }

    fun putWeek(ctx: Context, semester: String, week: Int, raw: String) {
        p(ctx).edit()
            .putString(weekKey(semester, week), raw)
            .putString(rawKey(semester), raw)
            .putLong(LAST_UPDATE, System.currentTimeMillis())
            .apply()
    }

    fun lastUpdate(ctx: Context): Long = p(ctx).getLong(LAST_UPDATE, 0L)

    /** 优先取本周缓存；没有时回退到整学期原始 JSON（旧版缓存也兼容） */
    fun getWeek(ctx: Context, semester: String, week: Int): String? =
        p(ctx).getString(weekKey(semester, week), null)
            ?: p(ctx).getString(rawKey(semester), null)

    fun setOwner(ctx: Context, user: String) = p(ctx).edit().putString(OWNER, user).apply()
    fun owner(ctx: Context): String = p(ctx).getString(OWNER, "") ?: ""

    fun clearAll(ctx: Context) = p(ctx).edit().clear().apply()
}
