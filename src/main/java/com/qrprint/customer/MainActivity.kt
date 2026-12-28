package com.qrprint.customer

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    companion object {
        private const val BASE_URL = "https://qr-print-ochre.vercel.app"
        private const val DEFAULT_CAFE_URL = "https://qr-print-ochre.vercel.app/c/the-smart-cafe-4ggv"
        private const val START_WITH_SCANNER = true
        private const val PULL_REFRESH_ALLOWED = true
        private const val PREFS_NAME = "qr_print_customer_private_prefs"
        private const val KEY_RECENT_CAFES = "recent_cafes_json"
        private const val KEY_LAST_CAFE_URL = "last_cafe_url"
        private const val KEY_WEBVIEW_STATE = "webview_state"
        private const val MAX_RECENT_CAFES = 10
        private val SLUG_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9-_]{1,79}$")
    }

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var cafeHeaderText: TextView
    private lateinit var offlineBanner: LinearLayout

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraPhotoUri: Uri? = null

    @Volatile
    private var isImageEditingMode = false

    @Volatile
    private var pullRefreshDynamicEnabled = PULL_REFRESH_ALLOWED

    private var initialDeepLinkHandled = false

    private val qrScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val scannedRaw = result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_VALUE)
            if (!scannedRaw.isNullOrBlank()) {
                handleVerifiedCafeInput(scannedRaw)
            }
        } else if (webView.url.isNullOrBlank()) {
            val fallback = getRecentCafesList().firstOrNull()?.optString("fullUrl") ?: DEFAULT_CAFE_URL
            loadCafeUrl(fallback)
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback ?: return@registerForActivityResult
        var results: Array<Uri>? = null

        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            if (data == null || (data.data == null && data.clipData == null)) {
                cameraPhotoUri?.let { results = arrayOf(it) }
            } else if (data.clipData != null) {
                val count = data.clipData!!.itemCount
                results = Array(count) { i -> data.clipData!!.getItemAt(i).uri }
            } else if (data.data != null) {
                results = arrayOf(data.data!!)
            }
        }
        callback.onReceiveValue(results)
        filePathCallback = null
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            openQrScanner()
        } else {
            Toast.makeText(
                this,
                "QR स्कैन करने के लिए कैमरा अनुमति जरूरी है",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        progressBar = findViewById(R.id.progressBar)
        cafeHeaderText = findViewById(R.id.cafeHeaderText)
        offlineBanner = findViewById(R.id.offlineBanner)

        val btnScanQr = findViewById<Button>(R.id.btnScanQr)
        val btnRecentCafes = findViewById<Button>(R.id.btnRecentCafes)
        val btnReload = findViewById<Button>(R.id.btnReload)
        val btnRetryNetwork = findViewById<Button>(R.id.btnRetryNetwork)

        swipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, android.R.color.holo_blue_dark))
        swipeRefresh.isEnabled = PULL_REFRESH_ALLOWED
        // Critical fix: NEVER trigger pull-to-refresh during image editing or while scrolled down
        swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            isImageEditingMode || !pullRefreshDynamicEnabled || webView.scrollY > 0 || webView.canScrollVertically(-1)
        }
        swipeRefresh.setOnRefreshListener {
            if (isImageEditingMode || !pullRefreshDynamicEnabled) {
                swipeRefresh.isRefreshing = false
                return@setOnRefreshListener
            }
            if (isNetworkAvailable()) {
                offlineBanner.visibility = View.GONE
                webView.reload()
            } else {
                swipeRefresh.isRefreshing = false
                offlineBanner.visibility = View.VISIBLE
            }
        }

        configureWebView()

        btnScanQr.setOnClickListener { requestCameraAndScan() }
        btnRecentCafes.setOnClickListener { showRecentCafesDialog() }
        btnReload.setOnClickListener {
            if (isNetworkAvailable()) {
                offlineBanner.visibility = View.GONE
                webView.reload()
            } else {
                offlineBanner.visibility = View.VISIBLE
            }
        }
        btnRetryNetwork.setOnClickListener {
            if (isNetworkAvailable()) {
                offlineBanner.visibility = View.GONE
                if (webView.url.isNullOrBlank()) {
                    loadCafeUrl(getLastCafeUrl() ?: DEFAULT_CAFE_URL)
                } else {
                    webView.reload()
                }
            } else {
                Toast.makeText(this, "इंटरनेट कनेक्शन उपलब्ध नहीं है", Toast.LENGTH_SHORT).show()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        // Preserve WebView & photo editing state after accidental Activity recreation
        val savedBundle = savedInstanceState?.getBundle(KEY_WEBVIEW_STATE)
        if (savedBundle != null) {
            webView.restoreState(savedBundle)
            return
        }

        // Check if launched via qrprint://<slug> custom scheme
        val deepLinkUrl = intent?.data?.toString()
        if (!deepLinkUrl.isNullOrBlank() && deepLinkUrl.startsWith("qrprint://", ignoreCase = true)) {
            initialDeepLinkHandled = true
            handleVerifiedCafeInput(deepLinkUrl)
            return
        }

        val lastUrl = getLastCafeUrl()
        if (START_WITH_SCANNER && lastUrl == null) {
            requestCameraAndScan()
        } else {
            loadCafeUrl(lastUrl ?: DEFAULT_CAFE_URL)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val deepLink = intent.data?.toString()
        if (!deepLink.isNullOrBlank() && deepLink.startsWith("qrprint://", ignoreCase = true)) {
            handleVerifiedCafeInput(deepLink)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val webBundle = Bundle()
        webView.saveState(webBundle)
        outState.putBundle(KEY_WEBVIEW_STATE, webBundle)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        webView.addJavascriptInterface(QRPrintBridge(), "QRPrintBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url?.toString() ?: return false
                if (targetUrl.startsWith("qrprint://", ignoreCase = true)) {
                    handleVerifiedCafeInput(targetUrl)
                    return true
                }
                if (targetUrl.startsWith("https://") || targetUrl.startsWith("http://localhost") || targetUrl.startsWith("http://127.0.0.1")) {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                    true
                } catch (_: Exception) {
                    true
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                swipeRefresh.isRefreshing = false
                progressBar.visibility = View.GONE
                offlineBanner.visibility = View.GONE
                if (!url.isNullOrBlank()) {
                    cafeHeaderText.text = extractCafeLabel(url)
                    // Auto-disable pull-to-refresh on /photo or /id editing pages
                    val onEditorRoute = url.contains("/photo", ignoreCase = true) || url.contains("/id", ignoreCase = true)
                    if (onEditorRoute) {
                        isImageEditingMode = true
                        runOnUiThread { swipeRefresh.isEnabled = false }
                    } else if (PULL_REFRESH_ALLOWED && pullRefreshDynamicEnabled) {
                        isImageEditingMode = false
                        runOnUiThread { swipeRefresh.isEnabled = true }
                    }
                    injectImageEditorRefreshGuard()
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    swipeRefresh.isRefreshing = false
                    progressBar.visibility = View.GONE
                    offlineBanner.visibility = View.VISIBLE
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (!isImageEditingMode) {
                    progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                    progressBar.progress = newProgress
                } else {
                    progressBar.visibility = View.GONE
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                openNativeFileAndCameraChooser(params)
                return true
            }
        }
    }

    /**
     * Injects a lightweight touch listener that temporarily locks Android SwipeRefreshLayout
     * whenever the user drags on a canvas, cropper, range slider, or image editor surface.
     */
    private fun injectImageEditorRefreshGuard() {
        val guardJs = """
            (function() {
              if (window.__qrpGuardAttached) return;
              window.__qrpGuardAttached = true;
              function isEditorTarget(el) {
                if (!el || !el.closest) return false;
                return Boolean(el.closest('[data-image-editor="true"], .image-editor-lock, canvas, input[type="range"], .crop-area'));
              }
              document.addEventListener('touchstart', function(e) {
                if (isEditorTarget(e.target) && window.QRPrintBridge) {
                  window.QRPrintBridge.setEditingMode(true);
                }
              }, { passive: true, capture: true });
              document.addEventListener('touchend', function() {
                if (window.QRPrintBridge && !document.querySelector('[data-image-editing-active="true"]')) {
                  setTimeout(function() {
                    window.QRPrintBridge.setEditingMode(false);
                  }, 180);
                }
              }, { passive: true, capture: true });
              document.addEventListener('touchcancel', function() {
                if (window.QRPrintBridge && !document.querySelector('[data-image-editing-active="true"]')) {
                  window.QRPrintBridge.setEditingMode(false);
                }
              }, { passive: true, capture: true });
            })();
        """.trimIndent()
        webView.evaluateJavascript(guardJs, null)
    }

    inner class QRPrintBridge {
        @JavascriptInterface
        fun setEditingMode(editing: Boolean) {
            isImageEditingMode = editing
            runOnUiThread {
                if (editing) {
                    swipeRefresh.isRefreshing = false
                    swipeRefresh.isEnabled = false
                } else {
                    swipeRefresh.isEnabled = PULL_REFRESH_ALLOWED && pullRefreshDynamicEnabled
                }
            }
        }

        @JavascriptInterface
        fun setPullToRefreshEnabled(enabled: Boolean) {
            pullRefreshDynamicEnabled = enabled
            runOnUiThread {
                swipeRefresh.isRefreshing = false
                swipeRefresh.isEnabled = PULL_REFRESH_ALLOWED && enabled && !isImageEditingMode
            }
        }

        @JavascriptInterface
        fun saveQrCode(base64Png: String, fileName: String, cafeSlug: String, allowDuplicate: Boolean): String {
            return saveQrPngToGallery(base64Png, fileName, allowDuplicate)
        }

        @JavascriptInterface
        fun getRecentCafes(): String {
            return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_RECENT_CAFES, "[]") ?: "[]"
        }

        @JavascriptInterface
        fun removeRecentCafe(slug: String) {
            removeSavedCafe(slug)
        }
    }

    private fun saveQrPngToGallery(base64Png: String, rawFileName: String, allowDuplicate: Boolean): String {
        return try {
            val safeFileName = rawFileName.replace(Regex("[^a-zA-Z0-9._-]"), "-")
            val cleanBase64 = base64Png.substringAfter("base64,", base64Png)
            val bytes = Base64.decode(cleanBase64, Base64.DEFAULT)
            val resolver = contentResolver
            val folderPath = Environment.DIRECTORY_PICTURES + "/QR Print"

            // Prevent unnecessary duplicates on Android 10+ MediaStore unless user explicitly requests a copy
            if (!allowDuplicate && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
                val selection = "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.RELATIVE_PATH} = ?"
                val args = arrayOf(safeFileName, "$folderPath/")
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    args,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        runOnUiThread {
                            Toast.makeText(this, "यह QR पहले से Pictures/QR Print में सेव है", Toast.LENGTH_SHORT).show()
                        }
                        return "duplicate"
                    }
                }
            }

            val finalName = if (allowDuplicate) {
                val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
                safeFileName.removeSuffix(".png") + "-$stamp.png"
            } else {
                safeFileName
            }

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, finalName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, folderPath)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return "error:Gallery URI creation failed"

            resolver.openOutputStream(uri)?.use { stream ->
                stream.write(bytes)
                stream.flush()
            } ?: return "error:Failed to open output stream"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }

            runOnUiThread {
                Toast.makeText(this, "QR सेव हुआ: Pictures/QR Print/$finalName", Toast.LENGTH_LONG).show()
            }
            "Pictures/QR Print/$finalName"
        } catch (e: Exception) {
            "error:${e.message ?: "Save failed"}"
        }
    }

    private fun handleVerifiedCafeInput(rawInput: String) {
        val verifiedUrl = verifyAndResolveCafeUrl(rawInput)
        if (verifiedUrl == null) {
            Toast.makeText(
                this,
                "अमान्य QR कोड — कृपया केवल verified QR Print कैफे कोड स्कैन करें",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        saveRecentCafe(verifiedUrl)
        loadCafeUrl(verifiedUrl)
    }

    private fun verifyAndResolveCafeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val allowedHost = Uri.parse(BASE_URL).host?.lowercase(Locale.US) ?: "qr-print-ochre.vercel.app"

        // Case 1: qrprint://<slug>
        if (trimmed.startsWith("qrprint://", ignoreCase = true)) {
            val rest = trimmed.substringAfter("://").substringBefore("?").substringBefore("#").trim('/')
            val slug = rest.removePrefix("c/").removePrefix("cafe/").substringBefore("/")
            if (!SLUG_REGEX.matches(slug)) return null
            return "$BASE_URL/c/$slug"
        }

        // Case 2: Full HTTPS URL on trusted QR Print host
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase(Locale.US) ?: return null
            val isLocal = host == "localhost" || host == "127.0.0.1"
            if (uri.scheme?.lowercase(Locale.US) != "https" && !isLocal) return null
            if (host != allowedHost) return null
            val path = uri.path ?: return null
            val match = Regex("^/c/([^/?#]+)").find(path) ?: return null
            val slug = match.groupValues[1]
            if (!SLUG_REGEX.matches(slug)) return null
            return "$BASE_URL/c/$slug"
        }

        // Case 3: Relative /c/<slug> or plain slug
        val slug = trimmed.removePrefix("/").removePrefix("c/").substringBefore("/").substringBefore("?")
        if (!SLUG_REGEX.matches(slug)) return null
        return "$BASE_URL/c/$slug"
    }

    private fun saveRecentCafe(verifiedUrl: String) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val slug = Regex("/c/([^/?#]+)").find(verifiedUrl)?.groupValues?.getOrNull(1) ?: return
        val name = extractCafeLabel(verifiedUrl)
        val arr = JSONArray(prefs.getString(KEY_RECENT_CAFES, "[]") ?: "[]")
        val next = JSONArray()

        val entry = JSONObject().apply {
            put("slug", slug)
            put("name", name)
            put("fullUrl", verifiedUrl)
            put("lastVisited", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date()))
        }
        next.put(entry)

        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("slug") != slug && next.length() < MAX_RECENT_CAFES) {
                next.put(item)
            }
        }
        prefs.edit()
            .putString(KEY_RECENT_CAFES, next.toString())
            .putString(KEY_LAST_CAFE_URL, verifiedUrl)
            .apply()
    }

    private fun removeSavedCafe(slug: String) {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RECENT_CAFES, "[]") ?: "[]")
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("slug") != slug) {
                next.put(item)
            }
        }
        prefs.edit().putString(KEY_RECENT_CAFES, next.toString()).apply()
    }

    private fun getRecentCafesList(): List<JSONObject> {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray(prefs.getString(KEY_RECENT_CAFES, "[]") ?: "[]")
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun showRecentCafesDialog() {
        val list = getRecentCafesList()
        if (list.isEmpty()) {
            Toast.makeText(this, "अभी कोई Recent Cafe सेव नहीं है। QR स्कैन करें।", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { "${it.optString("name")} (${it.optString("slug")})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Recent Cafes")
            .setItems(labels) { _, which ->
                val url = list[which].optString("fullUrl")
                handleVerifiedCafeInput(url)
            }
            .setNeutralButton("बंद करें", null)
            .show()
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun openNativeFileAndCameraChooser(params: WebChromeClient.FileChooserParams?) {
        val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            val acceptTypes = params?.acceptTypes?.filter { it.isNotBlank() }?.toTypedArray()
            if (!acceptTypes.isNullOrEmpty()) {
                putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes)
            }
            if (params?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }

        val cameraIntent = createCameraCaptureIntent()
        val chooser = Intent(Intent.ACTION_CHOOSER).apply {
            putExtra(Intent.EXTRA_INTENT, contentIntent)
            putExtra(Intent.EXTRA_TITLE, "फाइल या फोटो चुनें")
            if (cameraIntent != null) {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
            }
        }
        fileChooserLauncher.launch(chooser)
    }

    private fun createCameraCaptureIntent(): Intent? {
        return try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val storageDir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
            val imageFile = File.createTempFile("QRPRINT_${timestamp}_", ".jpg", storageDir)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", imageFile)
            cameraPhotoUri = uri
            Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun requestCameraAndScan() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            openQrScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun openQrScanner() {
        val intent = Intent(this, QrScannerActivity::class.java)
        qrScanLauncher.launch(intent)
    }

    private fun extractCafeLabel(url: String): String {
        val regex = Regex("/c/([^/?#]+)")
        val slug = regex.find(url)?.groupValues?.getOrNull(1) ?: return "QR Print"
        return slug.replace(Regex("-[a-z0-9]{4}$"), "").replace("-", " ").uppercase()
    }

    private fun getLastCafeUrl(): String? {
        return getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CAFE_URL, null)
    }

    private fun loadCafeUrl(url: String) {
        if (!isNetworkAvailable()) {
            offlineBanner.visibility = View.VISIBLE
            return
        }
        offlineBanner.visibility = View.GONE
        cafeHeaderText.text = extractCafeLabel(url)
        webView.loadUrl(url)
    }
}
