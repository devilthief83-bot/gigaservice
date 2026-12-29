package com.gigaservice.calc

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * GIGASERVICE 통신 5사 인터넷·TV 요금제 계산기 Android 메인 액티비티
 *
 * 주요 지원 기능:
 * - 모든 스마트폰·폴더블·태블릿 가변 해상도 및 가로/세로·분할화면 자동 대응
 * - 노치/펀치홀/시스템 내비게이션 바 안전영역(Safe Area) 패딩 자동 적용
 * - WebView 내부 CSV 설정 업로드(<input type="file">) 및 CSV 설정 다운로드(SAF) 네이티브 연동
 * - 전화상담(1800-7850) 다이얼러 및 견적 공유(카카오톡·문자)/클립보드 복사 연동
 */
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var lastBackPressedTime = 0L

    // WebView 파일 업로드(<input type="file">) 콜백
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    // CSV 파일 저장 시 임시 보관할 본문 텍스트
    private var pendingCsvContent: String? = null

    // Android 파일 선택기 (설정 업로드용)
    private lateinit var fileChooserLauncher: ActivityResultLauncher<Intent>

    // Android 문서 저장기 (설정 다운로드용 - 별도 저장소 권한 불필요)
    private lateinit var createDocumentLauncher: ActivityResultLauncher<Intent>

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        registerActivityResultLaunchers()

        // 루트 컨테이너 및 전체 화면 WebView 구성
        val container = FrameLayout(this)
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        container.addView(webView)
        setContentView(container)

        // 노치·펀치홀·상단 상태바·하단 제스처바 안전영역 자동 대응 (스마트폰/태블릿 가로·세로 모두 지원)
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safeInsets = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(
                safeInsets.left,
                safeInsets.top,
                safeInsets.right,
                safeInsets.bottom
            )
            insets
        }

        configureWebView()
        setupBackNavigation()

        // 앱 번들 내 최신 HTML 로드 (오프라인 완벽 지원)
        webView.loadUrl("file:///android_asset/index.html")
    }

    /**
     * CSV 설정 업로드 / 다운로드용 ActivityResultLauncher 등록
     */
    private fun registerActivityResultLaunchers() {
        fileChooserLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val callback = filePathCallback
            filePathCallback = null
            if (callback == null) return@registerForActivityResult

            if (result.resultCode == RESULT_OK) {
                val data = result.data
                val uris = when {
                    data?.data != null -> arrayOf(data.data!!)
                    data?.clipData != null -> {
                        val clip = data.clipData!!
                        Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
                    }
                    else -> null
                }
                callback.onReceiveValue(uris)
            } else {
                callback.onReceiveValue(null)
            }
        }

        createDocumentLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val content = pendingCsvContent
            pendingCsvContent = null

            if (result.resultCode == RESULT_OK && content != null) {
                val uri = result.data?.data ?: return@registerForActivityResult
                try {
                    // 엑셀 한글 깨짐 방지를 위해 UTF-8 BOM 포함 저장
                    val bytes = ("\uFEFF$content").toByteArray(Charsets.UTF_8)
                    contentResolver.openOutputStream(uri)?.use { outputStream ->
                        outputStream.write(bytes)
                        outputStream.flush()
                    }
                    Toast.makeText(
                        this,
                        "요금표 설정(CSV) 파일이 저장되었습니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                } catch (e: Exception) {
                    Toast.makeText(
                        this,
                        "파일 저장 중 오류가 발생했습니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    /**
     * 가변 해상도·로컬 저장소(설정 유지)·파일 업로드/다운로드용 WebView 설정
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true // 업로드한 커스텀 요금 설정 영구 보관(localStorage)
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        webView.addJavascriptInterface(AndroidBridge(this), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("tel:")) {
                    openDialer(url.removePrefix("tel:"))
                    return true
                }
                return false
            }
        }

        // <input type="file"> 클릭 시 안드로이드 파일 선택기 연결 (CSV 설정 업로드 지원)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                return try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(
                            Intent.EXTRA_MIME_TYPES,
                            arrayOf(
                                "text/csv",
                                "text/comma-separated-values",
                                "application/vnd.ms-excel",
                                "text/plain"
                            )
                        )
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = null
                    Toast.makeText(
                        this@MainActivity,
                        "파일 선택기를 열 수 없습니다.",
                        Toast.LENGTH_SHORT
                    ).show()
                    false
                }
            }
        }
    }

    /**
     * 뒤로가기 2회 터치 앱 종료 처리
     */
    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressedTime < 2000L) {
                        finish()
                    } else {
                        lastBackPressedTime = now
                        Toast.makeText(
                            this@MainActivity,
                            "뒤로가기를 한 번 더 누르면 앱이 종료됩니다.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        })
    }

    private fun openDialer(phoneNumber: String) {
        try {
            val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phoneNumber"))
            startActivity(dialIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "전화 앱을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * HTML/JS ↔ Android 네이티브 브릿지
     */
    inner class AndroidBridge(private val context: Context) {

        @JavascriptInterface
        fun copyText(text: String) {
            runOnUiThread {
                try {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("기가서비스 견적", text))
                    Toast.makeText(context, "견적이 클립보드에 복사되었습니다.", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(context, "복사에 실패했습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareText(text: String) {
            runOnUiThread {
                try {
                    // 클립보드에도 함께 복사한 뒤 안드로이드 기본 공유창 실행
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("기가서비스 견적", text))

                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "GIGASERVICE 인터넷 요금제 견적")
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    val chooser = Intent.createChooser(intent, "카카오톡 또는 문자로 견적 공유")
                    context.startActivity(chooser)
                } catch (e: Exception) {
                    Toast.makeText(context, "견적 공유 창을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun dialPhone(phoneNumber: String) {
            runOnUiThread {
                openDialer(phoneNumber)
            }
        }

        @JavascriptInterface
        fun saveCsvFile(filename: String, csvContent: String) {
            runOnUiThread {
                try {
                    pendingCsvContent = csvContent
                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/csv"
                        putExtra(Intent.EXTRA_TITLE, filename)
                    }
                    createDocumentLauncher.launch(intent)
                } catch (e: Exception) {
                    pendingCsvContent = null
                    Toast.makeText(context, "파일 저장 창을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
