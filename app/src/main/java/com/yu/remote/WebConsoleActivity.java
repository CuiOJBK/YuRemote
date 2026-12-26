package com.yu.remote;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 网页控制中心：用 WebView 直接承载设备自带控制台，保留其菜单与全部交互。
 *
 * 安全边界：
 *  - 只允许加载与「后台地址」同源（同 scheme/host/port）的页面，其余一律拦截；
 *  - 关闭文件访问、内容提供器访问、多窗口、混合内容；
 *  - 不注册任何 JavascriptInterface，网页无法回调原生能力。
 *
 * 登录态：控制台本身没有账号体系，状态由设备端维护；这里通过 Cookie + DOM Storage
 * 持久化，使页面内的会话数据在多次打开之间保留。
 */
public class WebConsoleActivity extends Activity {

    private static final String PREFS = "yu_remote";
    private static final String KEY_BASE = "base_url";
    /** 指定浏览器包名，空串表示使用系统默认。 */
    private static final String KEY_BROWSER = "browser_pkg";
    /** 控制中心首页路由（yu-router.js 中的 control/hotkeys）。 */
    private static final String ROUTE = "/#/control/hotkeys";

    private WebView webView;
    /** 方案 A：系统 WebView < 90 时用内置 GeckoView 内核承载控制台。 */
    private FrameLayout wcContainer;
    private GeckoConsole geckoConsole;
    private boolean geckoMode;
    private ProgressBar progress;
    private LinearLayout statePanel;
    private ProgressBar spinner;
    private TextView stateText;
    private TextView retry;
    private TextView openBrowser;
    private TextView hostView;
    private TextView browserButton;

