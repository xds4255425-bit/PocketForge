package dev.pocketforge.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.SafeBrowsingResponse
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.drawerlayout.widget.DrawerLayout
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import kotlin.jvm.Volatile
import kotlin.math.abs

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var progress: ProgressBar
    private lateinit var errorText: TextView
    private lateinit var prefs: SharedPreferences
    private lateinit var drawerLayout: DrawerLayout
    private lateinit var sidebarAdapter: ArrayAdapter<String>
    private val sidebarUrls = mutableListOf<String>()
    private val sidebarTitles = mutableListOf<String>()
    // 联系售后的默认链接（QQ 售后群），总后台没配好时用这个
    private val serviceFallbackUrl = "https://qun.qq.com/universal-share/share?ac=1&authKey=dmzzxWSbm%2Bu%2FoGHJin%2FxqHhJgz296d%2BLCSyJjVaj3o9H7VcXLirx4Etre%2FP28ww7&busi_data=eyJncm91cENvZGUiOiI1NzAzOTg0MjkiLCJ0b2tlbiI6Ik00enEzQmx2bHNxYXZrWUhDanRsNWFLUFFUZzF3L1d6Q3FOZzZLY0lPcTdETG5DS0hTL2JBMVpKTTJYVGx2OXAiLCJ1aW4iOiIzNDEyNTA2NjAifQ%3D%3D&data=cuw6p4mH3HQCrV4hPIvllzK2GIMRiQzRNylsWmKGv7YNVxpgpWj5ioTmT0Qxrr89mAmSNCDZlnj7hgl7CHNXnA&svctype=4&tempid=h5_group_info"
    // 联系售后的跳转链接，单独从远程配置 serviceUrl 读取，不再依赖侧边栏的“QQ售后群”
    private var serviceUrl: String = serviceFallbackUrl
    // 悬浮按钮组的颜色，单独从远程配置 dockColor 读取，总后台 7 种深色里选
    private var dockColorHex: String = "#333333"
    private val dockButtons = mutableListOf<Button>()
    // 总后台改完要实时更新：应用在前台时每 3 秒重新拉一次配置，
    // 颜色、侧边栏、售后链接变了就马上换，不用重启、不用切出去再回来。
    // 没改动时接口返回 304，不占接口次数，所以 3 秒一拉也没问题；
    // 上一次还没拉完就跳过这一轮，避免请求堆起来。
    @Volatile
    private var fetchingConfig = false
    private val configPollHandler = Handler(Looper.getMainLooper())
    private val configPollRunnable = object : Runnable {
        override fun run() {
            fetchRemoteConfig(reloadStart = false)
            configPollHandler.postDelayed(this, 3000)
        }
    }
    private var uploadCallback: ValueCallback<Array<Uri>>? = null
    private val fileChooserRequestCode = 1001
    private var downRawX = 0f
    private var downRawY = 0f
    private var downLeft = 0
    private var downTop = 0
    private var buttonMoved = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        prefs = getSharedPreferences("pocketforge", Context.MODE_PRIVATE)

        drawerLayout = DrawerLayout(this)
        val contentRoot = FrameLayout(this)
        webView = WebView(this)
        // 不用下拉刷新，只用“↻ 刷新”按钮，避免下拉手势抢网页滚动
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        errorText = TextView(this).apply {
            text = "网页暂时无法打开，请检查网络后重试"
            textSize = 16f
            setTextColor(Color.DKGRAY)
            setPadding(32, 32, 32, 32)
            visibility = View.GONE
        }
        contentRoot.addView(webView, FrameLayout.LayoutParams(-1, -1))
        contentRoot.addView(progress, FrameLayout.LayoutParams(-1, 8))
        contentRoot.addView(errorText, FrameLayout.LayoutParams(-1, -2))
        // 悬浮按钮组：菜单、刷新、下载列表、联系售后竖着排成一列，可整体拖动
        // 侧边栏也可从屏幕左边缘向右滑打开
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val menuButton = Button(this).apply {
            text = "☰ 菜单"
            textSize = 13f
            minWidth = 0
            setOnClickListener { drawerLayout.openDrawer(Gravity.START) }
        }
        val refreshButton = Button(this).apply {
            text = "↻ 刷新"
            textSize = 13f
            minWidth = 0
            setOnClickListener { webView.reload() }
        }
        val downloadsButton = Button(this).apply {
            text = "下载列表"
            textSize = 13f
            minWidth = 0
            setOnClickListener {
                startActivity(Intent(this@MainActivity, DownloadsActivity::class.java))
            }
        }
        val serviceButton = Button(this).apply {
            text = "联系售后"
            textSize = 13f
            minWidth = 0
            setOnClickListener {
                // 打开总后台单独设置的联系售后链接，改完保存、重启应用就生效
                webView.loadUrl(serviceUrl)
                drawerLayout.closeDrawer(Gravity.START)
            }
        }
        dock.addView(menuButton)
        dock.addView(refreshButton)
        dock.addView(downloadsButton)
        dock.addView(serviceButton)
        // 竖着排时 4 个按钮一样宽，都撑满整列
        dockButtons.addAll(listOf(menuButton, refreshButton, downloadsButton, serviceButton))
        dockButtons.forEach {
            it.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        applyDockColor(dockColorHex)
        val buttonParams = FrameLayout.LayoutParams(-2, -2).apply {
            if (prefs.contains("dl_btn_x") && prefs.contains("dl_btn_y")) {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = prefs.getInt("dl_btn_x", 0)
                topMargin = prefs.getInt("dl_btn_y", 0)
            } else {
                gravity = Gravity.BOTTOM or Gravity.END
                setMargins(0, 0, 24, 24)
            }
        }
        // 整体拖动：手指按在哪个按钮上，触摸都会先到那个按钮，按钮会把事件吃掉、
        // 光给整行加监听拖不动。所以把同一个拖动监听同时挂到整行和 4 个按钮上，
        // 按下超过 12px 就是拖动整行，没动就是点按那个按钮。
        val dockDragListener = View.OnTouchListener { touchedView, event ->
            val params = dock.layoutParams as FrameLayout.LayoutParams
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (params.gravity != (Gravity.TOP or Gravity.START)) {
                        params.gravity = Gravity.TOP or Gravity.START
                        params.leftMargin = dock.x.toInt()
                        params.topMargin = dock.y.toInt()
                        dock.layoutParams = params
                    }
                    downRawX = event.rawX
                    downRawY = event.rawY
                    downLeft = params.leftMargin
                    downTop = params.topMargin
                    buttonMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > 12 || abs(dy) > 12) buttonMoved = true
                    if (buttonMoved) {
                        params.gravity = Gravity.TOP or Gravity.START
                        val maxX = (contentRoot.width - dock.width).coerceAtLeast(0)
                        val maxY = (contentRoot.height - dock.height).coerceAtLeast(0)
                        params.leftMargin = (downLeft + dx.toInt()).coerceIn(0, maxX)
                        params.topMargin = (downTop + dy.toInt()).coerceIn(0, maxY)
                        dock.layoutParams = params
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (buttonMoved) {
                        prefs.edit()
                            .putInt("dl_btn_x", params.leftMargin)
                            .putInt("dl_btn_y", params.topMargin)
                            .apply()
                    } else if (touchedView is Button) {
                        // 没拖动就是点按：触发被按的那个按钮
                        touchedView.performClick()
                    } else if (touchedView is LinearLayout) {
                        // 按在整行空白处：找到被点的那个按钮，触发它
                        for (i in 0 until touchedView.childCount) {
                            val child = touchedView.getChildAt(i)
                            if (event.x >= child.x && event.x < child.x + child.width &&
                                event.y >= child.y && event.y < child.y + child.height
                            ) {
                                child.performClick()
                                break
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        dock.setOnTouchListener(dockDragListener)
        menuButton.setOnTouchListener(dockDragListener)
        refreshButton.setOnTouchListener(dockDragListener)
        downloadsButton.setOnTouchListener(dockDragListener)
        serviceButton.setOnTouchListener(dockDragListener)
        contentRoot.addView(dock, buttonParams)

        // 侧边栏：标题 + 跳转链接列表，内容来自总后台的远程配置
        val sidebarList = ListView(this).apply {
            setBackgroundColor(Color.WHITE)
        }
        val sidebarHeader = TextView(this).apply {
            text = "菜单"
            textSize = 18f
            setPadding(32, 32, 32, 16)
        }
        sidebarList.addHeaderView(sidebarHeader)
        sidebarAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf<String>())
        sidebarList.adapter = sidebarAdapter
        sidebarList.setOnItemClickListener { _, _, position, _ ->
            val index = position - 1 // 减掉 header 占的一位
            if (index >= 0 && index < sidebarUrls.size) {
                webView.loadUrl(sidebarUrls[index])
                drawerLayout.closeDrawer(Gravity.START)
            }
        }
        val drawerWidth = (300 * resources.displayMetrics.density).toInt()
        drawerLayout.addView(contentRoot, DrawerLayout.LayoutParams(-1, -1))
        drawerLayout.addView(sidebarList, DrawerLayout.LayoutParams(drawerWidth, -1).apply {
            gravity = Gravity.START
        })
        setContentView(drawerLayout)
        applySidebar(listOf("首页" to GeneratedConfig.START_URL))

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                return if (uri.scheme == "https" || uri.scheme == "http") {
                    false
                } else {
                    openExternal(uri)
                    true
                }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                errorText.visibility = View.GONE
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    progress.visibility = View.GONE
                    errorText.visibility = View.VISIBLE
                }
            }

            override fun onSafeBrowsingHit(
                view: WebView,
                request: WebResourceRequest,
                threatType: Int,
                callback: SafeBrowsingResponse
            ) {
                callback.backToSafety(true)
                Toast.makeText(this@MainActivity, "已拦截可能存在风险的网页", Toast.LENGTH_LONG).show()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            @Suppress("DEPRECATION")
            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                uploadCallback?.onReceiveValue(null)
                uploadCallback = filePathCallback
                try {
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        val acceptTypes = fileChooserParams.acceptTypes
                        type = if (acceptTypes.isNotEmpty() && acceptTypes[0].isNotEmpty()) acceptTypes[0] else "*/*"
                        if (acceptTypes.size > 1) {
                            putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes)
                        }
                        if (fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                    }
                    startActivityForResult(Intent.createChooser(intent, "选择文件"), fileChooserRequestCode)
                } catch (_: ActivityNotFoundException) {
                    uploadCallback = null
                    filePathCallback.onReceiveValue(null)
                    Toast.makeText(this@MainActivity, "没有可用的文件选择器", Toast.LENGTH_SHORT).show()
                    return false
                }
                return true
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            // 先在后台问一遍链接真正的文件名，问到了再开始下，
            // 这样列表里显示的就是链接本身的文件名，不再是哈希.bin
            val pageTitle = webView.title?.trim().orEmpty()
            val cookie = try { CookieManager.getInstance().getCookie(url) ?: "" } catch (_: Exception) { "" }
            Toast.makeText(this, "正在确认文件名…", Toast.LENGTH_SHORT).show()
            Thread {
                val fileName = resolveDownloadFileName(url, contentDisposition, mimeType, pageTitle, cookie, userAgent)
                try {
                    val request = DownloadManager.Request(Uri.parse(url))
                    request.setMimeType(mimeType)
                    if (cookie.isNotEmpty()) request.addRequestHeader("Cookie", cookie)
                    request.addRequestHeader("User-Agent", userAgent)
                    request.setTitle(fileName)
                    request.setDescription("正在下载…")
                    request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(request)
                    runOnUiThread { Toast.makeText(this, "已开始下载 $fileName，点“下载列表”查看", Toast.LENGTH_LONG).show() }
                } catch (_: Exception) {
                    runOnUiThread { Toast.makeText(this, "下载失败", Toast.LENGTH_SHORT).show() }
                }
            }.start()
        }

        // 每次启动都重新加载首页：重启自动刷新，不恢复旧页面
        webView.loadUrl(GeneratedConfig.START_URL)
        // 再去总后台拉远程配置：有更新就换目标网址和侧边栏，拉不到就保持默认
        fetchRemoteConfig()
    }

    // 下载前先问链接真正的文件名：QQ 群文件链接本身不带文件名，
    // 先跟跳转走（最多 5 次），看返回头里的 Content-Disposition，
    // 再看最终地址最后一段，最后才用页面标题兜底。问不到就按原来的办法猜。
    private fun resolveDownloadFileName(
        url: String, contentDisposition: String?, mimeType: String?,
        pageTitle: String, cookie: String, userAgent: String
    ): String {
        try {
            var current = url
            var hops = 0
            while (hops < 5) {
                hops++
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "HEAD"
                    setRequestProperty("User-Agent", userAgent)
                    if (cookie.isNotEmpty()) setRequestProperty("Cookie", cookie)
                    connectTimeout = 5000
                    readTimeout = 5000
                }
                val code = try { conn.responseCode } catch (_: Exception) { -1 }
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrEmpty()) break
                    current = URL(URL(current), loc).toString()
                    continue
                }
                var disp = conn.getHeaderField("Content-Disposition")
                if (disp == null && (code == 405 || code == 403)) {
                    // 有些服务器不让 HEAD，改用只取 1 个字节的 GET 再问一次文件名
                    conn.disconnect()
                    disp = getDispositionWithRange(current, cookie, userAgent)
                } else {
                    conn.disconnect()
                }
                fileNameFromDisposition(disp)?.let { return it }
                fileNameFromUrl(current)?.let { return it }
                break
            }
            fileNameFromUrl(current)?.let { return it }
        } catch (_: Exception) {
            // 问不到就走兜底
        }
        return fallbackFileName(url, contentDisposition, mimeType, pageTitle)
    }

    // 只取 1 个字节的 GET：不真的下载，只为读返回头里的文件名
    private fun getDispositionWithRange(url: String, cookie: String, userAgent: String): String? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent)
                if (cookie.isNotEmpty()) setRequestProperty("Cookie", cookie)
                setRequestProperty("Range", "bytes=0-0")
                connectTimeout = 5000
                readTimeout = 5000
            }
            val disp = conn.getHeaderField("Content-Disposition")
            conn.disconnect()
            disp
        } catch (_: Exception) { null }
    }

    private fun fallbackFileName(url: String, contentDisposition: String?, mimeType: String?, pageTitle: String): String {
        var fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
        // 还是只能猜出 .bin 时，用当前页面标题当文件名（群文件详情页的标题就是文件名，如 1096.apk）
        if (fileName.endsWith(".bin", ignoreCase = true)) {
            val title = pageTitle.substringBefore(" (").substringBefore(" （")
            if (title.matches(Regex("^[^\\\\/:*?\"<>|]{1,100}\\.[A-Za-z0-9]{2,5}$"))) {
                fileName = title
            } else if (mimeType?.startsWith("video/") == true) {
                // 视频链接：标题本身就是视频名时，直接补 .mp4（比如标题是“聚会视频”就存成“聚会视频.mp4”）
                val cleanTitle = title.trim()
                if (cleanTitle.isNotEmpty() && cleanTitle.length <= 100 &&
                    !cleanTitle.contains(Regex("[\\\\/:*?\"<>|]"))) {
                    fileName = "$cleanTitle.mp4"
                }
            }
        }
        return fileName
    }

    private fun fileNameFromDisposition(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        // filename*=UTF-8''xxx 优先（RFC 5987，中文文件名常用这种）
        val star = Regex("filename\\*\\s*=\\s*(?:UTF-8''|[^']*'')([^;]+)").find(disposition)
            ?.groupValues?.getOrNull(1)?.trim()?.trim('"')
        if (!star.isNullOrEmpty()) {
            return try { URLDecoder.decode(star, "UTF-8") } catch (_: Exception) { star }
        }
        val plain = Regex("filename\\s*=\\s*\"?([^\";]+)\"?").find(disposition)
            ?.groupValues?.getOrNull(1)?.trim()
        if (!plain.isNullOrEmpty() && plain.matches(Regex("^[^\\\\/:*?\"<>|]{1,100}\\.[A-Za-z0-9]{2,5}$"))) return plain
        return null
    }

    private fun fileNameFromUrl(finalUrl: String): String? {
        return try {
            val last = URL(finalUrl).path.substringAfterLast('/').substringBefore('?')
            val decoded = URLDecoder.decode(last, "UTF-8")
            if (decoded.matches(Regex("^[^\\\\/:*?\"<>|]{1,100}\\.[A-Za-z0-9]{2,5}$"))) decoded else null
        } catch (_: Exception) { null }
    }

    // 上次拿到配置时的 ETag：下次带上它，没改就返回 304，不占接口次数
    private var lastConfigETag: String? = null

    // 从总后台拉取配置：configs/<包名>.json，里面是目标网址和侧边栏链接
    // reloadStart=true 只在刚启动时用：目标网址变了才重新加载页面；
    // 回到应用时用 false：只换颜色、侧边栏和售后链接，不打断正在看的页面
    private fun fetchRemoteConfig(reloadStart: Boolean = true) {
        // 上一轮还没拉完就跳过，避免请求堆起来
        if (fetchingConfig) return
        fetchingConfig = true
        Thread {
            var startUrl = GeneratedConfig.START_URL
            var items: List<Pair<String, String>>? = null
            var remoteService: String? = null
            var remoteDockColor: String? = null
            var json: JSONObject? = null
            var unchanged = false
            // 先走 GitHub 接口拿配置：保存后立刻就能拿到最新内容，不会被网上 5 分钟的文件缓存拖住。
            // 带上次的 ETag，没改动就返回 304（不占接口次数），改了才返回新内容。
            try {
                val parts = GeneratedConfig.CONFIG_URL
                    .removePrefix("https://raw.githubusercontent.com/").split("/")
                if (parts.size >= 4) {
                    val apiUrl = "https://api.github.com/repos/" + parts[0] + "/" + parts[1] +
                        "/contents/" + parts.drop(3).joinToString("/")
                    val apiConn = URL(apiUrl).openConnection() as HttpURLConnection
                    apiConn.setRequestProperty("User-Agent", "PocketForge")
                    apiConn.setRequestProperty("Accept", "application/vnd.github+json")
                    lastConfigETag?.let { apiConn.setRequestProperty("If-None-Match", it) }
                    apiConn.connectTimeout = 5000
                    apiConn.readTimeout = 5000
                    if (apiConn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED) {
                        unchanged = true
                    } else if (apiConn.responseCode == HttpURLConnection.HTTP_OK) {
                        val apiJson = JSONObject(apiConn.inputStream.bufferedReader().readText())
                        val b64 = apiJson.optString("content", "").replace(Regex("\\s"), "")
                        if (b64.isNotEmpty()) {
                            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                            json = JSONObject(String(bytes, Charsets.UTF_8))
                            apiConn.getHeaderField("ETag")?.let { lastConfigETag = it }
                        }
                    }
                    apiConn.disconnect()
                }
            } catch (_: Exception) {
                // 接口拿不到就走下面的文件地址兜底
            }
            // 接口没拿到、也没说“没改动”，再走原来的文件地址兜底
            if (json == null && !unchanged) {
                try {
                    // 配置地址加时间戳，绕过网上 5 分钟的文件缓存，每次都拿最新配置
                    val configUrl = GeneratedConfig.CONFIG_URL + "?t=" + System.currentTimeMillis()
                    val conn = URL(configUrl).openConnection() as HttpURLConnection
                    conn.setRequestProperty("Cache-Control", "no-cache")
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                        json = JSONObject(conn.inputStream.bufferedReader().readText())
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                    // 拉取失败：保持打包时的默认配置
                }
            }
            if (unchanged || json == null) {
                fetchingConfig = false
                return@Thread
            }
            val cfg = json
            val remoteStart = cfg.optString("startUrl", "")
            if (remoteStart.startsWith("https://")) startUrl = remoteStart
            // 联系售后单独的跳转链接 serviceUrl，优先用它
            val remoteServiceRaw = cfg.optString("serviceUrl", "")
            if (remoteServiceRaw.startsWith("https://") || remoteServiceRaw.startsWith("http://")) {
                remoteService = remoteServiceRaw
            }
            // 悬浮按钮组的颜色 dockColor，总后台 7 种深色里选，必须是 #RRGGBB
            val remoteDockRaw = cfg.optString("dockColor", "")
            if (remoteDockRaw.matches(Regex("^#[0-9A-Fa-f]{6}$"))) {
                remoteDockColor = remoteDockRaw
            }
            val arr = cfg.optJSONArray("sidebar")
            if (arr != null) {
                val list = mutableListOf<Pair<String, String>>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = obj.optString("title", "")
                    val url = obj.optString("url", "")
                    // 总后台关掉“显示”的窗口就不在应用里出现；老配置没有 enabled 默认显示
                    if (!obj.optBoolean("enabled", true)) continue
                    if (title.isNotEmpty() && (url.startsWith("https://") || url.startsWith("http://"))) {
                        list.add(title to url)
                    }
                }
                if (list.isNotEmpty()) items = list
            }
            // 老配置没有 serviceUrl 时，兼容用侧边栏“QQ售后群”的链接
            if (remoteService == null && items != null) {
                val idx = items.indexOfFirst { it.first == "QQ售后群" }
                if (idx >= 0) remoteService = items[idx].second
            }
            fetchingConfig = false
            runOnUiThread {
                if (items != null) applySidebar(items)
                if (remoteService != null) serviceUrl = remoteService
                if (remoteDockColor != null) {
                    dockColorHex = remoteDockColor
                    applyDockColor(dockColorHex)
                }
                if (reloadStart && startUrl != GeneratedConfig.START_URL) webView.loadUrl(startUrl)
            }
        }.start()
    }

    // 回到应用也重新拉一次配置：在总后台改了颜色、侧边栏后，
    // 不用杀掉应用重开，切回来就生效。第一次 onResume 紧跟 onCreate，
    // 那次已经拉过了，跳过，避免刚启动就拉两次。
    // 之后每 3 秒轮询一次：在总后台改完，应用开着 3 秒内就自动更新，接近实时。
    private var resumedOnce = false
    override fun onResume() {
        super.onResume()
        if (resumedOnce) {
            fetchRemoteConfig(reloadStart = false)
        }
        resumedOnce = true
        configPollHandler.removeCallbacks(configPollRunnable)
        configPollHandler.postDelayed(configPollRunnable, 3000)
    }

    override fun onPause() {
        configPollHandler.removeCallbacks(configPollRunnable)
        super.onPause()
    }

    // 给 4 个悬浮按钮换颜色：深色底 + 白字，颜色错了就保持原样
    private fun applyDockColor(hex: String) {
        try {
            val color = Color.parseColor(hex)
            dockButtons.forEach {
                it.setBackgroundColor(color)
                it.setTextColor(Color.WHITE)
            }
        } catch (_: Exception) {
            // 颜色格式不对：保持现在的颜色
        }
    }

    private fun applySidebar(items: List<Pair<String, String>>) {
        sidebarUrls.clear()
        sidebarUrls.addAll(items.map { it.second })
        sidebarTitles.clear()
        sidebarTitles.addAll(items.map { it.first })
        sidebarAdapter.clear()
        sidebarAdapter.addAll(items.map { it.first })
        sidebarAdapter.notifyDataSetChanged()
    }

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "此链接无法打开", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == fileChooserRequestCode) {
            val callback = uploadCallback
            uploadCallback = null
            if (callback == null) {
                super.onActivityResult(requestCode, resultCode, data)
                return
            }
            if (resultCode == RESULT_OK && data != null) {
                val uris = mutableListOf<Uri>()
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { uris.add(it) }
                    }
                }
                if (uris.isEmpty()) {
                    data.data?.let { uris.add(it) }
                }
                callback.onReceiveValue(uris.toTypedArray())
            } else {
                callback.onReceiveValue(null)
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (::drawerLayout.isInitialized && drawerLayout.isDrawerOpen(Gravity.START)) {
            drawerLayout.closeDrawer(Gravity.START)
        } else if (::webView.isInitialized && webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }

    override fun onDestroy() {
        uploadCallback?.onReceiveValue(null)
        uploadCallback = null
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }
}

class DownloadsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: DownloadAdapter
    private var items = listOf<DlItem>()
    private val refreshTask = object : Runnable {
        override fun run() {
            loadDownloads()
            handler.postDelayed(this, 1000)
        }
    }

    // 一条下载记录：uri 是原来的下载链接，失败时用来重试
    private data class DlItem(val id: Long, val name: String, val status: Int, val total: Long, val done: Long, val uri: String?)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = TextView(this).apply {
            text = "下载列表"
            textSize = 18f
            setPadding(32, 32, 32, 8)
        }
        val hint = TextView(this).apply {
            text = "点“暂停 / 继续”控制下载，点“打开”安装或查看，点“删除”会删掉文件和记录"
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(32, 0, 32, 16)
        }
        val listView = ListView(this)
        val emptyView = TextView(this).apply {
            text = "暂无下载"
            textSize = 15f
            setPadding(32, 32, 32, 32)
        }
        adapter = DownloadAdapter()
        listView.adapter = adapter
        listView.emptyView = emptyView
        listView.setOnItemClickListener { _, _, position, _ ->
            if (position >= 0 && position < items.size) primaryAction(items[position])
        }
        root.addView(header)
        root.addView(hint)
        root.addView(emptyView)
        root.addView(listView, LinearLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        handler.post(refreshTask)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshTask)
    }

    private fun loadDownloads() {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val cursor = dm.query(DownloadManager.Query()) ?: return
        val newItems = mutableListOf<DlItem>()
        val idCol = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
        val titleCol = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
        val statusCol = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
        val totalCol = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
        val doneCol = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        val uriCol = cursor.getColumnIndex(DownloadManager.COLUMN_URI)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(titleCol) ?: "未命名文件"
            val status = cursor.getInt(statusCol)
            val total = cursor.getLong(totalCol)
            val done = cursor.getLong(doneCol)
            val uri = if (uriCol >= 0) cursor.getString(uriCol) else null
            newItems.add(DlItem(id, name, status, total, done, uri))
        }
        cursor.close()
        newItems.reverse()
        // 内容没变就不刷新列表，避免每秒重建把正在点的按钮打断
        if (newItems != items) {
            items = newItems
            adapter.notifyDataSetChanged()
        }
    }

    // 每行两部分：左边名字 + 状态，右边“暂停 / 继续 / 打开 / 重试”和“删除”两个按钮。
    // 行视图会复用（刷新时只改文字、不换按钮），正在点的按钮不会被每秒的刷新打断。
    private inner class DownloadAdapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val item = items[position]
            val row: LinearLayout
            val holder: RowHolder
            if (convertView == null) {
                row = LinearLayout(this@DownloadsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(32, 16, 32, 16)
                }
                val texts = LinearLayout(this@DownloadsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val nameView = TextView(this@DownloadsActivity).apply { textSize = 15f }
                val stateView = TextView(this@DownloadsActivity).apply {
                    textSize = 13f
                    setTextColor(Color.DKGRAY)
                }
                texts.addView(nameView)
                texts.addView(stateView)
                row.addView(texts)
                val actionButton = Button(this@DownloadsActivity).apply {
                    textSize = 12f
                    minWidth = 0
                }
                val deleteButton = Button(this@DownloadsActivity).apply {
                    text = "删除"
                    textSize = 12f
                    minWidth = 0
                }
                row.addView(actionButton)
                row.addView(deleteButton)
                holder = RowHolder(nameView, stateView, actionButton, deleteButton)
                row.tag = holder
            } else {
                row = convertView as LinearLayout
                holder = row.tag as RowHolder
            }
            holder.nameView.text = item.name
            holder.stateView.text = stateText(item)
            holder.actionButton.text = actionText(item)
            holder.actionButton.setOnClickListener { primaryAction(item) }
            holder.deleteButton.setOnClickListener { confirmDelete(item) }
            return row
        }
    }

    private class RowHolder(
        val nameView: TextView,
        val stateView: TextView,
        val actionButton: Button,
        val deleteButton: Button
    )

    private fun stateText(item: DlItem): String {
        return when (item.status) {
            DownloadManager.STATUS_SUCCESSFUL -> "已完成，点此打开"
            DownloadManager.STATUS_FAILED -> "下载失败，点“重试”重新下载"
            DownloadManager.STATUS_PAUSED -> "已暂停，点“继续”恢复下载"
            DownloadManager.STATUS_PENDING -> "等待中"
            DownloadManager.STATUS_RUNNING -> if (item.total > 0) "下载中 ${item.done * 100 / item.total}%" else "下载中"
            else -> "下载中"
        }
    }

    private fun actionText(item: DlItem): String {
        return when (item.status) {
            DownloadManager.STATUS_SUCCESSFUL -> "打开"
            DownloadManager.STATUS_FAILED -> "重试"
            DownloadManager.STATUS_PAUSED -> "继续"
            else -> "暂停"
        }
    }

    // 每一行的主操作：下好的就打开，失败就重试，暂停了就继续，正在下就暂停
    private fun primaryAction(item: DlItem) {
        when (item.status) {
            DownloadManager.STATUS_SUCCESSFUL -> openDownload(item.id)
            DownloadManager.STATUS_FAILED -> retryDownload(item)
            DownloadManager.STATUS_PAUSED -> resumeDownload(item.id)
            else -> pauseDownload(item.id)
        }
    }

    // 系统下载器没有公开的暂停接口，这里调它内部的暂停 / 继续方法；
    // 如果这台手机不让调，就提示一声，不会闪退。
    private fun pauseDownload(id: Long) {
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val m = DownloadManager::class.java.getMethod("pauseDownload", LongArray::class.java)
            m.invoke(dm, longArrayOf(id))
            Toast.makeText(this, "已暂停", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "这个下载不支持暂停", Toast.LENGTH_SHORT).show()
        }
    }

    private fun resumeDownload(id: Long) {
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val m = DownloadManager::class.java.getMethod("resumeDownload", LongArray::class.java)
            m.invoke(dm, longArrayOf(id))
            Toast.makeText(this, "继续下载", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "这个下载不支持继续", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(item: DlItem) {
        AlertDialog.Builder(this)
            .setTitle("删除下载")
            .setMessage("确定删除 ${item.name} 吗？文件和下载记录都会删掉。")
            .setPositiveButton("删除") { _, _ -> deleteDownload(item) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteDownload(item: DlItem) {
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.remove(item.id)
            Toast.makeText(this, "已删除 ${item.name}", Toast.LENGTH_SHORT).show()
            loadDownloads()
        } catch (_: Exception) {
            Toast.makeText(this, "删除失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun retryDownload(item: DlItem) {
        val url = item.uri
        if (url.isNullOrEmpty()) {
            Toast.makeText(this, "找不到原来的下载链接，删掉重新下吧", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.remove(item.id)
            val request = DownloadManager.Request(Uri.parse(url))
            request.setTitle(item.name)
            request.setDescription("正在下载…")
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, item.name)
            dm.enqueue(request)
            Toast.makeText(this, "已重新开始下载", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "重试失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openDownload(id: Long) {
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val uri = dm.getUriForDownloadedFile(id)
        if (uri == null) {
            Toast.makeText(this, "文件不存在或未下载完成", Toast.LENGTH_SHORT).show()
            return
        }
        // 读文件头 12 个字节认真实类型：APK 本质是 ZIP，开头是 PK\x03\x04；
        // MP4 视频第 5-8 个字节是 "ftyp"。QQ 群文件下载下来常被存成 .bin，
        // 系统认不出是安装包 / 视频，就会用二进制查看器打开（黑屏转圈）
        val (isZip, isMp4) = try {
            contentResolver.openInputStream(uri)?.use { ins ->
                val head = ByteArray(12)
                val n = ins.read(head)
                val zip = n >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
                    head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
                val mp4 = n >= 8 && head[4] == 0x66.toByte() && head[5] == 0x74.toByte() &&
                    head[6] == 0x79.toByte() && head[7] == 0x70.toByte()
                zip to mp4
            } ?: (false to false)
        } catch (_: Exception) { false to false }
        if (isZip || isMp4) {
            val name = try {
                dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                    if (c.moveToFirst()) c.getString(c.getColumnIndex(DownloadManager.COLUMN_TITLE)) else null
                }
            } catch (_: Exception) { null }
            if (isZip) {
                if (name != null && name.endsWith(".apk", ignoreCase = true)) {
                    openApk(uri)
                } else {
                    // 名字是 .bin 之类的：复制一份改名 .apk 再装，装完删掉临时文件
                    prepareAndInstallApk(uri, name ?: "download")
                }
            } else {
                if (name != null && name.endsWith(".mp4", ignoreCase = true)) {
                    openVideo(uri)
                } else {
                    // 名字是 .bin 之类的：复制一份改名 .mp4 再用播放器打开
                    prepareAndOpenVideo(uri, name ?: "download")
                }
            }
            return
        }
        val mime = dm.getMimeTypeForDownloadedFile(id) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            // 下载好点开时不直接指定打开方式，弹出系统选择框，让用户自选浏览器或应用打开
            val chooser = Intent.createChooser(intent, "选择打开方式")
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(chooser)
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开此文件", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openApk(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            // 安装时不直接跳安装器，弹出系统选择框，让用户自选浏览器或应用来安装
            val chooser = Intent.createChooser(intent, "选择安装应用")
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(chooser)
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开安装包", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openVideo(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            // 视频也弹出系统选择框，让用户自选播放器
            val chooser = Intent.createChooser(intent, "选择播放器")
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(chooser)
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开视频", Toast.LENGTH_SHORT).show()
        }
    }

    private fun prepareAndOpenVideo(uri: Uri, baseName: String) {
        Toast.makeText(this, "正在准备播放…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val safeName = baseName.substringBeforeLast('.')
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "download" }
                val outFile = File(cacheDir, "$safeName.mp4")
                contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(outFile).use { outs -> ins.copyTo(outs) }
                } ?: throw IllegalStateException("无法读取文件")
                val videoUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
                runOnUiThread { openVideo(videoUri) }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this, "准备视频失败", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    private fun prepareAndInstallApk(uri: Uri, baseName: String) {
        Toast.makeText(this, "正在准备安装…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val safeName = baseName.substringBeforeLast('.')
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "download" }
                val outFile = File(cacheDir, "$safeName.apk")
                contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(outFile).use { outs -> ins.copyTo(outs) }
                } ?: throw IllegalStateException("无法读取文件")
                val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
                runOnUiThread { openApk(apkUri) }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this, "准备安装包失败", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }
}
