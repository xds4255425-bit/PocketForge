package dev.pocketforge.shell

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.SafeBrowsingResponse
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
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
    // 应用内强制更新：总后台配置里的 latestVersionCode（最新版本号）和 apkUrl（安装包地址），
    // 打包成功后工作流会自动写进配置；启动和每 3 秒轮询时都会比一次版本号
    private var latestVersionCode: Int = 0
    private var latestApkUrl: String = ""
    // 总后台强制更新开关：默认开；关了旧版打开不弹更新，只热更新网址/侧边栏
    private var forceUpdateEnabled: Boolean = true
    private var updateDialogShowing = false
    private var updatePromptedVersion = -1
    private var updateDownloadId: Long = -1L
    private var updateWaitingForSettings = false
    private var downloadCompleteReceiver: BroadcastReceiver? = null
    private var installStatusReceiver: BroadcastReceiver? = null
    // 更新下载进度框：下载时在应用里直接显示进度，下载完不等系统广播就弹安装；
    // 之前只靠广播触发安装，客户一切后台、划掉应用，广播就没了，只能去下载列表里找包
    private var updateProgressDialog: AlertDialog? = null
    private var updateProgressBar: ProgressBar? = null
    private var updateProgressText: TextView? = null
    private val updateProgressHandler = Handler(Looper.getMainLooper())
    private var updateProgressRunnable: Runnable? = null
    private var updateInstallStarted = false
    // 品牌启动屏 + 离线页：冷启动先盖一层品牌屏，网络失败时盖离线页，悬浮按钮组一直在最上层可点
    private var splashView: LinearLayout? = null
    private var offlineView: LinearLayout? = null
    private var offlineChooseButton: Button? = null
    private var splashHidden = false
    private var lastLoadFailed = false
    // 打不开时可选的备用地址 fallbackUrl：默认是购卡店铺，总后台可以改；
    // 首页打不开（报错、5xx、10 秒没加载完）时弹选择框，让用户自选一个短链内的链接打开
    private var fallbackUrl: String = "https://kw.ovim.cn/shop/xds"
    // 短链内的下载地址 downloadLinks：总后台“下载地址”里配的网盘链接；
    // 首页打不开时选择框优先显示这些；没配时才显示备用地址 + 侧边栏
    private var downloadLinks: List<Pair<String, String>> = emptyList()
    // 当前首页地址（打包时的默认或总后台改的）：只有首页打不开才跳备用地址，
    // 侧边栏、售后这些页面打不开不跳，免得用户正看的页面被换掉
    private var currentStartUrl: String = GeneratedConfig.START_URL
    private var fallbackTried = false
    private val loadWatchdogHandler = Handler(Looper.getMainLooper())
    private var loadWatchdogRunnable: Runnable? = null
    private val splashHandler = Handler(Looper.getMainLooper())
    private var splashTimeoutRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        prefs = getSharedPreferences("pocketforge", Context.MODE_PRIVATE)

        drawerLayout = DrawerLayout(this)
        applySystemBarInsets(drawerLayout)
        val contentRoot = FrameLayout(this)
        webView = WebView(this)
        // 不用下拉刷新，只用“↻ 刷新”按钮，避免下拉手势抢网页滚动
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        // 品牌启动屏和离线页：先加进 contentRoot，悬浮按钮组后加，始终盖在最上层可点
        splashView = createSplashView()
        offlineView = createOfflineView()
        contentRoot.addView(webView, FrameLayout.LayoutParams(-1, -1))
        contentRoot.addView(progress, FrameLayout.LayoutParams(-1, 8))
        contentRoot.addView(splashView, FrameLayout.LayoutParams(-1, -1))
        contentRoot.addView(offlineView, FrameLayout.LayoutParams(-1, -1))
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
                // 没拖过时的默认位置：屏幕右侧中间，离右边 24px
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                setMargins(0, 0, 24, 0)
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
        // 以前拖到的位置可能超出现在的显示区域（比如底部留了导航栏的高度），
        // 布局后把悬浮栏拉回屏幕内，免得最下面的按钮被切掉一半
        contentRoot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val params = dock.layoutParams as? FrameLayout.LayoutParams
            if (params != null && params.gravity == (Gravity.TOP or Gravity.START) &&
                contentRoot.width > 0 && dock.width > 0
            ) {
                val maxX = (contentRoot.width - dock.width).coerceAtLeast(0)
                val maxY = (contentRoot.height - dock.height).coerceAtLeast(0)
                val clampedX = params.leftMargin.coerceIn(0, maxX)
                val clampedY = params.topMargin.coerceIn(0, maxY)
                if (clampedX != params.leftMargin || clampedY != params.topMargin) {
                    params.leftMargin = clampedX
                    params.topMargin = clampedY
                    dock.layoutParams = params
                }
            }
        }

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
            // 浏览器标识改成普通手机浏览器的样子：去掉默认标识里的 wv 标记和 Version/4.0，
            // 不然有些平台（比如乐卡网店铺）认出是套壳内嵌浏览器，会多塞客服/投诉按钮，
            // 页面和正常浏览器打开的不一样
            userAgentString = userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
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
                // 新一轮加载开始：上次的失败标记清掉，离线页藏掉；启动屏不动，只靠首次加载完成/超时/出错隐藏
                lastLoadFailed = false
                hideOffline()
                progress.visibility = View.VISIBLE
                // 选了备用地址的那次加载不重置标记，不然备用地址失败又会再弹一次选择框、死循环；
                // 其他页面重新加载时才重置，下次打不开还能再选
                if (url != fallbackUrl) fallbackTried = false
                startLoadWatchdog()
            }

            override fun onPageFinished(view: WebView, url: String) {
                progress.visibility = View.GONE
                cancelLoadWatchdog()
                hideSplash()
                // 失败那次加载也会走到这里：有失败标记时离线页要留着，不能藏掉
                if (!lastLoadFailed) hideOffline()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                // 付款跳转链接偶尔会绕过 shouldOverrideUrlLoading 直接报错 ERR_UNKNOWN_URL_SCHEME(-10)，
                // 这类非 http/https 链接交给外部 App 打开，别误判成页面打不开弹离线页
                val scheme = request.url.scheme
                if (error.errorCode == ERROR_UNSUPPORTED_SCHEME &&
                    scheme != "http" && scheme != "https"
                ) {
                    openExternal(request.url)
                    return
                }
                if (request.isForMainFrame) {
                    handleMainFrameLoadFailed(request.url.toString())
                }
            }

            // 主 frame 的 HTTP 5xx 也算打不开：比如目标站返回 502 时，盖离线页而不是系统报错页
            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame && errorResponse.statusCode >= 500) {
                    handleMainFrameLoadFailed(request.url.toString())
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
            // 保存二维码这类按钮给的常是 data: 或 blob: 链接（页面现场生成的图片），
            // 系统下载器只认 http/https，硬塞进去就会弹「下载失败」，要单独解码保存
            if (url.startsWith("data:")) {
                saveDataUrlToDownloads(url, contentDisposition, mimeType)
                return@setDownloadListener
            }
            if (url.startsWith("blob:")) {
                // blob: 只能在页面里读：注入一小段脚本把图片转成 data: 链接拿回来再保存
                val script = """
                    (function() {
                      try {
                        var xhr = new XMLHttpRequest();
                        xhr.open('GET', ${org.json.JSONObject.quote(url)}, false);
                        xhr.responseType = 'arraybuffer';
                        xhr.send();
                        var bytes = new Uint8Array(xhr.response);
                        var bin = '';
                        for (var i = 0; i < bytes.length; i += 8192) {
                          bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
                        }
                        var type = xhr.getResponseHeader('Content-Type') || 'image/png';
                        return 'data:' + type + ';base64,' + btoa(bin);
                      } catch (e) { return ''; }
                    })()
                """.trimIndent()
                webView.evaluateJavascript(script) { result ->
                    val dataUrl = try {
                        org.json.JSONTokener(result).nextValue() as? String ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                    if (dataUrl.startsWith("data:")) {
                        saveDataUrlToDownloads(dataUrl, contentDisposition, mimeType)
                    } else {
                        Toast.makeText(this, "保存失败，请长按图片保存", Toast.LENGTH_LONG).show()
                    }
                }
                return@setDownloadListener
            }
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
        // 启动屏最多盖 6 秒：网络挂住时也不让它卡死，超时就直接藏掉
        splashTimeoutRunnable = Runnable { hideSplash() }
        splashHandler.postDelayed(splashTimeoutRunnable!!, 6000)
        // 再去总后台拉远程配置：有更新就换目标网址和侧边栏，拉不到就保持默认
        fetchRemoteConfig()
        // 应用内强制更新：先注册安装结果监听，再看上次下载好的更新包要不要接着装
        registerInstallStatusReceiver()
        resumePendingUpdate()
    }

    // 上次拿到配置时的 ETag：下次带上它，没改就返回 304（带令牌时不占接口次数）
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
            // 带上次的 ETag，没改动就返回 304（带令牌时不占接口次数），改了才返回新内容。
            // 带令牌拉配置：令牌是打包时从仓库 Secret 写进来的只读令牌，没有就不带。
            try {
                val parts = GeneratedConfig.CONFIG_URL
                    .removePrefix("https://raw.githubusercontent.com/").split("/")
                if (parts.size >= 4) {
                    val apiUrl = "https://api.github.com/repos/" + parts[0] + "/" + parts[1] +
                        "/contents/" + parts.drop(3).joinToString("/")
                    val apiConn = URL(apiUrl).openConnection() as HttpURLConnection
                    apiConn.setRequestProperty("User-Agent", "PocketForge")
                    apiConn.setRequestProperty("Accept", "application/vnd.github+json")
                    if (GeneratedConfig.CONFIG_TOKEN.isNotEmpty()) apiConn.setRequestProperty("Authorization", "Bearer " + GeneratedConfig.CONFIG_TOKEN)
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
                // 配置没变也要比一次版本号：上次提醒失败后，下次轮询要能重新弹出来
                if (unchanged) runOnUiThread { checkForUpdate() }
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
            // 打不开时自动跳的备用地址 fallbackUrl：总后台填了就用填的；
            // 配置里有这个字段但空着，就是明确不要备用地址；没这个字段就保持默认的购卡店铺
            var remoteFallback: String? = null
            if (cfg.has("fallbackUrl")) {
                val raw = cfg.optString("fallbackUrl", "")
                remoteFallback = if (raw.startsWith("https://")) raw else ""
            }
            // 应用内强制更新：最新版本号 latestVersionCode 和安装包地址 apkUrl，
            // 打包成功后工作流会自动写进配置
            val remoteLatestCode = cfg.optInt("latestVersionCode", 0)
            val remoteApkRaw = cfg.optString("apkUrl", "")
            val remoteApk = if (remoteApkRaw.startsWith("https://")) remoteApkRaw else ""
            val remoteForceUpdate = cfg.optBoolean("forceUpdateEnabled", true)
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
            // 短链内的下载地址 downloadLinks：总后台配的网盘链接；
            // 配置里有这个字段（哪怕是空数组）就按它来，没这个字段就保持上一次的
            var remoteDownloads: List<Pair<String, String>>? = null
            if (cfg.has("downloadLinks")) {
                val dlArr = cfg.optJSONArray("downloadLinks")
                val dlList = mutableListOf<Pair<String, String>>()
                if (dlArr != null) {
                    for (i in 0 until dlArr.length()) {
                        val obj = dlArr.optJSONObject(i) ?: continue
                        val title = obj.optString("title", "")
                        val url = obj.optString("url", "")
                        if (title.isNotEmpty() && (url.startsWith("https://") || url.startsWith("http://"))) {
                            dlList.add(title to url)
                        }
                    }
                }
                remoteDownloads = dlList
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
                latestVersionCode = remoteLatestCode
                latestApkUrl = remoteApk
                forceUpdateEnabled = remoteForceUpdate
                if (remoteFallback != null) fallbackUrl = remoteFallback
                if (remoteDownloads != null) downloadLinks = remoteDownloads
                currentStartUrl = startUrl
                checkForUpdate()
                if (reloadStart && startUrl != GeneratedConfig.START_URL) webView.loadUrl(startUrl)
            }
        }.start()
    }

    // 应用内强制更新：总后台配置里的 latestVersionCode 比当前版本号大，
    // 并且 apkUrl 能下载时，就弹不能关掉的更新框；点“立即更新”自动下载，
    // 下载完自动弹出安装界面，点“安装”就覆盖安装好，不用再手动发安装包。
    // 安卓系统规定：普通应用自己给自己安装，最后那一下“安装”确认绕不过去；
    // 第一次还要在设置里开一次“允许安装未知应用”，之后就不用再开了。
    private fun checkForUpdate() {
        if (isFinishing || isDestroyed) return
        // 总后台关了强制更新开关：旧版打开不弹更新
        if (!forceUpdateEnabled) return
        if (latestVersionCode <= 0 || latestApkUrl.isEmpty()) return
        val currentCode = try { BuildConfig.VERSION_CODE } catch (_: Exception) { 0 }
        if (latestVersionCode <= currentCode) return
        if (updateDialogShowing) return
        // 每次进旧版都要弹：不记“这个版本已经提醒过”。
        // 只有正在下载时不重复弹；已经下好但没装的，下次进来照样弹，
        // 点“立即更新”就直接装已下好的包，不用重新下载。
        if (updateDownloadId >= 0) {
            val st = try {
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                dm.query(DownloadManager.Query().setFilterById(updateDownloadId))?.use { c ->
                    if (c.moveToFirst()) c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS)) else -1
                } ?: -1
            } catch (_: Exception) { -1 }
            if (st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PENDING || st == DownloadManager.STATUS_PAUSED) return
            updateDownloadId = -1L
        }
        updateDialogShowing = true
        try {
            AlertDialog.Builder(this)
                .setTitle("发现新版本")
                .setMessage("已发布新版本，请更新后继续使用。点“立即更新”会自动下载安装包，下载时请不要退出应用，下载完自动弹出安装界面，点“安装”就覆盖安装好，不会丢失数据。")
                .setCancelable(false)
                .setPositiveButton("立即更新") { _, _ ->
                    updateDialogShowing = false
                    startUpdateDownload()
                }
                .show()
        } catch (_: Exception) {
            updateDialogShowing = false
        }
    }

    // 安卓 8.0 以下没有“允许安装未知应用”这个按应用分的开关，直接当作允许
    private fun canInstallUnknownApps(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    private fun startUpdateDownload() {
        updateInstallStarted = false
        if (!canInstallUnknownApps()) {
            // 第一次要去系统设置里开一次“允许安装未知应用”，这是安卓的规定，之后就不用再开了
            updateWaitingForSettings = true
            Toast.makeText(this, "请先允许本应用安装未知应用，回来后自动开始下载", Toast.LENGTH_LONG).show()
            try {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                updateWaitingForSettings = false
                updatePromptedVersion = -1
                Toast.makeText(this, "打不开设置，请在系统设置里允许本应用安装未知应用", Toast.LENGTH_LONG).show()
            }
            return
        }
        // 已经下好这个版本的包：直接装，不重新下载
        try {
            val savedId = prefs.getLong("update_download_id", -1L)
            val savedVersion = prefs.getInt("update_version", 0)
            if (savedId >= 0 && savedVersion == latestVersionCode) {
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val st = dm.query(DownloadManager.Query().setFilterById(savedId))?.use { c ->
                    if (c.moveToFirst()) c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS)) else -1
                } ?: -1
                if (st == DownloadManager.STATUS_SUCCESSFUL) {
                    val uri = dm.getUriForDownloadedFile(savedId)
                    if (uri != null) {
                        updateDownloadId = savedId
                        registerUpdateDownloadReceiver()
                        triggerUpdateInstall(uri)
                        return
                    }
                }
            }
        } catch (_: Exception) { }
        try {
            val fileName = "update-$latestVersionCode.apk"
            val request = DownloadManager.Request(Uri.parse(latestApkUrl)).apply {
                setTitle("正在下载新版本…")
                setDescription("下载完自动弹出安装界面")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            updateDownloadId = dm.enqueue(request)
            prefs.edit().putLong("update_download_id", updateDownloadId).putInt("update_version", latestVersionCode).apply()
            registerUpdateDownloadReceiver()
            showUpdateProgressDialog()
            startUpdateProgressPoll()
            Toast.makeText(this, "正在下载新版本，请留在应用里等安装弹出", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            updateDownloadId = -1L
            updatePromptedVersion = -1
            Toast.makeText(this, "下载新版本失败，稍后会再次提醒", Toast.LENGTH_SHORT).show()
        }
    }

    // 点“立即更新”后在应用里直接显示下载进度，下载完立刻弹安装，不等系统广播
    private fun showUpdateProgressDialog() {
        dismissUpdateProgressDialog()
        try {
            val layout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(64, 32, 64, 16)
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = 0
                isIndeterminate = true
            }
            val text = TextView(this).apply {
                text = "正在下载新版本，请不要退出应用…"
                setPadding(0, 24, 0, 0)
            }
            layout.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            layout.addView(text, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            updateProgressBar = bar
            updateProgressText = text
            updateProgressDialog = AlertDialog.Builder(this)
                .setTitle("正在下载新版本")
                .setView(layout)
                .setCancelable(false)
                .setNeutralButton("后台下载") { _, _ ->
                    stopUpdateProgressPoll()
                    dismissUpdateProgressDialog()
                    Toast.makeText(this, "下载继续在后台进行，完成后自动弹出安装界面", Toast.LENGTH_SHORT).show()
                }
                .show()
        } catch (_: Exception) {
            updateProgressDialog = null
        }
    }

    // 每 1 秒查一次下载进度：下好了就直接弹安装，失败就提示；不只靠系统广播，
    // 客户切后台、划掉应用时广播会丢，轮询只要应用还在前台就能接住
    private fun startUpdateProgressPoll() {
        stopUpdateProgressPoll()
        val runnable = object : Runnable {
            override fun run() {
                val id = updateDownloadId
                if (id < 0) {
                    dismissUpdateProgressDialog()
                    return
                }
                var done = false
                try {
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                        if (c.moveToFirst()) {
                            val status = c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS))
                            val downloaded = c.getLong(c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                            val total = c.getLong(c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                done = true
                                val uri = dm.getUriForDownloadedFile(id)
                                if (uri != null) triggerUpdateInstall(uri) else onUpdateFailed("找不到下载好的安装包")
                            } else if (status == DownloadManager.STATUS_FAILED) {
                                done = true
                                onUpdateFailed("新版本下载失败")
                            } else {
                                if (total > 0) {
                                    val pct = (downloaded * 100 / total).toInt().coerceIn(0, 100)
                                    updateProgressBar?.isIndeterminate = false
                                    updateProgressBar?.progress = pct
                                    updateProgressText?.text = "已下载 $pct%（${"%.1f".format(downloaded / 1048576.0)} MB / ${"%.1f".format(total / 1048576.0)} MB），请不要退出应用…"
                                }
                            }
                        } else {
                            done = true
                            onUpdateFailed("新版本下载失败")
                        }
                    }
                } catch (_: Exception) { }
                if (!done) updateProgressHandler.postDelayed(this, 1000)
            }
        }
        updateProgressRunnable = runnable
        updateProgressHandler.postDelayed(runnable, 500)
    }

    private fun stopUpdateProgressPoll() {
        updateProgressRunnable?.let { updateProgressHandler.removeCallbacks(it) }
        updateProgressRunnable = null
    }

    private fun dismissUpdateProgressDialog() {
        try { updateProgressDialog?.dismiss() } catch (_: Exception) { }
        updateProgressDialog = null
        updateProgressBar = null
        updateProgressText = null
    }

    // 下载完触发安装（进度轮询和系统广播都走这里，只装一次，不重复弹安装界面）
    private fun triggerUpdateInstall(uri: Uri) {
        if (updateInstallStarted) return
        updateInstallStarted = true
        dismissUpdateProgressDialog()
        stopUpdateProgressPoll()
        installUpdateApk(uri)
    }

    private fun registerUpdateDownloadReceiver() {
        if (downloadCompleteReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
                val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (id != updateDownloadId) return
                val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                val status = dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                    if (c.moveToFirst()) c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS)) else -1
                } ?: -1
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    val uri = dm.getUriForDownloadedFile(id)
                    if (uri != null) triggerUpdateInstall(uri) else onUpdateFailed("找不到下载好的安装包")
                } else {
                    onUpdateFailed("新版本下载失败")
                }
            }
        }
        downloadCompleteReceiver = receiver
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    private fun registerInstallStatusReceiver() {
        if (installStatusReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != "dev.pocketforge.shell.UPDATE_INSTALL_STATUS") return
                val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
                if (status == PackageInstaller.STATUS_SUCCESS) {
                    prefs.edit().remove("update_download_id").remove("update_version").apply()
                    updateDownloadId = -1L
                    Toast.makeText(this@MainActivity, "更新完成", Toast.LENGTH_SHORT).show()
                } else if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    // 不是失败：系统要弹出“安装”确认界面，等客户点“安装”；
                    // 之前这里当成失败直接关掉了，所以安装界面一直没弹出来
                    try {
                        // 系统把确认安装的界面放在 Intent.EXTRA_INTENT 里；
                        // 再兜底试一次 "android.content.pm.extra.INTENT"，防止个别系统用的键不同
                        val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                                ?: intent.getParcelableExtra("android.content.pm.extra.INTENT", Intent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            (intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent)
                                ?: @Suppress("DEPRECATION") (intent.getParcelableExtra("android.content.pm.extra.INTENT") as? Intent)
                        }
                        if (confirmIntent != null) {
                            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            startActivity(confirmIntent)
                        } else {
                            onUpdateFailed("安装失败")
                        }
                    } catch (_: Exception) {
                        onUpdateFailed("安装失败")
                    }
                } else {
                    val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    onUpdateFailed(if (detail.isNullOrEmpty()) "安装失败" else "安装失败：$detail")
                }
            }
        }
        installStatusReceiver = receiver
        val filter = IntentFilter("dev.pocketforge.shell.UPDATE_INSTALL_STATUS")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
    }

    private fun onUpdateFailed(msg: String) {
        stopUpdateProgressPoll()
        dismissUpdateProgressDialog()
        updateDownloadId = -1L
        updatePromptedVersion = -1
        prefs.edit().remove("update_download_id").remove("update_version").apply()
        Toast.makeText(this, "$msg，稍后会再次提醒更新", Toast.LENGTH_SHORT).show()
    }

    // 下载好的更新包拿去安装：优先用系统安装会话（不用经过文件选择框），
    // 会话走不通就改用系统安装界面兜底
    private fun installUpdateApk(uri: Uri) {
        Thread {
            var installed = false
            try {
                val installer = packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val sessionId = installer.createSession(params)
                val session = installer.openSession(sessionId)
                contentResolver.openInputStream(uri)?.use { input ->
                    val size = try {
                        contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                    } catch (_: Exception) { -1L }
                    session.openWrite("package", 0, size).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                } ?: throw IllegalStateException("无法读取安装包")
                val statusIntent = Intent("dev.pocketforge.shell.UPDATE_INSTALL_STATUS").apply {
                    `package` = packageName
                }
                val pi = PendingIntent.getBroadcast(
                    this, sessionId, statusIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(pi.intentSender)
                session.close()
                installed = true
            } catch (_: Exception) {
                // 会话安装失败，下面改用系统安装界面
            }
            if (!installed) {
                runOnUiThread {
                    updateDownloadId = -1L
                    updatePromptedVersion = -1
                    installApkByIntent(uri)
                }
            }
        }.start()
    }

    // 系统安装界面兜底：仍需在安装界面点一次“安装”，这是安卓的规定
    private fun installApkByIntent(uri: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            onUpdateFailed("打开安装界面失败")
        }
    }

    // 上次下载好的更新包如果还没装（比如中途把应用划掉了），启动时接着安装，不用重新下载
    private fun resumePendingUpdate() {
        val id = prefs.getLong("update_download_id", -1L)
        if (id < 0) return
        val savedVersion = prefs.getInt("update_version", 0)
        val currentCode = try { BuildConfig.VERSION_CODE } catch (_: Exception) { 0 }
        if (savedVersion <= currentCode) {
            prefs.edit().remove("update_download_id").remove("update_version").apply()
            return
        }
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val status = dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (c.moveToFirst()) c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS)) else -1
            } ?: -1
            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                // 已下好但没装：这次进来先弹更新框，点“立即更新”再装，不静默直接装
                updateDownloadId = -1L
            } else if (status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED) {
                updateDownloadId = id
                registerUpdateDownloadReceiver()
            } else {
                prefs.edit().remove("update_download_id").remove("update_version").apply()
            }
        } catch (_: Exception) {
            // 下次轮询会重新提醒更新
        }
    }

    // 回到应用也重新拉一次配置：在总后台改了颜色、侧边栏后，
    // 不用杀掉应用重开，切回来就生效。第一次 onResume 紧跟 onCreate，
    // 那次已经拉过了，跳过，避免刚启动就拉两次。
    // 之后每 3 秒轮询一次：在总后台改完，应用开着 3 秒内就自动更新，接近实时。
    private var resumedOnce = false
    override fun onResume() {
        super.onResume()
        // 刚从“允许安装未知应用”的设置页回来：开了就自动开始下载，没开就下次再提醒
        if (updateWaitingForSettings) {
            updateWaitingForSettings = false
            if (canInstallUnknownApps()) {
                startUpdateDownload()
            } else {
                updatePromptedVersion = -1
                updateDialogShowing = false
                Toast.makeText(this, "还没允许安装未知应用，更新前需要先在设置里打开", Toast.LENGTH_LONG).show()
            }
        }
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

    // 把 data: 链接（页面现场生成的图片，比如支付二维码）解码存进系统下载文件夹
    private fun saveDataUrlToDownloads(dataUrl: String, contentDisposition: String?, mimeType: String?) {
        Thread {
            try {
                val comma = dataUrl.indexOf(',')
                require(comma > 0) { "bad data url" }
                val header = dataUrl.substring(5, comma)
                val payload = dataUrl.substring(comma + 1)
                val mime = header.substringBefore(';').ifBlank { mimeType ?: "image/png" }
                val bytes = if (header.contains("base64", ignoreCase = true)) {
                    android.util.Base64.decode(payload, android.util.Base64.DEFAULT)
                } else {
                    java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }
                require(bytes.isNotEmpty() && bytes.size <= 20 * 1024 * 1024) { "bad size" }
                val ext = when {
                    mime.contains("png") -> "png"
                    mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                    mime.contains("webp") -> "webp"
                    mime.contains("gif") -> "gif"
                    else -> "bin"
                }
                val fileName = "二维码-" + System.currentTimeMillis() + "." + ext
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
                        put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val resolver = contentResolver
                    val itemUri = resolver.insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: throw IllegalStateException("insert failed")
                    resolver.openOutputStream(itemUri)?.use { it.write(bytes) }
                        ?: throw IllegalStateException("open failed")
                    values.clear()
                    values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(itemUri, values, null, null)
                } else {
                    @Suppress("DEPRECATION")
                    val dir = android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    )
                    dir.mkdirs()
                    java.io.File(dir, fileName).writeBytes(bytes)
                }
                runOnUiThread {
                    Toast.makeText(this, "已保存到下载文件夹：$fileName", Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "保存失败，请长按图片保存", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun openExternal(uri: Uri) {
        // 支付宝/微信付款按钮常用 intent:// 或 alipays://、weixin:// 这类链接跳去付款 App。
        // intent:// 不是普通链接，必须先解析成 Intent 才能启动，直接 ACTION_VIEW 会抛异常，
        // 表现就是点了付款只弹「此链接无法打开」。
        try {
            val intent = if (uri.scheme == "intent") {
                Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, uri)
            }
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            intent.component = null
            startActivity(intent)
        } catch (_: Exception) {
            // intent:// 里可能带 browser_fallback_url：付款 App 没装时退回网页版付款页
            val fallback = try {
                if (uri.scheme == "intent") {
                    Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                        .getStringExtra("browser_fallback_url")
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
            if (!fallback.isNullOrBlank()) {
                webView.loadUrl(fallback)
            } else {
                val tip = when {
                    uri.toString().contains("alipay", ignoreCase = true) ->
                        "打不开支付宝，请确认已安装支付宝"
                    uri.toString().contains("weixin", ignoreCase = true) ||
                        uri.toString().contains("wechat", ignoreCase = true) ->
                        "打不开微信，请确认已安装微信"
                    else -> "此链接无法打开"
                }
                Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
            }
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
        stopUpdateProgressPoll()
        dismissUpdateProgressDialog()
        try { downloadCompleteReceiver?.let { unregisterReceiver(it) } } catch (_: Exception) {}
        try { installStatusReceiver?.let { unregisterReceiver(it) } } catch (_: Exception) {}
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    // 品牌启动屏：深灰底 + 应用图标 + 应用名 + 转圈 +“正在加载…”
    // 图标和名字都是运行时取的，主应用和总后台用同一套代码
    private fun createSplashView(): LinearLayout {
        val density = resources.displayMetrics.density
        val iconSize = (96 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#333333"))
        }
        try {
            val icon = packageManager.getApplicationIcon(applicationInfo)
            val iconView = ImageView(this).apply {
                setImageDrawable(icon)
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            layout.addView(iconView)
        } catch (_: Exception) {
            // 图标取不到就只显示名字，不影响启动
        }
        val nameView = TextView(this).apply {
            text = appDisplayName()
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (24 * density).toInt()
            }
        }
        layout.addView(nameView)
        val spinner = ProgressBar(this).apply {
            // 主题是浅色，不染色的话转圈在深灰底上偏暗，改成白色
            indeterminateTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (32 * density).toInt()
            }
        }
        layout.addView(spinner)
        val loadingView = TextView(this).apply {
            text = "正在加载…"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (16 * density).toInt()
            }
        }
        layout.addView(loadingView)
        return layout
    }

    // 离线页：图标 + 应用名 + 白话提示 +“重新加载”按钮
    private fun createOfflineView(): LinearLayout {
        val density = resources.displayMetrics.density
        val iconSize = (96 * density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#333333"))
            visibility = View.GONE
        }
        try {
            val icon = packageManager.getApplicationIcon(applicationInfo)
            val iconView = ImageView(this).apply {
                setImageDrawable(icon)
                layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
            }
            layout.addView(iconView)
        } catch (_: Exception) {
            // 图标取不到就只显示名字和提示，不影响使用
        }
        val nameView = TextView(this).apply {
            text = appDisplayName()
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (24 * density).toInt()
            }
        }
        layout.addView(nameView)
        val messageView = TextView(this).apply {
            text = "网络开小差了，页面打不开"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (24 * density).toInt()
            }
        }
        layout.addView(messageView)
        val retryButton = Button(this).apply {
            text = "重新加载"
            textSize = 15f
            minWidth = 0
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (32 * density).toInt()
            }
            setOnClickListener {
                hideOffline()
                webView.reload()
            }
        }
        layout.addView(retryButton)
        val chooseButton = Button(this).apply {
            text = "换个链接"
            textSize = 15f
            minWidth = 0
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = (16 * density).toInt()
            }
            setOnClickListener {
                hideOffline()
                showFallbackChooser()
            }
        }
        offlineChooseButton = chooseButton
        layout.addView(chooseButton)
        return layout
    }

    // 应用名：打包时 generate_config.py 会写 R.string.app_name；万一取不到就读 Manifest 的 label
    private fun appDisplayName(): String {
        return try {
            getString(R.string.app_name)
        } catch (_: Exception) {
            try {
                packageManager.getApplicationLabel(applicationInfo).toString()
            } catch (_: Exception) {
                ""
            }
        }
    }

    // 启动屏只隐藏一次：首次加载完成、6 秒超时、主页面出错时都会调这里
    private fun hideSplash() {
        if (splashHidden) return
        splashHidden = true
        splashTimeoutRunnable?.let { splashHandler.removeCallbacks(it) }
        splashView?.visibility = View.GONE
    }

    private fun showOffline() {
        hideSplash()
        // 没得选（备用地址为空、侧边栏只剩首页）时就不显示“换个链接”
        offlineChooseButton?.visibility = if (fallbackLinkChoices().isNotEmpty()) View.VISIBLE else View.GONE
        offlineView?.visibility = View.VISIBLE
    }

    private fun hideOffline() {
        offlineView?.visibility = View.GONE
    }

    // 短链打不开时选择框里的链接：优先显示总后台配的下载地址；
    // 没配下载地址时，才显示备用地址（默认购卡店铺）+ 侧边栏的群链接；
    // 首页本身不算在内，选它就是重新加载那个打不开的页面
    private fun fallbackLinkChoices(): List<Pair<String, String>> {
        if (downloadLinks.isNotEmpty()) return downloadLinks
        val choices = mutableListOf<Pair<String, String>>()
        if (fallbackUrl.isNotEmpty() && fallbackUrl != currentStartUrl) {
            val title = if (fallbackUrl.contains("kw.ovim.cn/shop")) "购卡店铺" else fallbackUrl
            choices.add(title to fallbackUrl)
        }
        for (i in sidebarTitles.indices) {
            if (i < sidebarUrls.size) {
                val title = sidebarTitles[i]
                val url = sidebarUrls[i]
                if (url.isNotEmpty() && url != currentStartUrl) choices.add(title to url)
            }
        }
        return choices
    }

    // 首页打不开时弹选择框：让用户自选一个短链内的链接打开；
    // 没得选就返回 false，外面接着盖离线页
    private fun showFallbackChooser(): Boolean {
        val choices = fallbackLinkChoices()
        if (choices.isEmpty()) return false
        val titles = choices.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("短链打不开")
            .setMessage("选一个链接打开：")
            .setItems(titles) { _, which ->
                hideOffline()
                webView.loadUrl(choices[which].second)
            }
            .setNeutralButton("重新加载") { _, _ ->
                hideOffline()
                webView.loadUrl(currentStartUrl)
            }
            .setNegativeButton("取消") { _, _ -> showOffline() }
            .setOnCancelListener { showOffline() }
            .show()
        return true
    }

    // 首页打不开时弹选择框（报错、5xx、10 秒没加载完都走这里）；
    // 失败的不是首页、或者已经弹过一次，就盖离线页
    private fun handleMainFrameLoadFailed(failedUrl: String) {
        progress.visibility = View.GONE
        lastLoadFailed = true
        hideSplash()
        cancelLoadWatchdog()
        if (!fallbackTried && failedUrl == currentStartUrl && failedUrl != fallbackUrl) {
            fallbackTried = true
            if (showFallbackChooser()) return
        }
        showOffline()
    }

    // 加载看门狗：10 秒还没加载完就当打不开，弹选择框或离线页；
    // 页面正常加载完、报错、5xx 时都会取消它
    private fun startLoadWatchdog() {
        cancelLoadWatchdog()
        loadWatchdogRunnable = Runnable {
            handleMainFrameLoadFailed(webView.url.orEmpty())
        }
        loadWatchdogHandler.postDelayed(loadWatchdogRunnable!!, 10000)
    }

    private fun cancelLoadWatchdog() {
        loadWatchdogRunnable?.let { loadWatchdogHandler.removeCallbacks(it) }
        loadWatchdogRunnable = null
    }
}