    private String homeUrl;
    /** 首次实际加载的首页地址（含 mDNS 解析后的主机，如 .local → IP）；刷新时复用，避免再次解析/换主机。 */
    private String homeLoadUrl;
    /** 允许源集合：配置主机名与 mDNS 解析后的 IP 都可能成为实际加载源。 */
    private final java.util.Set<String> allowedOrigins = new java.util.HashSet<String>();
    private boolean pageFailed;
    private boolean routeFixed;
    /** 主文档被主动拦截时的提示语；非空表示当前页面不应被任何回调清掉。 */
    private String blockedMessage;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_web_console);
        ThemeKit.applyWindow(this);
        // 重新进入网页控制台 = 重新进入授权流程入口，允许再次同步弹出激活页
        ActivationGate.onAuthorizationFlowReentered();

        MdnsResolver.acquire(this);
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String base = prefs.getString(KEY_BASE, AppConfig.DEFAULT_BASE);
        base = trimTrailingSlash(base);
        homeUrl = base + ROUTE;
        allowedOrigins.add(originOf(base));

        webView = (WebView) findViewById(R.id.wcWebView);
        progress = (ProgressBar) findViewById(R.id.wcProgress);
        statePanel = (LinearLayout) findViewById(R.id.wcStatePanel);
        spinner = (ProgressBar) findViewById(R.id.wcSpinner);
        stateText = (TextView) findViewById(R.id.wcStateText);
        retry = (TextView) findViewById(R.id.wcRetry);
        openBrowser = (TextView) findViewById(R.id.wcOpenBrowser);
        hostView = (TextView) findViewById(R.id.wcHost);
        browserButton = (TextView) findViewById(R.id.wcBrowser);

        hostView.setText(base);

        // 左上角返回：直接退出网页并回到 App 首页，不参与网页历史回退。
        // 硬件返回键仍走 onBackPressed()，保持「先退网页历史」的原有行为。
        findViewById(R.id.wcBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitToHome();
            }
        });
        findViewById(R.id.wcReload).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadHome();
            }
        });
        browserButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBrowserPicker();
            }
        });
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                reloadHome();
            }
        });
        openBrowser.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openInBrowser();
            }
        });

        configureWebView();
        updateBrowserUi();
        if (engineTooOld()) {
            // 内置 GeckoView 内核可用则替换内核，否则退回原来的提示 + 系统浏览器兜底
            if (!startGeckoConsole()) {
                showEngineWarning();
            }
        } else {
            String initialUrl = resolvedUrl();
            homeLoadUrl = initialUrl;
            allowedOrigins.add(originOf(initialUrl));
            load(initialUrl);
        }
    }

    // ------------------------------------------------------------ WebView 配置

    private void configureWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(false);
        s.setLoadWithOverviewMode(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportZoom(true);
        s.setTextZoom(100);

        // 安全：关闭本地资源与跨应用访问
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        if (Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            s.setSafeBrowsingEnabled(true);
        }

        CookieManager.getInstance().setAcceptCookie(true);
        webView.setBackgroundColor(ThemeKit.color(this, R.attr.yu_bg));

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage msg) {
                android.util.Log.i("WebConsole", msg.messageLevel() + " @ "
                        + msg.sourceId() + ":" + msg.lineNumber() + " " + msg.message());
                return true;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setVisibility(View.VISIBLE);
                progress.setProgress(newProgress);
                if (newProgress >= 100) {
                    progress.setVisibility(View.GONE);
                }
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && request.isForMainFrame()) {
                    return interceptMainDocument(request);
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl() == null ? "" : request.getUrl().toString());
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                pageFailed = false;
                routeFixed = false;
                if (blockedMessage != null) {
                    // 主文档已被拦截，WebView 接着自己发起的请求必然被 shouldOverrideUrlLoading 拦回，
                    // 这里保持提示，避免闪一下加载态再变黑屏。
                    showError(blockedMessage);
                    return;
                }
                showLoading("正在加载控制台…");
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.GONE);
                if (blockedMessage != null) {
                    showError(blockedMessage);
                    return;
                }
                if (!pageFailed) {
                    hideStatePanel();
                }
                applyRouteFix();
                syncConsoleTheme();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    pageFailed = true;
                    showError("无法打开控制台：" + describe(error));
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                pageFailed = true;
                showError("无法打开控制台：" + safe(description));
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            android.webkit.WebResourceResponse response) {
                if (request != null && request.isForMainFrame() && response != null
                        && response.getStatusCode() >= 400) {
                    pageFailed = true;
                    showError("控制台返回 HTTP " + response.getStatusCode()
                            + "，请确认设备端服务是否正常。");
                }
            }
        });
    }

    /** 只放行同源 http(s) 页面，其余一律拦截。 */
    private boolean handleUrl(String url) {
        if (url == null || url.isEmpty()) {
            return true;
        }
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            toast("已阻止非网页地址");
            return true;
        }
        String target = originOf(url);
        if (!allowedOrigins.contains(target)) {
            toast("已阻止跳转到外部地址：" + uri.getHost());
            return true;
        }
        return false;
    }

    /**
     * 内嵌控制台是设备端页面，明暗由它自己的 data-theme 控制。
     * APP 切到浅色时把页面同步成浅色，避免浅色外壳里嵌一块深色；
     * 只改当前文档，不写 localStorage，用户在网页里自己选的主题不会被覆盖。
     */
    private void syncConsoleTheme() {
        if (webView == null || !ThemeKit.isLight(this)) {
            return;
        }
        String js = "(function(){try{document.documentElement.dataset.theme='light';}catch(e){}})();";
        webView.evaluateJavascript(js, null);
    }

    /**
     * 控制台的 activatePage() 在 app.js 末尾才挂到 window 上，而路由器只在启动时等 1.5 秒，
     * 深链接经常因此停在默认页。这里等页面真正就绪后，按 data-yu-route 补点一次导航按钮。
     */
    private void applyRouteFix() {
        if (routeFixed || webView == null) {
            return;
        }
        routeFixed = true;
        // 页面自己的 activatePage()/路由器维护 state.activePageId、许可证锁和页面副作用。
        // 这里只等页面就绪后补发一次 hashchange，让 yu-router.js 走正常导航流程，
        // 不再直接改 class/dataset，避免出现 DOM 与前端状态不一致。
        String js = "(function(){var want='control/hotkeys',n=0;"
                + "(function tick(){"
                + "if(typeof window.activatePage==='function'){"
                + "if(window.location.hash!=='#/'+want){window.location.hash='#/'+want;}"
                + "window.dispatchEvent(new Event('hashchange'));"
                + "return;}"
                + "if(n++<40){setTimeout(tick,200);}"
                + "})();})();";
        webView.evaluateJavascript(js, null);
    }

    /**
     * 控制台的 activatePage() 在 app.js 末尾才挂到 window 上，而路由器只在启动时等 1.5 秒，
     * 深链接经常因此停在默认页。这里等页面真正就绪后，按 data-yu-route 补点一次导航按钮。
     */

    /**
     * 设备自带 WebView 为 Chromium 83，控制台用到 replaceChildren(86+)、replaceAll(85+)、
     * Array.at(92+) 等新 API，会直接抛异常导致导航渲染失败。这里在主文档里注入 polyfill。
     */
    private static final String POLYFILL = "<script>(function(){"
            + "var E=window.Element&&Element.prototype;"
            + "if(E&&!E.replaceChildren)E.replaceChildren=function(){var a=arguments;"
            + "while(this.firstChild)this.removeChild(this.firstChild);"
            + "for(var i=0;i<a.length;i++){var n=a[i];this.appendChild(n&&n.nodeType?n:document.createTextNode(String(n)));}};"
            + "if(!String.prototype.replaceAll)String.prototype.replaceAll=function(s,r){"
            + "if(s instanceof RegExp)return this.replace(s,r);return this.split(String(s)).join(String(r));};"
            + "if(!Array.prototype.at)Array.prototype.at=function(i){i=Math.trunc(i)||0;if(i<0)i+=this.length;return this[i];};"
            + "if(!Object.hasOwn)Object.hasOwn=function(o,k){return Object.prototype.hasOwnProperty.call(o,k);};"
            + "if(!window.structuredClone)window.structuredClone=function(v){return JSON.parse(JSON.stringify(v));};"
            + "console.log('WPOLY ready');"
            + "})();</script>";

    /** 主文档最大跟随跳转次数，超过即拒绝。 */
    private static final int MAX_MAIN_DOCUMENT_REDIRECTS = 3;
    /** 主文档最大字节数，防止异常响应占满内存。 */
    private static final int MAX_MAIN_DOCUMENT_BYTES = 8 * 1024 * 1024;

    /** 主文档请求：取回 HTML 后插入 polyfill 再交给 WebView。 */
    private WebResourceResponse interceptMainDocument(WebResourceRequest request) {
        String url = request.getUrl() == null ? "" : request.getUrl().toString();
        java.net.HttpURLConnection conn = null;
        try {
            String currentUrl = url;
            for (int hop = 0; hop <= MAX_MAIN_DOCUMENT_REDIRECTS; hop++) {
                // 每一跳都重新校验同源，禁止把外部页面伪装成设备源返回给 WebView。
                if (!handleUrlAllow(currentUrl)) {
                    return blockPage("页面跳转到了非设备地址，已拦截：" + hostOf(currentUrl));
                }
                conn = (java.net.HttpURLConnection) new java.net.URL(currentUrl).openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Accept-Encoding", "identity");
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.trim().isEmpty()) {
                        return null;
                    }
                    currentUrl = new java.net.URL(new java.net.URL(currentUrl), location.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) {
                    return blockPage("控制台返回 HTTP " + code + "，已停止加载");
                }
                byte[] document = readAllLimited(conn.getInputStream(), MAX_MAIN_DOCUMENT_BYTES);
                String html = new String(document, "UTF-8");
                String lower = html.toLowerCase();
                int head = lower.indexOf("<head");
                int insertAt = -1;
                if (head >= 0) {
                    insertAt = lower.indexOf('>', head);
                    if (insertAt > 0) {
                        insertAt += 1;
                    }
                }
                if (insertAt > 0) {
                    html = html.substring(0, insertAt) + POLYFILL + html.substring(insertAt);
                } else {
                    html = POLYFILL + html;
                }
                java.io.ByteArrayInputStream out =
                        new java.io.ByteArrayInputStream(html.getBytes("UTF-8"));
                java.util.Map<String, String> headers = new java.util.HashMap<String, String>();
                headers.put("Cache-Control", "no-cache");
                return new WebResourceResponse("text/html", "utf-8", 200, "OK", headers, out);
            }
            android.util.Log.w("WebConsole", "too many redirects for main document: " + url);
            return blockPage("跳转次数过多，已拦截");
        } catch (Exception e) {
            android.util.Log.w("WebConsole", "intercept failed: " + e);
            String msg = e.getMessage();
            return blockPage(msg != null && msg.contains("too large")
                    ? "页面超过 8MB，已停止加载" : "无法读取控制台页面，已停止加载");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /**
     * 拦截后给出明确提示：直接返回 null 会让 WebView 自己再请求一次，
     * 跳转被 shouldOverrideUrlLoading 拦下后就是一片黑屏，用户不知道发生了什么。
     */
    private WebResourceResponse blockPage(final String message) {
        blockedMessage = message;
        if (webView != null) {
            webView.post(new Runnable() {
                @Override
                public void run() {
                    showError(message);
                }
            });
        }
        return null;
    }

    /** 读取主文档并限制大小，流一定关闭。 */
    private static byte[] readAllLimited(java.io.InputStream in, int limit) throws java.io.IOException {
        try (java.io.InputStream stream = in;
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) != -1) {
                if (out.size() + n > limit) {
                    throw new java.io.IOException("main document too large");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String hostOf(String url) {
        try {
            String host = Uri.parse(url).getHost();
            return host == null ? url : host;
        } catch (Exception e) {
            return url;
        }
    }

    private boolean handleUrlAllow(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return false;
        }
        return allowedOrigins.contains(originOf(url));
    }

    // ------------------------------------------------------------ GeckoView 内核（方案 A）

    /**
     * 系统 WebView 太旧（Chromium < 90）时启用内置 GeckoView。
     * 只在 API>=26 且 APK 确实打包了 GeckoView 类时返回 true。
     */
    private boolean startGeckoConsole() {
        if (Build.VERSION.SDK_INT < 26) {
            return false;
        }
        try {
            Class.forName("org.mozilla.geckoview.GeckoView");
        } catch (Throwable t) {
            return false;
        }
        try {
            wcContainer = (FrameLayout) findViewById(R.id.wcContainer);
            geckoConsole = new GeckoConsole(this, wcContainer, geckoListener);
            geckoMode = true;
            webView.setVisibility(View.GONE);
            String initialUrl = resolvedUrl();
            homeLoadUrl = initialUrl;
            allowedOrigins.add(originOf(initialUrl));
            load(initialUrl);
            return true;
        } catch (Throwable t) {
            android.util.Log.w("WebConsole", "GeckoView init failed: " + t);
            geckoConsole = null;
            geckoMode = false;
            if (webView != null) {
                webView.setVisibility(View.VISIBLE);
            }
            return false;
        }
    }

    private final GeckoConsole.Listener geckoListener = new GeckoConsole.Listener() {
        @Override
        public boolean isAllowedUrl(String url) {
            return handleUrlAllow(url);
        }

        @Override
        public void onPageStart(String url) {
            android.util.Log.w("GeckoBridge", "pageStart " + url);
            pageFailed = false;
            blockedMessage = null;
            showLoading("正在加载控制台…");
        }

        @Override
        public void onProgress(int value) {
            progress.setVisibility(value >= 100 ? View.GONE : View.VISIBLE);
            progress.setProgress(value);
        }

        @Override
        public void onPageFinished(boolean success) {
            android.util.Log.w("GeckoBridge", "pageStop success=" + success + " pageFailed=" + pageFailed);
            progress.setVisibility(View.GONE);
            if (success && !pageFailed) {
                hideStatePanel();
            }
        }

        @Override
        public void onLocation(String url) {
            checkConsoleActivation(url, null);
        }

        @Override
        public void onTitle(String title) {
            checkConsoleActivation(null, title);
        }

        @Override
        public void onError(String message) {
            android.util.Log.w("GeckoBridge", "pageError " + message);
            pageFailed = true;
            showError("无法打开控制台：" + message);
        }

        @Override
        public void onBlocked(String url) {
            toast("已阻止跳转到外部地址：" + hostOf(url));
        }
    };

    /**
     * 网页端「需要输入激活码的授权流程」出现时拉起原生激活页。
     * GeckoView 162 没有 evaluateJS，改为事件驱动（与旧 WebView JS 轮询等价）：
     *   redirectToActivationPage() 会把地址跳到 ?activation=1 并把 title 设为「设备激活」。
     */
    private void checkConsoleActivation(String url, String title) {
        boolean gate = (url != null && url.contains("activation=1"))
                || (title != null && "设备激活".equals(title));
        if (!gate) {
            return;
        }
        if (ActivationGate.mayPrompt()) {
            Intent intent = new Intent(WebConsoleActivity.this, LicenseActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(intent);
        }
    }

    // ------------------------------------------------------------ 加载状态

    private void load(String url) {
        blockedMessage = null;
        pageFailed = false;
        retry.setVisibility(View.GONE);
        openBrowser.setVisibility(View.GONE);
        spinner.setVisibility(View.VISIBLE);
        showLoading("正在加载控制台…");
        if (geckoMode && geckoConsole != null) {
            geckoConsole.load(url);
        } else {
            webView.loadUrl(url);
        }
    }

    private void reloadHome() {
        if (geckoMode && geckoConsole != null) {
            // GeckoView 162 对同址刷新不会重新派发 onPageStart/onPageStop（loadUri 同址被当作无操作，
            // reload() 只回调 LocationChange），加载面板无法收尾；重建 Activity 重新创建 GeckoSession 走完整加载流程。
            recreate();
            return;
        }
        if (webView == null) {
            return;
        }
        load(homeLoadUrl == null || homeLoadUrl.isEmpty() ? homeUrl : homeLoadUrl);
    }

    private void showLoading(String message) {
        statePanel.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.VISIBLE);
        stateText.setText(message);
    }

    private void showError(String message) {
        statePanel.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.GONE);
        stateText.setText(message);
        retry.setVisibility(View.VISIBLE);
        openBrowser.setVisibility(View.VISIBLE);
    }

    private void hideStatePanel() {
        statePanel.setVisibility(View.GONE);
    }

    /** 关闭网页控制中心，确保回到 App 首页（复用已有实例）。 */
    private void exitToHome() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (geckoMode && geckoConsole != null) {
            if (geckoConsole.canGoBack()) {
                geckoConsole.goBack();
                return;
            }
            super.onBackPressed();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    private final Handler licenseWatchHandler = new Handler(Looper.getMainLooper());
    private boolean licenseWatchRunning;

    /**
     * 网页端「需要输入激活码的授权流程」出现时同步拉起原生激活页，轮询 1s。
     * 信号取控制台的真实行为（app.js redirectToActivationPage）：
     *   跳转 ?activation=1 激活页路由 / document.title 变「设备激活」；
     *   license-locked class 仅作兼容保留（旧分支才写这个 class）。
     */
    private final Runnable licenseWatchTask = new Runnable() {
        @Override
        public void run() {
            if (webView == null || isFinishing() || !licenseWatchRunning) {
                return;
            }
            webView.evaluateJavascript(
                    "(function(){try{var gate=/[?&]activation=1/.test(location.search)||document.title==='\\u8bbe\\u5907\\u6fc0\\u6d3b'||(document.body&&document.body.classList.contains('license-locked'));return gate?'1':'0';}catch(e){return '0';}})();",
                    new android.webkit.ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (isFinishing() || !licenseWatchRunning) {
                                return;
                            }
                            if ("\"1\"".equals(value) && ActivationGate.mayPrompt()) {
                                Intent intent = new Intent(WebConsoleActivity.this, LicenseActivity.class);
                                intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                startActivity(intent);
                            }
                            licenseWatchHandler.postDelayed(licenseWatchTask, 1000);
                        }
                    });
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        if (geckoMode && geckoConsole != null) {
            geckoConsole.setActive(true);
        } else {
            licenseWatchRunning = true;
            licenseWatchHandler.removeCallbacks(licenseWatchTask);
            licenseWatchHandler.post(licenseWatchTask);
        }
        if (webView != null) {
            webView.onResume();
        }
    }

    @Override
    protected void onPause() {
        licenseWatchRunning = false;
        licenseWatchHandler.removeCallbacks(licenseWatchTask);
        if (geckoMode && geckoConsole != null) {
            geckoConsole.setActive(false);
        }
        if (webView != null) {
            webView.onPause();
        }
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        MdnsResolver.release();
        if (geckoConsole != null) {
            geckoConsole.destroy();
            geckoConsole = null;
        }
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) {
                parent.removeView(webView);
            }
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }



    /**
     * 系统浏览器只认系统 DNS，解析不了 .local；这里先用 mDNS 换成 IP 再交出去，
     * 避免外部浏览器打开一个打不开的主机名。
     */
    private String resolvedUrl() {
        try {
            Uri u = Uri.parse(homeUrl);
            String host = u.getHost() == null ? "" : u.getHost();
            android.util.Log.i("WebConsole", "WURL probe home=" + homeUrl + " host=" + host
                    + " lastGood=" + getSharedPreferences(PREFS, MODE_PRIVATE).getString("last_good_base", "-"));
            if (!host.endsWith(".local")) {
                return homeUrl;
            }
            java.net.InetAddress addr = MdnsResolver.resolve(host, 1500);
            if (addr != null && addr.getHostAddress() != null) {
                return homeUrl.replace(host, addr.getHostAddress());
            }
            // mDNS 失败时退回主界面记录的上次可用地址（通常是 IP，系统浏览器能直接访问）
            String lastGood = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString("last_good_base", "");
            if (!lastGood.isEmpty()) {
                String lastHost = Uri.parse(lastGood).getHost();
                if (lastHost != null && !lastHost.isEmpty() && !lastHost.endsWith(".local")) {
                    return homeUrl.replace(host, lastHost);
                }
            }
        } catch (Exception ignored) {
            // 解析失败就用原始地址，交给浏览器自己处理
        }
        return homeUrl;
    }

    // ------------------------------------------------------------ 浏览器选择

    private String browserPackage() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_BROWSER, "");
    }

    private void setBrowserPackage(String pkg) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_BROWSER, pkg).apply();
        updateBrowserUi();
    }

    private void updateBrowserUi() {
        if (browserButton == null || openBrowser == null) {
            return;
        }
        String pkg = browserPackage();
        if (pkg.isEmpty()) {
            browserButton.setText("浏览器：系统默认");
            browserButton.setTextColor(color(R.attr.yu_text_secondary));
            openBrowser.setText("用系统浏览器打开");
            return;
        }
        String label = displayNameOf(pkg);
        boolean available = isInstalled(pkg);
        browserButton.setText("浏览器：" + (available ? label : "已失效"));
        browserButton.setTextColor(color(available ? R.attr.yu_accent : R.attr.yu_danger));
        openBrowser.setText("用「" + (available ? label : "系统浏览器") + "」打开");
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception e) {
            return false;
        }
    }


    /** 应用标签过于笼统（如就叫「浏览器」）时改用完整包名，避免「浏览器：浏览器」。 */
    private String displayNameOf(String pkg) {
        String label = labelOf(pkg);
        if ("浏览器".equals(label.trim()) || "Browser".equalsIgnoreCase(label.trim())) {
            return pkg;
        }
        return label;
    }

    private String labelOf(String pkg) {
        try {
            android.content.pm.ApplicationInfo info =
                    getPackageManager().getApplicationInfo(pkg, 0);
            return String.valueOf(getPackageManager().getApplicationLabel(info));
        } catch (Exception e) {
            return pkg;
        }
    }

    /** 收集能打开 http 的浏览器（按包名去重）。 */
    private List<android.content.pm.ResolveInfo> resolveBrowsers() {
        Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com"));
        List<android.content.pm.ResolveInfo> raw = getPackageManager()
                .queryIntentActivities(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        List<android.content.pm.ResolveInfo> out = new ArrayList<android.content.pm.ResolveInfo>();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<String>();
        for (android.content.pm.ResolveInfo ri : raw) {
            String pkg = ri.activityInfo == null ? null : ri.activityInfo.packageName;
            if (pkg == null || pkg.equals(getPackageName()) || !seen.add(pkg)) {
                continue;
            }
            out.add(ri);
        }
        return out;
    }

    private void openInBrowser() {
        String pkg = browserPackage();
        if (!pkg.isEmpty()) {
            if (!isInstalled(pkg)) {
                setBrowserPackage("");
                toast("指定的浏览器已卸载，已回退到系统默认浏览器");
            } else {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(resolvedUrl()));
                intent.setPackage(pkg);
                try {
                    startActivity(intent);
                    return;
                } catch (Exception e) {
                    setBrowserPackage("");
                    toast("「" + labelOf(pkg) + "」无法打开网页，已回退到系统默认浏览器");
                }
            }
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(resolvedUrl())));
        } catch (Exception e) {
            toast("设备上没有可用的浏览器，请先安装一个");
        }
    }

    private void showBrowserPicker() {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundResource(R.drawable.bg_card);
        int pad = dp(16);
        box.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("选择打开方式");
        title.setTextSize(15);
        title.setTextColor(color(R.attr.yu_text_primary));
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        box.addView(title);

        TextView hint = new TextView(this);
        hint.setText("选定后作为默认，下次直接用它打开；选「系统默认」恢复原行为。");
        hint.setTextSize(11);
        hint.setTextColor(color(R.attr.yu_text_secondary));
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.topMargin = dp(4);
        box.addView(hint, hintLp);

        String current = browserPackage();
        box.addView(browserRow(dialog, "", "系统默认", "交给系统的默认浏览器", current.isEmpty()));

        List<android.content.pm.ResolveInfo> list = resolveBrowsers();
        for (android.content.pm.ResolveInfo ri : list) {
            final String pkg = ri.activityInfo.packageName;
            String label = String.valueOf(ri.loadLabel(getPackageManager()));
            box.addView(browserRow(dialog, pkg, label, pkg, pkg.equals(current)));
        }
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("设备上没有检测到可用的浏览器");
            empty.setTextSize(12);
            empty.setTextColor(color(R.attr.yu_text_secondary));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(12);
            box.addView(empty, lp);
        }

        dialog.setContentView(box);
        dialog.show();
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            WindowManager.LayoutParams params = w.getAttributes();
            params.dimAmount = 0.6f;
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setAttributes(params);
            w.setLayout((int) (getResources().getDisplayMetrics().widthPixels * 0.88f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    private View browserRow(final Dialog dialog, final String pkg, String label,
                            String subtitle, boolean selected) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_button_ghost);
        int v = dp(10);
        row.setPadding(dp(12), v, dp(12), v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = new TextView(this);
        name.setText(label);
        name.setTextSize(13);
        name.setTextColor(color(selected ? R.attr.yu_accent : R.attr.yu_text_primary));
        texts.addView(name);
        if (!subtitle.isEmpty()) {
            TextView sub = new TextView(this);
            sub.setText(subtitle);
            sub.setTextSize(10);
            sub.setTextColor(color(R.attr.yu_text_hint));
            texts.addView(sub);
        }
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (selected) {
            TextView mark = new TextView(this);
            mark.setText("● 当前");
            mark.setTextSize(11);
            mark.setTextColor(color(R.attr.yu_accent));
            row.addView(mark);
        }

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setBrowserPackage(pkg);
                dialog.dismiss();
                toast(pkg.isEmpty() ? "已设为系统默认浏览器" : "已设为「" + labelOf(pkg) + "」");
            }
        });
        return row;
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private int color(int attr) {
        return ThemeKit.color(this, attr);
    }

    // ------------------------------------------------------------ 工具

    private static String trimTrailingSlash(String url) {
        String u = url == null ? AppConfig.DEFAULT_BASE : url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    /** 取 scheme://host:port，用于同源判定。 */
    private static String originOf(String url) {
        try {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme() == null ? "http" : uri.getScheme().toLowerCase();
            String host = uri.getHost() == null ? "" : uri.getHost();
            int port = uri.getPort();
            if (port < 0) {
                port = "https".equals(scheme) ? 443 : 80;
            }
            return scheme + "://" + host + ":" + port;
        } catch (Exception e) {
            return "";
        }
    }

    private static String describe(WebResourceError error) {
        if (error == null) {
            return "网络错误";
        }
        CharSequence d = error.getDescription();
        int code = error.getErrorCode();
        String text = d == null ? "" : d.toString();
        if (code == -6) {
            return "无法解析设备地址（" + text + "）";
        }
        if (code == -8 || code == -7) {
            return "连接超时，设备可能未开机或在其他网段";
        }
        if (code == -2) {
            return "主机不可达（" + text + "）";
        }
        return text.isEmpty() ? ("错误码 " + code) : text;
    }

    private static String safe(String value) {
        return value == null || value.isEmpty() ? "网络错误" : value;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
    /** 控制台（v2.410）用到 ES2021 语法，Chromium < 90 会整包解析失败。 */
    private int chromiumMajor() {
        try {
            String ua = webView.getSettings().getUserAgentString();
            int i = ua.indexOf("Chrome/");
            if (i < 0) {
                return 0;
            }
            String rest = ua.substring(i + 7);
            int dot = rest.indexOf('.');
            return Integer.parseInt(dot > 0 ? rest.substring(0, dot) : rest);
        } catch (Exception e) {
            return 0;
        }
    }

    private boolean engineTooOld() {
        int major = chromiumMajor();
        return major > 0 && major < 90;
    }

    private void showEngineWarning() {
        progress.setVisibility(View.GONE);
        statePanel.setVisibility(View.VISIBLE);
        spinner.setVisibility(View.GONE);
        stateText.setText("本机 WebView 内核为 Chromium " + chromiumMajor()
                + "，控制台需要 90 以上。\n页面可以加载，但菜单与操作会失效。\n"
                + "建议用系统浏览器打开，或先更新「Android System WebView」。");
        retry.setText("仍要尝试加载");
        retry.setVisibility(View.VISIBLE);
        openBrowser.setVisibility(View.VISIBLE);
    }

}