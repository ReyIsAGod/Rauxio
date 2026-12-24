/*
 * Copyright (c) 2026 Rauxio Project
 * Portions ported from spotube-plugin-spotify, Copyright (C) 2026 Sonic Liberation
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.reyisagod.rauxio.discover.spotify

import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import java.net.URISyntaxException
import javax.inject.Inject
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.util.showToast
import timber.log.Timber as L

/** Signs in on Spotify's own page and keeps only the session cookie. Back cancels. */
@AndroidEntryPoint
class SpotifyLoginActivity : AppCompatActivity() {
    @Inject lateinit var client: SpotifyClient
    private var webView: WebView? = null
    private var finishing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = WebView(this)
        webView = view
        val container = FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(view)
        }
        setContentView(container)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        // Shrink pages wider than the screen, such as some captchas, and allow pinch zoom.
        view.settings.useWideViewPort = true
        view.settings.loadWithOverviewMode = true
        view.settings.builtInZoomControls = true
        view.settings.displayZoomControls = false
        view.webViewClient = object : WebViewClient() {
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                // Social logins can end on other Spotify pages, so check for the cookie on all.
                val host = url.toUri().host ?: return
                if (host == "spotify.com" || host.endsWith(".spotify.com")) capture()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean {
                if (request.url.scheme != "intent") return false
                // Google tries to hand verification to Play services. Stay here on the web
                // version that the link names as its fallback.
                val fallback =
                    try {
                        Intent.parseUri(request.url.toString(), Intent.URI_INTENT_SCHEME)
                            .getStringExtra("browser_fallback_url")
                    } catch (e: URISyntaxException) {
                        null
                    }
                if (fallback?.startsWith("https://") == true) view.loadUrl(fallback)
                return true
            }
        }
        view.loadUrl("https://accounts.spotify.com/")
    }

    private fun capture() {
        if (finishing) return
        val cookie = CookieManager.getInstance().getCookie("https://accounts.spotify.com")
            ?.split(";")
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("sp_dc=") }
            ?.removePrefix("sp_dc=")
            ?: return
        finishing = true
        lifecycleScope.launch {
            try {
                client.signIn(cookie)
                showToast(R.string.lng_spotify_connected)
            } catch (e: IOException) {
                L.e("Spotify sign-in failed: ${e.message}")
                showToast(R.string.err_spotify_sign_in)
            }
            finish()
        }
    }

    override fun onDestroy() {
        // Do not leave a second, unencrypted copy of the session in the WebView.
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        webView?.destroy()
        webView = null
        super.onDestroy()
    }
}
