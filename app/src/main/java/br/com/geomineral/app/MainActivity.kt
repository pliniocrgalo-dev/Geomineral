package br.com.geomineral.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.Executors
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSharedFile: Triple<String, String, String>? = null
    @Volatile private var pageLoaded = false
    private val fileIoExecutor = Executors.newSingleThreadExecutor()

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uris = if (result.resultCode == RESULT_OK && data != null) {
            if (data.clipData != null) Array(data.clipData!!.itemCount) { i -> data.clipData!!.getItemAt(i).uri }
            else data.data?.let { arrayOf(it) }
        } else null
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    inner class GeoMineralBridge {
        @JavascriptInterface
        fun fileReady() { runOnUiThread { deliverPendingFile() } }

        @JavascriptInterface
        fun queryAnmAsync(query: String, requestId: String) {
            // Nunca execute rede no thread da interface/WebView.
            Thread {
                var connection: java.net.HttpURLConnection? = null
                val body = try {
                    val base = "https://geo.anm.gov.br/arcgis/rest/services/Producao/Processos_Miner%C3%A1rios_Ativos/FeatureServer/0/query"
                    val uri = Uri.parse(base)
                    if (uri.scheme != "https" || uri.host != "geo.anm.gov.br" ||
                        uri.encodedPath != "/arcgis/rest/services/Producao/Processos_Miner%C3%A1rios_Ativos/FeatureServer/0/query") {
                        throw IllegalArgumentException("Endereço de consulta ANM não autorizado.")
                    }
                    connection = (java.net.URL(uri.toString()).openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        connectTimeout = 20000
                        readTimeout = 30000
                        setRequestProperty("Accept", "application/json")
                        setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                        setRequestProperty("User-Agent", "GeoMineral-Android/1.0")
                    }
                    connection.outputStream.use { it.write(query.toByteArray(Charsets.UTF_8)) }
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: """{"error":{"message":"A ANM retornou resposta vazia (HTTP $code)."}}"""
                } catch (e: Exception) {
                    val message = org.json.JSONObject.quote(e.message ?: "Falha de comunicação com a ANM.")
                    """{"error":{"message":$message}}"""
                } finally {
                    connection?.disconnect()
                }
                val idJson = org.json.JSONObject.quote(requestId)
                val bodyJson = org.json.JSONObject.quote(body)
                runOnUiThread {
                    if (::webView.isInitialized && !isFinishing && !isDestroyed) {
                        webView.evaluateJavascript(
                            "window.geoMineralAnmResponse && window.geoMineralAnmResponse($idJson,$bodyJson);",
                            null
                        )
                    }
                }
            }.start()
        }

        @JavascriptInterface
        fun openExternal(url: String) {
            runOnUiThread {
                val uri = Uri.parse(url)
                if (uri.scheme == "https" && uri.host == "sistemas.anm.gov.br" && uri.path?.startsWith("/SCM") == true) {
                    val viewIntent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
                    try {
                        startActivity(viewIntent)
                    } catch (first: Exception) {
                        try {
                            startActivity(Intent.createChooser(viewIntent, "Abrir Cadastro Mineiro da ANM"))
                        } catch (second: Exception) {
                            android.widget.Toast.makeText(this@MainActivity, "Não foi encontrado um navegador para abrir o Cadastro Mineiro.", android.widget.Toast.LENGTH_LONG).show()
                            android.util.Log.e("GeoMineral", "Não foi possível abrir o Cadastro Mineiro", second)
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        configureWebView()
        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")
        receiveIntent(intent)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = true
        webView.addJavascriptInterface(GeoMineralBridge(), "GeoMineralAndroid")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val picker = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/vnd.google-earth.kml+xml", "application/vnd.google-earth.kmz", "application/zip", "application/x-zip-compressed", "text/xml", "application/xml", "application/octet-stream"))
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                }
                filePicker.launch(Intent.createChooser(picker, "Selecionar arquivo geográfico"))
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageLoaded = true
                deliverPendingFile()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveIntent(intent)
    }

    private fun receiveIntent(intent: Intent?) {
        if (intent == null) return
        val uri = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> sharedUri(intent)
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                uris?.firstOrNull() ?: intent.clipData?.getItemAt(0)?.uri
            }
            else -> null
        } ?: return

        // A leitura e a conversão Base64 podem ser demoradas em KMZ grandes.
        // Mantê-las fora da thread principal evita congelar o WebView e a tela.
        fileIoExecutor.execute {
            try {
                val name = queryDisplayName(uri) ?: "arquivo_geografico"
                val mime = contentResolver.getType(uri) ?: intent.type ?: ""
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    input.readBytes()
                } ?: throw IllegalStateException("O Android não permitiu acessar o anexo compartilhado.")
                val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    pendingSharedFile = Triple(name, mime, encoded)
                    deliverPendingFile()
                }
            } catch (e: Exception) {
                android.util.Log.e("GeoMineral", "Falha ao receber arquivo compartilhado: $uri", e)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        android.widget.Toast.makeText(
                            this@MainActivity,
                            "Não foi possível ler o arquivo compartilhado: ${e.message ?: "erro de leitura"}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun sharedUri(intent: Intent): Uri? {
        @Suppress("DEPRECATION")
        val extra = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        return extra ?: intent.clipData?.getItemAt(0)?.uri ?: intent.data
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) { null }

    private fun deliverPendingFile() {
        if (!pageLoaded || !::webView.isInitialized) return
        val item = pendingSharedFile ?: return
        val name = org.json.JSONObject.quote(item.first)
        val mime = org.json.JSONObject.quote(item.second)
        val data = org.json.JSONObject.quote(item.third)
        webView.evaluateJavascript("window.openSharedGeoFile && window.openSharedGeoFile($name,$mime,$data);", null)
        pendingSharedFile = null
    }

    override fun onDestroy() {
        fileIoExecutor.shutdown()
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.removeJavascriptInterface("GeoMineralAndroid")
            webView.destroy()
        }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