// 安卓 15 以上默认全屏铺满，内容会钻到状态栏下面，页面顶部的搜索/订单查询被状态栏图标挡住；
// 把状态栏和底部导航栏的高度留出来，内容只在中间显示，和浏览器打开的一样。
// 顶部留白刷成白色，像浏览器标题栏那一条。老安卓没有全屏铺满，不用处理。
private fun applySystemBarInsets(root: View) {
    if (android.os.Build.VERSION.SDK_INT < 35) return
    root.setBackgroundColor(Color.WHITE)
    // 先按系统尺寸把留白垫上，页面加载时高度就不再变，
    // 免得网页为了保持位置把顶部一行顶出屏幕（店铺的搜索/订单查询会不见）
    val res = root.resources
    fun dimen(name: String): Int {
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }
    root.setPadding(0, dimen("status_bar_height"), 0, dimen("navigation_bar_height"))
    root.setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
        view.setPadding(0, bars.top, 0, bars.bottom)
        // 留白已经留了，别再把状态栏高度传给网页，免得网页自己又垫一层
        android.view.WindowInsets.CONSUMED
    }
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


// 下载前问链接真正的文件名、按文件头认真实类型：MainActivity 和 DownloadsActivity 共用，
// 所以放在类外面。问不到真名时，下载列表至少能按文件头把 .bin 换成对的后缀。

