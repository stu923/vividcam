package com.mashok.mydm

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.io.File

/**
 * Lets the user sign in to a site inside the app, then keeps that site's login cookies on the phone
 * so the engine can download videos that need an account (or pass a "confirm you're not a bot" check).
 */
class SignInActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = intent.getStringExtra("host") ?: run { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0A0A0C")) }
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // look like normal Chrome, some sites refuse sign-in inside apps otherwise
        web.settings.userAgentString = web.settings.userAgentString.replace("; wv", "").replace(Regex("Version/\\d+\\.\\d+ "), "")
        web.webViewClient = WebViewClient()
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(24, 90, 24, 16) }
        bar.addView(TextView(this).apply { text = "Sign in to $host, then tap Done"; setTextColor(Color.WHITE); textSize = 14f },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(this).apply {
            text = "  Done  "; setTextColor(Color.WHITE); textSize = 15f; setBackgroundColor(Color.parseColor("#4F8CFF")); setPadding(36, 20, 36, 20)
            setOnClickListener {
                CookieManager.getInstance().flush()
                val n = Cookies.save(this@SignInActivity, host)
                Toast.makeText(this@SignInActivity, if (n > 0) "Signed in. Try the link again." else "No sign-in found for $host", Toast.LENGTH_LONG).show()
                finish()
            }
        })
        root.addView(bar)
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl("https://$host")
    }
}

object Cookies {
    fun file(ctx: android.content.Context) = File(ctx.filesDir, "cookies.txt")

    private fun baseDomain(host: String): String {
        val p = host.removePrefix("www.").removePrefix("m.").split(".")
        return if (p.size > 2) p.takeLast(2).joinToString(".") else p.joinToString(".")
    }

    /** Writes the site's cookies in the cookies.txt format the engine reads. Returns how many were saved. */
    fun save(ctx: android.content.Context, host: String): Int {
        val domain = "." + baseDomain(host)
        val raw = CookieManager.getInstance().getCookie("https://$host") ?: return 0
        val expiry = System.currentTimeMillis() / 1000 + 180L * 24 * 3600
        val fresh = raw.split(";").mapNotNull {
            val i = it.indexOf('='); if (i <= 0) null
            else "$domain\tTRUE\t/\tTRUE\t$expiry\t${it.substring(0, i).trim()}\t${it.substring(i + 1).trim()}"
        }
        val f = file(ctx)
        val old = if (f.exists()) f.readLines().filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("$domain\t") } else emptyList()
        f.writeText("# Netscape HTTP Cookie File\n" + (old + fresh).joinToString("\n") + "\n")
        return fresh.size
    }
}
