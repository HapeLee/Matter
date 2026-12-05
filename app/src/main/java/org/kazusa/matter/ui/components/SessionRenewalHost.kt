package org.kazusa.matter.ui.components

import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.kazusa.matter.core.network.WeiboRequestHeaders
import org.kazusa.matter.core.session.SessionRenewalCoordinator
import org.kazusa.matter.data.repository.AuthCookieSanitizer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 静默续期的 WebView 宿主：不可见、不可聚焦、只负责跑一次 SSO 并交回 Cookie。
 *
 * 为什么不复用登录页的 WebView：登录页只在用户主动登录时存在，续期要发生在任意页面。
 * 这里挂在导航根上，用 [SessionRenewalCoordinator.renewing] 当开关，跑完即销毁。
 *
 * 安全边界：
 * - 沿用登录页那份 UA 与第三方 Cookie 设置，避免被 passport 判成换了客户端；
 * - 只在**已经跳回目标站**时交回 Cookie（停在 signin 页说明 SSO 会话也没了，交回旧值没有意义）；
 * - 交回后由 `AuthRepository.renewSessionIfDue` 再用 `/api/config` 校验一次，WebView 说什么都不作数。
 */
@Composable
fun SessionRenewalHost(
    coordinator: SessionRenewalCoordinator,
    modifier: Modifier = Modifier
) {
    val renewing by coordinator.renewing.collectAsStateWithLifecycle()
    if (!renewing) return

    AndroidView(
        factory = { context ->
            val delivered = AtomicBoolean(false)
            WebView(context).apply {
                isFocusable = false
                isFocusableInTouchMode = false
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = WeiboRequestHeaders.USER_AGENT

                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(this, true)

                fun harvest(currentUrl: String?) {
                    if (currentUrl == null) return
                    if (delivered.get()) return
                    val atSignin = currentUrl.contains("passport.weibo.com/sso/signin") ||
                        currentUrl.contains("login.sina.com.cn")
                    if (atSignin) return
                    val onTarget = currentUrl.contains("m.weibo.cn") ||
                        currentUrl.contains("weibo.com") ||
                        currentUrl.contains("sina.cn") ||
                        currentUrl.contains("crossdomain")
                    if (!onTarget) return

                    val pool = buildString {
                        append(cookieManager.getCookie("https://m.weibo.cn").orEmpty()).append("; ")
                        append(cookieManager.getCookie("https://weibo.cn").orEmpty()).append("; ")
                        append(cookieManager.getCookie("https://weibo.com").orEmpty()).append("; ")
                        append(cookieManager.getCookie("https://passport.weibo.com").orEmpty()).append("; ")
                        append(cookieManager.getCookie("https://sina.cn").orEmpty()).append("; ")
                        append(cookieManager.getCookie(currentUrl).orEmpty())
                    }
                    val sanitized = AuthCookieSanitizer.canonicalize(pool)
                    if (!sanitized.contains("SUB=")) return
                    if (delivered.compareAndSet(false, true)) {
                        coordinator.deliver(sanitized)
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                        super.doUpdateVisitedHistory(view, url, isReload)
                        harvest(url)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        harvest(url)
                    }
                }

                loadUrl(RENEWAL_URL)
            }
        },
        onRelease = { view ->
            runCatching {
                view.stopLoading()
                view.destroy()
            }
        },
        // 1dp + 全透明：必须参与布局，尺寸为 0 时部分 WebView 不触发加载
        modifier = modifier
            .size(1.dp)
            .alpha(0f)
    )
}

/** 与登录页同一个入口：passport 的 SSO 会按当前会话直接换发 Cookie 并跳回 m 站。 */
private const val RENEWAL_URL =
    "https://passport.weibo.com/sso/signin?entry=wapsso&source=wapssowb&url=https%3A%2F%2Fm.weibo.cn%2F"
