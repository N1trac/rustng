package com.v2ray.ang.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.main.MainActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UrlSchemeActivity : BaseComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            try {
                val link = when (intent.action) {
                    Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                        ?.takeIf { intent.type == "text/plain" }
                    Intent.ACTION_VIEW -> intent.data?.let { uri ->
                        if (uri.host !in setOf("install-config", "install-sub")) return@let null
                        val url = uri.getQueryParameter("url") ?: return@let null
                        if ('#' !in url && !uri.encodedFragment.isNullOrEmpty()) {
                            "$url#${uri.encodedFragment}"
                        } else url
                    }
                    else -> null
                }
                if (link.isNullOrBlank()) {
                    toastError(R.string.toast_failure)
                } else {
                    val (count, countSub) = withContext(Dispatchers.IO) {
                        val input = if ("://" in link) link else Uri.decode(link)
                        AngConfigManager.importBatchConfig(input, "", false)
                    }
                    toast(if (count + countSub > 0) R.string.import_subscription_success else R.string.import_subscription_failure)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "URL import failed: ${error.javaClass.simpleName}")
                toastError(R.string.toast_failure)
            }
            startActivity(Intent(this@UrlSchemeActivity, MainActivity::class.java))
            finish()
        }
    }

    @Composable
    override fun ScreenContent() {
    }
}
