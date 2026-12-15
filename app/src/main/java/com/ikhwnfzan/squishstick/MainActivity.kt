package com.ikhwnfzan.squishstick

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSharedUrl: String? = null

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            filePathCallback?.onReceiveValue(uris)
            filePathCallback = null
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }

        webView.addJavascriptInterface(WhatsAppBridge(), "AndroidWhatsAppBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pendingSharedUrl?.let { shared ->
                    injectSharedUrl(shared)
                    pendingSharedUrl = null
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: return false
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ if(typeof state !== 'undefined' && state.view === 'studio'){ showView('landing'); return 'handled'; } return 'exit'; })()"
                ) { result ->
                    if (result != "\"handled\"") {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        extractSharedText(intent)
        webView.loadUrl("file:///android_asset/index.html")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        extractSharedText(intent)
        pendingSharedUrl?.let {
            injectSharedUrl(it)
            pendingSharedUrl = null
        }
    }

    private fun extractSharedText(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val urlMatch = Regex("(https?://(?:x\\.com|twitter\\.com)/[^\\s]+)").find(text)
            pendingSharedUrl = urlMatch?.value ?: text
        }
    }

    private fun injectSharedUrl(url: String) {
        val escaped = JSONObject.quote(url)
        webView.evaluateJavascript("window.receiveSharedXUrl && window.receiveSharedXUrl($escaped);", null)
    }

    inner class WhatsAppBridge {

        @JavascriptInterface
        fun isNativeAndroid(): Boolean = true

        @JavascriptInterface
        fun importStickerPack(payloadJson: String) {
            runOnUiThread {
                try {
                    val obj = JSONObject(payloadJson)
                    val packName = obj.optString("packName", "Squishstick Pack")
                    val publisher = obj.optString("publisher", "Squishstick")
                    val trayBase64 = obj.getString("trayBase64")
                    val arr = obj.getJSONArray("stickersBase64")
                    val list = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        list.add(arr.getString(i))
                    }

                    val pack = StickerPackStorage.savePackFromWeb(
                        this@MainActivity,
                        packName,
                        publisher,
                        trayBase64,
                        list
                    )

                    launchWhatsAppStickerIntent(pack)
                } catch (e: Exception) {
                    Toast.makeText(
                        this@MainActivity,
                        "Pack error: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        @JavascriptInterface
        fun shareSingleWebp(base64Webp: String) {
            runOnUiThread {
                try {
                    val pure = if (base64Webp.contains(",")) base64Webp.substringAfter(",") else base64Webp
                    val bytes = android.util.Base64.decode(pure, android.util.Base64.DEFAULT)
                    val outFile = File(StickerPackStorage.getPackDir(this@MainActivity), "share_single.webp")
                    outFile.writeBytes(bytes)

                    val uri = Uri.parse(
                        "content://${BuildConfig.CONTENT_PROVIDER_AUTHORITY}/stickers_asset/squishstick_pack/share_single.webp"
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/webp"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Share Sticker"))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchWhatsAppStickerIntent(pack: StickerPackModel) {
        val intent = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
            putExtra("sticker_pack_id", pack.identifier)
            putExtra("sticker_pack_authority", BuildConfig.CONTENT_PROVIDER_AUTHORITY)
            putExtra("sticker_pack_name", pack.name)
        }

        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            intent.setPackage("com.whatsapp.w4b")
            try {
                startActivity(intent)
            } catch (e2: ActivityNotFoundException) {
                Toast.makeText(
                    this,
                    "WhatsApp is not installed on this device.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
