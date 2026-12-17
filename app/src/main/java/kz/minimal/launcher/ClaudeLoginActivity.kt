package kz.minimal.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout

/** Встроенный браузер для входа в claude.ai. Логин и пароль вводите вы сами, приложение их не видит. */
class ClaudeLoginActivity : Activity() {

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Color.BLACK)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        bar.addView(
            label("Войдите в Claude по email.\nВход через Google здесь не сработает.", 13f, Ui.DIM, Ui.REGULAR),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        bar.addView(label("Готово", 16f, Ui.ACCENT, Ui.MEDIUM).apply {
            setPadding(dp(16), dp(8), 0, dp(8))
            setOnClickListener {
                if (ClaudeUsage.webLoggedIn()) finishOk() else toast("Вход ещё не выполнен")
            }
        })
        root.addView(bar)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    if (url != null && !url.contains("/login") && !url.contains("/magic-link") &&
                        ClaudeUsage.webLoggedIn()
                    ) finishOk()
                }
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl("${ClaudeUsage.BASE}/login")
    }

    private fun finishOk() {
        if (isFinishing) return
        CookieManager.getInstance().flush()
        ClaudeUsage.saveFromWebView(this)      // копия сессии — в зашифрованное хранилище приложения
        Prefs.setClaudeOrg(this, "")
        Prefs.setClaudeCache(this, "")
        Prefs.setClaudeStatus(this, "")
        setResult(RESULT_OK)
        finish()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else finish()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
