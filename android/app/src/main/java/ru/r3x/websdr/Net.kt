package ru.r3x.websdr

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object Net {
    // Переадресации отключены: логин и пароль уходят только на адрес из настроек.
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** Приводит введённый адрес к виду "схема://хост[:порт]/путь/". */
    fun parse(text: String): HttpUrl? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val u = (if ("://" in t) t else "https://$t").toHttpUrlOrNull() ?: return null
        val b = u.newBuilder().username("").password("").query(null).fragment(null)
        return (if (u.encodedPath.endsWith("/")) b else b.addPathSegment("")).build()
    }

    fun isLan(host: String) = host == "localhost" || host.endsWith(".local") ||
        Regex("""(10|127)\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+""").matches(host)

    fun request(url: HttpUrl, user: String, pass: String): Request = Request.Builder().url(url).apply {
        if (user.isNotEmpty()) header("Authorization", Credentials.basic(user, pass, Charsets.UTF_8))
    }.build()

    /** Понятное описание HTTP-ошибки. */
    fun explain(code: Int, location: String?): String = when (code) {
        401 -> tr("Неверный пользователь или пароль")
        403 -> tr("Сервер запретил доступ. Если включён VPN, попробуйте выключить его")
        in 300..399 -> tr("Сервер перенаправляет на {}. Укажите его в настройках", location ?: tr("другой адрес"))
        502, 503, 504 -> tr("Приёмник сейчас не на связи (ошибка {})", code)
        else -> tr("Ошибка сервера {}", code)
    }

    /** Ошибки, при которых повторять попытки бессмысленно. */
    fun isFatal(code: Int) = code == 401 || code == 403 || code == 404 || code in 300..399
}