// 按文件头认真实类型：返回（MIME，扩展名）。PK 开头先当安装包认
// （QQ 群文件下的 .bin 安装包都是这种）；名字是 .zip 的文件走扩展名，不走这里。
private fun detectKindFromHead(head: ByteArray, n: Int): Pair<String, String>? {
    if (n >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() && head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) {
        return "application/vnd.android.package-archive" to "apk"
    }
    if (n >= 8 && head[4] == 0x66.toByte() && head[5] == 0x74.toByte() && head[6] == 0x79.toByte() && head[7] == 0x70.toByte()) {
        return "video/mp4" to "mp4"
    }
    if (n >= 4 && head[0] == 0x25.toByte() && head[1] == 0x50.toByte() && head[2] == 0x44.toByte() && head[3] == 0x46.toByte()) {
        return "application/pdf" to "pdf"
    }
    if (n >= 8 && head[0] == 0x89.toByte() && head[1] == 0x50.toByte() && head[2] == 0x4E.toByte() && head[3] == 0x47.toByte()) {
        return "image/png" to "png"
    }
    if (n >= 3 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) {
        return "image/jpeg" to "jpg"
    }
    if (n >= 6 && head[0] == 0x47.toByte() && head[1] == 0x49.toByte() && head[2] == 0x46.toByte() && head[3] == 0x38.toByte()) {
        return "image/gif" to "gif"
    }
    if (n >= 12 && head[0] == 0x52.toByte() && head[1] == 0x49.toByte() && head[2] == 0x46.toByte() && head[3] == 0x46.toByte()
        && head[8] == 0x57.toByte() && head[9] == 0x45.toByte() && head[10] == 0x42.toByte() && head[11] == 0x50.toByte()) {
        return "image/webp" to "webp"
    }
    if (n >= 3 && head[0] == 0x49.toByte() && head[1] == 0x44.toByte() && head[2] == 0x33.toByte()) {
        return "audio/mpeg" to "mp3"
    }
    if (n >= 2 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()) {
        return "application/zip" to "zip"
    }
    return null
}

