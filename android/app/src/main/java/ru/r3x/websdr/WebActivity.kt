package ru.r3x.websdr

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.webkit.HttpAuthHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/** Полный веб-интерфейс OpenWebRX: сам вводит basic-авторизацию сайта и, если задана, учётную запись OpenWebRX. */
class WebActivity : Activity() {
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(s: Bundle?) {
        Look.apply(this)
        super.onCreate(s)
        Radio.load(this)
        val p = Radio.source
        val home = Net.parse(p.url)
        if (home == null) { startActivity(Intent(this, DirectoryActivity::class.java)); return finish() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        actionBar?.hide()
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedHttpAuthRequest(v: WebView, h: HttpAuthHandler, host: String, realm: String) {
                // useHttpAuthUsernamePassword() = false, если эти данные уже отвергнуты
                if (host.substringBefore(':') == home.host && h.useHttpAuthUsernamePassword()) h.proceed(p.user, p.pass)
                else {
                    h.cancel()
                    Toast.makeText(this@WebActivity, Net.explain(401, null), Toast.LENGTH_LONG).show()
                }
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.host == home.host && r.url.scheme == home.scheme) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return true
            }
        }
        if (p.owrxUser.isEmpty() || p.kiwi) web.loadUrl(home.toString())
        else web.postUrl(home.newBuilder().addPathSegment("login").addQueryParameter("ref", home.encodedPath).build().toString(), // после входа обратно на главную
            okhttp3.FormBody.Builder().add("user", p.owrxUser).add("password", p.owrxPass).build().let { okio.Buffer().also(it::writeTo).readByteArray() })
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}
