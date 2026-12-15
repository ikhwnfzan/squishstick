package com.ikhwnfzan.squishstick

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONArray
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

    // Required by WhatsApp AddThirdPartyStickerPackActivity so getCallingActivity() is non-null
    private val addStickerPackLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            val validationError = data?.getStringExtra("validation_error")
            if (!validationError.isNullOrEmpty()) {
                Toast.makeText(this, "WhatsApp error: $validationError", Toast.LENGTH_LONG).show()
            } else if (result.resultCode == RESULT_OK) {
                Toast.makeText(this, "Added to WhatsApp stickers!", Toast.LENGTH_SHORT).show()
            }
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
                } catch (_: Exception) {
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
        fun getExistingPackNamesJson(): String {
            val names = StickerPackStorage.loadAllPacks(this@MainActivity).map { it.name }
            return JSONArray(names).toString()
        }

        @JavascriptInterface
        fun packNameExists(packName: String): Boolean {
            return StickerPackStorage.hasPackWithName(this@MainActivity, packName)
        }

        @JavascriptInterface
        fun importStickerPack(payloadJson: String) {
            runOnUiThread {
                try {
                    val obj = JSONObject(payloadJson)
                    val packName = obj.optString("packName", "Squishstick Pack").trim()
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
                } catch (dup: DuplicatePackNameException) {
                    Toast.makeText(
                        this@MainActivity,
                        dup.message ?: "Pack name already exists. Please use a different name.",
                        Toast.LENGTH_LONG
                    ).show()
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
        fun saveFile(base64Data: String, fileName: String, mimeType: String) {
            runOnUiThread {
                try {
                    val bytes = StickerPackStorage.decodeBase64Payload(base64Data)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val isImage = mimeType.startsWith("image/")
                        val collection = if (isImage) {
                            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        } else {
                            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                        }
                        val subFolder = if (isImage) {
                            Environment.DIRECTORY_PICTURES + "/Squishstick"
                        } else {
                            Environment.DIRECTORY_DOWNLOADS + "/Squishstick"
                        }
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                            put(MediaStore.MediaColumns.RELATIVE_PATH, subFolder)
                        }
                        val uri = contentResolver.insert(collection, values)
                            ?: throw IllegalStateException("MediaStore insert failed")
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                        Toast.makeText(
                            this@MainActivity,
                            "Saved $fileName to ${if (isImage) "Pictures/Squishstick" else "Downloads/Squishstick"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        val dir = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            "Squishstick"
                        )
                        if (!dir.exists()) dir.mkdirs()
                        File(dir, fileName).writeBytes(bytes)
                        Toast.makeText(this@MainActivity, "Saved to Downloads/Squishstick/$fileName", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Save failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareFile(base64Data: String, fileName: String, mimeType: String) {
            runOnUiThread {
                try {
                    val bytes = StickerPackStorage.decodeBase64Payload(base64Data)
                    val sharedDir = File(cacheDir, "shared")
                    if (!sharedDir.exists()) sharedDir.mkdirs()
                    val outFile = File(sharedDir, fileName)
                    outFile.writeBytes(bytes)

                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        BuildConfig.FILE_PROVIDER_AUTHORITY,
                        outFile
                    )

                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = mimeType
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    val chooser = Intent.createChooser(sendIntent, "Share Squishstick").apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(chooser)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Share failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchWhatsAppStickerIntent(pack: StickerPackModel) {
        val baseIntent = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
            putExtra("sticker_pack_id", pack.identifier)
            putExtra("sticker_pack_authority", BuildConfig.CONTENT_PROVIDER_AUTHORITY)
            putExtra("sticker_pack_name", pack.name)
        }

        val candidates = listOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business"
        )

        val installedTargets = candidates.mapNotNull { (pkg, label) ->
            val targeted = Intent(baseIntent).setPackage(pkg)
            if (targeted.resolveActivity(packageManager) != null) {
                Triple(pkg, label, targeted)
            } else {
                null
            }
        }

        when {
            installedTargets.size > 1 -> {
                val labels = installedTargets.map { it.second }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Add \"${pack.name}\" to")
                    .setItems(labels) { _, which ->
                        try {
                            addStickerPackLauncher.launch(installedTargets[which].third)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(this, "Could not open ${labels[which]}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            installedTargets.size == 1 -> {
                try {
                    addStickerPackLauncher.launch(installedTargets[0].third)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, "Could not open ${installedTargets[0].second}", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                try {
                    addStickerPackLauncher.launch(Intent.createChooser(baseIntent, "Add sticker pack to"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(
                        this,
                        "WhatsApp or WhatsApp Business is not installed on this device.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
