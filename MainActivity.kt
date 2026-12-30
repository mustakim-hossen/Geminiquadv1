package com.mustakim.geminiquad

import android.Manifest.permission.*
import android.app.DownloadManager
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Base64
import android.webkit.*
import android.widget.Toast
import androidx.activity.*
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.core.content.FileProvider
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File

class MainActivity : ComponentActivity(), WebHost {
    private lateinit var pool: WebViewPoolManager
    private var mainId = 0
    private var blocked by mutableStateOf<Int?>(null)

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraFile: File? = null
    private var afterPermission: (() -> Unit)? = null

    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        var uris: List<Uri> = emptyList()
        if (r.resultCode == RESULT_OK) {
            val clip = r.data?.clipData
            uris = if (clip != null) List(clip.itemCount) { clip.getItemAt(it).uri }
                else listOfNotNull(r.data?.data)
            val photo = cameraFile
            if (uris.isEmpty() && photo != null && photo.length() > 0) uris = listOf(fileUri(photo))
        }
        fileCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        fileCallback = null
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val next = afterPermission
        afterPermission = null
        next?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            setContent { UpdateDialog() }
            return
        }
        pool = WebViewPoolManager(this, this)
        pool.deletePendingProfiles()
        onBackPressedDispatcher.addCallback(this) {
            val web = pool.views[mainId]
            if (web?.canGoBack() == true) web.goBack() else finish()
        }
        val prefs = BoxPreferences(applicationContext)
        setContent {
            MaterialTheme(darkColorScheme(background = Color.Black)) {
                val settings by prefs.settings.collectAsState(null)
                settings?.let {
                    mainId = it.order[0]
                    MainScreen(it, prefs, pool, blocked) { blocked = null }
                }
            }
        }
    }

    @Composable
    private fun UpdateDialog() = AlertDialog(
        onDismissRequest = { finish() },
        title = { Text("Update needed") },
        text = { Text("Update Android System WebView from the Play Store, then reopen this app.") },
        confirmButton = {
            TextButton(onClick = {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("market://details?id=com.google.android.webview")))
                }
                finish()
            }) { Text("Open Play Store") }
        }
    )

    override fun onPause() { if (::pool.isInitialized) pool.flush(); super.onPause() }
    override fun onDestroy() {
        if (::pool.isInitialized) { pool.flush(); pool.destroyAll() }
        super.onDestroy()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PERMISSION_GRANTED
    private fun withPermissions(vararg p: String, block: () -> Unit) {
        val missing = p.filterNot(::granted)
        if (missing.isEmpty() || afterPermission != null) block()
        else { afterPermission = block; permissions.launch(missing.toTypedArray()) }
    }
    private fun fileUri(f: File) = FileProvider.getUriForFile(this, "$packageName.files", f)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun chooseFiles(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        val multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        withPermissions(CAMERA) {
            val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            val chooser = Intent.createChooser(pick, "Choose files")
            cameraFile = null
            if (granted(CAMERA)) {
                val photo = File(cacheDir, "photo_${System.currentTimeMillis()}.jpg")
                cameraFile = photo
                val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, fileUri(photo))
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                camera.clipData = ClipData.newRawUri("", fileUri(photo))
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
            }
            runCatching { picker.launch(chooser) }
                .onFailure { fileCallback?.onReceiveValue(null); fileCallback = null }
        }
        return true
    }

    override fun requestWebPermission(request: PermissionRequest) {
        val hostName = request.origin.host.orEmpty()
        val trusted = request.origin.scheme == "https" &&
            (hostName == "google.com" || hostName.endsWith(".google.com"))
        val wanted = mapOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE to RECORD_AUDIO,
            PermissionRequest.RESOURCE_VIDEO_CAPTURE to CAMERA).filterKeys { it in request.resources }
        if (!trusted || wanted.isEmpty() || afterPermission != null) { request.deny(); return }
        withPermissions(*wanted.values.toTypedArray()) {
            val ok = wanted.filterValues(::granted).keys.toTypedArray()
            if (ok.isEmpty()) request.deny() else request.grant(ok)
        }
    }

    override fun download(profile: String, url: String, userAgent: String, disposition: String?, mime: String?) {
        if (Build.VERSION.SDK_INT < 29 && !granted(WRITE_EXTERNAL_STORAGE)) {
            withPermissions(WRITE_EXTERNAL_STORAGE) {
                if (granted(WRITE_EXTERNAL_STORAGE)) download(profile, url, userAgent, disposition, mime)
                else toast("Storage permission denied")
            }
            return
        }
        runCatching {
            when {
                url.startsWith("data:") -> saveData(url)
                url.startsWith("blob:") -> saveBlob(profile, url)
                else -> {
                    val name = URLUtil.guessFileName(url, disposition, mime)
                    val request = DownloadManager.Request(Uri.parse(url))
                        .addRequestHeader("User-Agent", userAgent)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                    ProfileStore.getInstance().getProfile(profile)?.cookieManager?.getCookie(url)
                        ?.let { request.addRequestHeader("Cookie", it) }
                    getSystemService(DownloadManager::class.java).enqueue(request)
                    toast("Downloading $name")
                }
            }
        }.onFailure { toast("Download failed") }
    }

    private fun saveBlob(profile: String, url: String) {
        val web = pool.views.filterNotNull()
            .firstOrNull { WebViewCompat.getProfile(it).name == profile } ?: return toast("Download failed")
        val quoted = org.json.JSONObject.quote(url)
        web.evaluateJavascript("window.__gq='';fetch($quoted).then(r=>r.blob()).then(b=>{" +
            "const f=new FileReader();f.onload=()=>window.__gq=f.result;f.readAsDataURL(b)})" +
            ".catch(()=>window.__gq='error')", null)
        fun poll(tries: Int) {
            web.postDelayed({
                web.evaluateJavascript("window.__gq") { raw ->
                    val v = raw.trim('"').replace("\\/", "/")
                    when {
                        v.startsWith("data:") -> runCatching { saveData(v) }.onFailure { toast("Download failed") }
                        v == "" && tries > 0 -> poll(tries - 1)
                        else -> toast("Download failed")
                    }
                }
            }, 500)
        }
        poll(40)
    }

    private fun saveData(url: String) {
        val head = url.substringBefore(',')
        val body = url.substringAfter(',')
        val bytes = if (";base64" in head) Base64.decode(body, Base64.DEFAULT)
            else Uri.decode(body).toByteArray()
        val type = head.removePrefix("data:").substringBefore(';').ifEmpty { "application/octet-stream" }
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "bin"
        val name = "gemini_${System.currentTimeMillis()}.$ext"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, type)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        } else {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), name)
                .writeBytes(bytes)
        }
        toast("Saved $name")
    }

    override fun loginBlocked(boxId: Int) { blocked = boxId }
}