// 文件头里没有 0 字节、也没有控制字符（除了换行这些），就当纯文本认
private fun isPlainText(head: ByteArray, n: Int): Boolean {
    if (n <= 0) return false
    for (i in 0 until n) {
        val b = head[i].toInt() and 0xFF
        if (b == 0) return false
        if (b < 0x09) return false
        if (b in 0x0E..0x1F) return false
    }
    return true
}

class DownloadsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adapter: DownloadAdapter
    private var items = listOf<DlItem>()
    private val resolvingIds = mutableSetOf<Long>()
    private val resolveTriedIds = mutableSetOf<Long>()
    private val refreshTask = object : Runnable {
        override fun run() {
            loadDownloads()
            handler.postDelayed(this, 1000)
        }
    }

    // 一条下载记录：uri 是原来的下载链接，失败时用来重试
    private data class DlItem(val id: Long, val name: String, val status: Int, val total: Long, val done: Long, val uri: String?, val displayName: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        applySystemBarInsets(root)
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
        val namePrefs = getSharedPreferences("pocketforge_download_names", Context.MODE_PRIVATE)
        val idCol = cursor.getColumnIndex(DownloadManager.COLUMN_ID)
        val titleCol = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
        val statusCol = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
        val totalCol = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
        val doneCol = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        val uriCol = cursor.getColumnIndex(DownloadManager.COLUMN_URI)
        while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(titleCol) ?: "未命名文件"
            val displayName = namePrefs.getString("dl_$id", null) ?: name
            val status = cursor.getInt(statusCol)
            val total = cursor.getLong(totalCol)
            val done = cursor.getLong(doneCol)
            val uri = if (uriCol >= 0) cursor.getString(uriCol) else null
            newItems.add(DlItem(id, name, status, total, done, uri, displayName))
        }
        cursor.close()
        newItems.reverse()
        // 内容没变就不刷新列表，避免每秒重建把正在点的按钮打断
        if (newItems != items) {
            items = newItems
            adapter.notifyDataSetChanged()
        }
        resolveMissingNames(newItems)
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
            holder.nameView.text = item.displayName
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

    // 列表里 .bin 的名字尽量还原成真名：先问原链接（跟着跳转读文件名），
    // 问不到就认下好的文件头（安装包 / 视频 / 图片 / 文档各有各的记号），
    // 认出来就记下来，下次打开列表直接显示，不用每次都问。
    // 已经下好的 .bin 本来就没有真名可问，只能还原出正确的后缀；
    // 要完整原名就删了重新下一次，新下载的都会直接存真名。
    private fun resolveMissingNames(list: List<DlItem>) {
        for (item in list) {
            if (!item.name.endsWith(".bin", ignoreCase = true)) continue
            if (item.displayName != item.name) continue
            if (resolveTriedIds.contains(item.id) || resolvingIds.contains(item.id)) continue
            resolveTriedIds.add(item.id)
            resolvingIds.add(item.id)
            Thread {
                var resolved: String? = null
                if (!item.uri.isNullOrEmpty()) {
                    try {
                        val guess = resolveDownloadFileName(item.uri, null, null, "", "", "")
                        if (!guess.endsWith(".bin", ignoreCase = true)) resolved = guess
                    } catch (_: Exception) {
                    }
                }
                if (resolved == null && item.status == DownloadManager.STATUS_SUCCESSFUL) {
                    resolved = sniffCompletedName(item)
                }
                resolvingIds.remove(item.id)
                if (resolved != null && resolved != item.name) {
                    getSharedPreferences("pocketforge_download_names", Context.MODE_PRIVATE)
                        .edit().putString("dl_${item.id}", resolved).apply()
                    runOnUiThread { loadDownloads() }
                }
            }.start()
        }
    }

    // 读下好的文件头，认出真实类型就把 .bin 换成对的后缀（比如 .apk / .mp4 / .pdf / .txt）
    private fun sniffCompletedName(item: DlItem): String? {
        return try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val uri = dm.getUriForDownloadedFile(item.id) ?: return null
            var result: String? = null
            contentResolver.openInputStream(uri)?.use { ins ->
                val head = ByteArray(4096)
                val n = ins.read(head)
                if (n > 0) {
                    val kind = detectKindFromHead(head, n)
                    result = if (kind != null) {
                        item.name.substringBeforeLast('.') + "." + kind.second
                    } else if (isPlainText(head, n)) {
                        item.name.substringBeforeLast('.') + ".txt"
                    } else {
                        null
                    }
                }
            }
            result
        } catch (_: Exception) {
            null
        }
    }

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
            .setMessage("确定删除 ${item.displayName} 吗？文件和下载记录都会删掉。")
            .setPositiveButton("删除") { _, _ -> deleteDownload(item) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun deleteDownload(item: DlItem) {
        try {
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.remove(item.id)
            Toast.makeText(this, "已删除 ${item.displayName}", Toast.LENGTH_SHORT).show()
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
        val name = try {
            dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndex(DownloadManager.COLUMN_TITLE)) else null
            }
        } catch (_: Exception) { null } ?: "download"
        // 先读文件头认真实类型，再看名字后缀：两者结合才不会被 .bin 骗。
        // QQ 群文件下载下来常被存成 .bin，系统认不出是安装包 / 视频 / 文档，
        // 就会用二进制查看器打开（黑屏转圈）
        val (head, n) = try {
            contentResolver.openInputStream(uri)?.use { ins ->
                val b = ByteArray(4096)
                val read = ins.read(b)
                b to read
            } ?: (ByteArray(0) to -1)
        } catch (_: Exception) { ByteArray(0) to -1 }
        val lowerName = name.lowercase()
        val kind = if (n > 0) detectKindFromHead(head, n) else null
        // 安装包：名字是 .apk，或名字是 .bin 但文件头是 PK（QQ 群文件下成的 .bin 安装包）
        if (lowerName.endsWith(".apk") || (kind?.second == "apk" && !lowerName.endsWith(".zip"))) {
            if (lowerName.endsWith(".apk")) openApk(uri) else prepareAndInstallApk(uri, name)
            return
        }
        // 视频：名字是 .mp4，或文件头是 ftyp
        if (lowerName.endsWith(".mp4") || kind?.second == "mp4") {
            if (lowerName.endsWith(".mp4")) openVideo(uri) else prepareAndOpenVideo(uri, name)
            return
        }
        // 其他类型：先看名字后缀认 MIME（.txt / .pdf / .jpg / .mp3 这些都行），
        // .bin 或认不出的后缀再看文件头
        val ext = name.substringAfterLast('.', "")
        var mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase())
        var openExt = ext
        if (mime == null || lowerName.endsWith(".bin")) {
            if (kind != null) {
                mime = kind.first
                openExt = kind.second
            } else if (n > 0 && isPlainText(head, n)) {
                mime = "text/plain"
                openExt = "txt"
            }
        }
        if (mime == null) {
            // 实在认不出：按原来的办法直接交给系统选应用打开
            openWithChooser(uri, "*/*")
            return
        }
        // 名字后缀和真实类型对不上（比如 .bin 里是 txt / pdf）：复制一份改成对的后缀再打开，
        // 这样手机上的查看器才能认出来，不会再进二进制查看器黑屏
        if (lowerName.endsWith(".bin") || !lowerName.endsWith(".$openExt")) {
            prepareAndOpenGeneric(uri, name, mime, openExt)
        } else {
            openWithChooser(uri, mime)
        }
    }

    private fun openApk(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            // 安装时不直接跳安装器，弹出系统选择框，让用户自选浏览器或应用来安装；
            // 选择框里再额外加上手机自带的浏览器（系统浏览器默认不认安装包，不加就出不来）
            startActivity(chooserWithSystemBrowser(intent, "选择安装应用", uri, "application/vnd.android.package-archive"))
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
            // 视频也弹出系统选择框，让用户自选播放器；同样加上手机自带的浏览器
            startActivity(chooserWithSystemBrowser(intent, "选择播放器", uri, "video/mp4"))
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

    private fun prepareAndOpenGeneric(uri: Uri, baseName: String, mime: String, ext: String) {
        Toast.makeText(this, "正在准备打开…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val safeName = baseName.substringBeforeLast('.')
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "download" }
                val outFile = File(cacheDir, "$safeName.$ext")
                contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(outFile).use { outs -> ins.copyTo(outs) }
                } ?: throw IllegalStateException("无法读取文件")
                val fileUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
                runOnUiThread { openWithChooser(fileUri, mime) }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this, "准备文件失败", Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }

    // 手机自带的浏览器：先找一加 / OPPO 自带浏览器（com.heytap.browser），
    // 没装再用系统默认浏览器。系统选择框默认只列认这个文件类型的应用，
    // 自带浏览器不认安装包 / 视频，所以要靠 EXTRA_INITIAL_INTENTS 额外加进去。
    private fun findSystemBrowserPackage(): String? {
        val known = listOf(
            "com.heytap.browser", "com.oppo.browser", "com.coloros.browser",
            "com.android.browser", "com.huawei.browser", "com.mi.globalbrowser",
            "com.samsung.android.app.sbrowser", "com.vivo.browser"
        )
        for (pkg in known) {
            try {
                packageManager.getPackageInfo(pkg, 0)
                return pkg
            } catch (_: Exception) { }
        }
        return try {
            val httpIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            packageManager.resolveActivity(httpIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName?.takeIf { it != packageName }
        } catch (_: Exception) { null }
    }

    private fun chooserWithSystemBrowser(intent: Intent, title: String, uri: Uri, mime: String): Intent {
        val chooser = Intent.createChooser(intent, title)
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            val browserPkg = findSystemBrowserPackage() ?: return chooser
            val already = try {
                packageManager.queryIntentActivities(intent, 0).any { it.activityInfo?.packageName == browserPkg }
            } catch (_: Exception) { false }
            if (already) return chooser
            val browserIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                setPackage(browserPkg)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = android.content.ClipData.newUri(contentResolver, "file", uri)
            }
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(browserIntent))
        } catch (_: Exception) { }
        return chooser
    }

    // 通用打开：像浏览器下载管理一样，弹出系统选择框，让用户自选应用打开
    private fun openWithChooser(uri: Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(chooserWithSystemBrowser(intent, "选择打开方式", uri, mime))
        } catch (_: Exception) {
            Toast.makeText(this, "无法打开此文件", Toast.LENGTH_SHORT).show()
        }
    }

}
