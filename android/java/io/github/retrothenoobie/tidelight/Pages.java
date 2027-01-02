package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Message;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.webkit.GeolocationPermissions;
import android.webkit.HttpAuthHandler;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebIconDatabase;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;

/** Makes the WebViews: their settings, and what they may ask of the browser. */
final class Pages {
    private static final java.util.Set<String> WATCHED = new java.util.HashSet<>();

    private Pages() {}

    @SuppressLint("SetJavaScriptEnabled")
    static WebView make(BrowserActivity browser, Tab tab) {
        WebView web = new WebView(browser) {
            @Override
            public InputConnection onCreateInputConnection(EditorInfo info) {
                InputConnection keys = super.onCreateInputConnection(info);
                // The person is in a field of the page. What they type must not get lost.
                if (keys != null && info.inputType != 0) tab.typed = true;
                return keys;
            }
        };
        String jar = App.isPrivate ? "" : Core.jar();
        if (!Engine.setProfile(web, jar)) {
            // An update of the WebView can't take it away, but a switch to another one could.
            web.destroy();
            return null;
        }
        watchWorkers(jar);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        applySettings(web, tab.url);
        applyDesktop(web, tab.desktop);
        applyScripts(web, tab);
        if (tab.muted) Engine.mute(web, true);
        if (App.isPrivate) s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        // No background of our own: pages that name no colours count on black text being readable.
        web.setWebViewClient(new Client(browser, tab));
        web.setWebChromeClient(new Chrome(browser, tab));
        web.setDownloadListener((url, agent, disposition, type, length) ->
                browser.downloads.offer(tab, url, agent, disposition, type, length));
        web.setOnLongClickListener(v -> browser.longPress(tab));
        return web;
    }

    /** The scripts of Tidelight for the start of every page, as the settings are now. */
    static void applyScripts(WebView web, Tab tab) {
        if (tab.startScripts != null) tab.startScripts.run();
        tab.startScripts = Engine.atStart(web, Core.startScript());
    }

    static void applySettings(WebView web, String url) {
        String own = Core.siteValue(url, "zoom");
        try {
            web.getSettings().setTextZoom(Integer.parseInt(own.isEmpty() ? Core.get("zoom", "100") : own));
        } catch (NumberFormatException e) {
            web.getSettings().setTextZoom(100);
        }
        String shade = Core.siteValue(url, "dark");
        boolean darken = shade.isEmpty() ? Core.get("webdark", "0").equals("1") : shade.equals("1");
        // Since Android 13 this does nothing under a light theme; before, the theme has to be asked.
        if (Build.VERSION.SDK_INT >= 33) {
            web.getSettings().setAlgorithmicDarkeningAllowed(darken);
        } else if (Build.VERSION.SDK_INT >= 29) {
            boolean night = ((BrowserActivity) web.getContext()).ui.dark;
            web.getSettings().setForceDark(darken && night ? WebSettings.FORCE_DARK_ON : night ? WebSettings.FORCE_DARK_AUTO : WebSettings.FORCE_DARK_OFF);
        }
        if (Build.VERSION.SDK_INT >= 26) web.getSettings().setSafeBrowsingEnabled(!Core.get("safe", "1").equals("0"));
    }

    /**
     * Says to websites what this is: the engine of Chrome, without the marks of an app that only
     * shows a page inside itself, which make some websites refuse to work.
     */
    static void applyDesktop(WebView web, boolean desktop) {
        // Like Chrome: no name of the phone, and only the first number of the version.
        String agent = WebSettings.getDefaultUserAgent(web.getContext()).replace("Version/4.0 ", "")
                .replaceFirst("\\([^)]*\\)", "(Linux; Android 10; K)").replaceFirst("(Chrome/\\d+)[.\\d]*", "$1.0.0.0");
        if (desktop) agent = agent.replaceFirst("\\([^)]*\\)", "(X11; Linux x86_64)").replace(" Mobile ", " ");
        web.getSettings().setUserAgentString(agent);
    }

    /** Opens an address, and says that the person doesn't want to be followed. `from` is the page with the link. */
    static void open(WebView web, String url, String from) {
        Map<String, String> headers = new HashMap<>();
        if (Core.protects("gpc")) headers.put("Sec-GPC", "1");
        if (Core.protects("dnt")) headers.put("DNT", "1");
        Uri origin = Uri.parse(from);
        // As browsers do it: the site, without the page, and nothing at all from https to http.
        if (origin.getHost() != null && !Core.protects("referrer") && (url.startsWith("https:") || "http".equals(origin.getScheme()))) {
            headers.put("Referer", origin.getScheme() + "://" + origin.getEncodedAuthority().replaceFirst(".*@", "") + "/");
        }
        web.loadUrl(url, headers);
    }

    /** Requests of the workers that websites leave running don't pass through the page. */
    private static void watchWorkers(String jar) {
        if (!WATCHED.add(jar)) return;
        // Since Android 4.3 this only says that icons of sites are wanted.
        WebIconDatabase.getInstance().open(App.context.getCacheDir().getPath());
        ServiceWorkerController workers = Engine.workers(jar);
        workers.getServiceWorkerWebSettings().setAllowFileAccess(false);
        workers.getServiceWorkerWebSettings().setAllowContentAccess(false);
        workers.setServiceWorkerClient(new ServiceWorkerClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                return blocks(header(request, "Referer"), request) ? nothing() : null;
            }
        });
    }

    private static String header(WebResourceRequest request, String name) {
        Map<String, String> all = request.getRequestHeaders();
        if (all != null) for (Map.Entry<String, String> each : all.entrySet()) if (each.getKey().equalsIgnoreCase(name)) return each.getValue();
        return "";
    }

    private static boolean blocks(String page, WebResourceRequest request) {
        return Core.shouldBlock(page, request.getUrl().toString(), header(request, "Accept"), header(request, "Sec-Fetch-Dest"));
    }

    private static WebResourceResponse nothing() {
        WebResourceResponse answer = new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
        answer.setStatusCodeAndReasonPhrase(403, "Blocked by Tidelight");
        return answer;
    }

    static String afterScheme(String url) {
        return url.substring(url.indexOf(':') + 1);
    }

    private static final class Client extends WebViewClient {
        private final BrowserActivity browser;
        private final Tab tab;
        /** The page being opened, known before it has an answer. Used on other threads. */
        private volatile String opening = "";

        Client(BrowserActivity browser, Tab tab) {
            this.browser = browser;
            this.tab = tab;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (request.isForMainFrame()) {
                opening = url;
                tab.blocked.set(0);
                return null;
            }
            if (!blocks(tab.url, request)) return null;
            tab.blocked.incrementAndGet();
            return nothing();
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            String kind = Core.classify(url);
            if (kind.equals("web")) {
                if (!request.isForMainFrame()) return false;
                String to = Core.gate(url, request.isRedirect());
                if (to.isEmpty()) {
                    unencrypted(url);
                    return true;
                }
                opening = to;
                if (to.equals(url)) return false;
                open(view, to, tab.url);
                return true;
            }
            // A frame inside the page may only ask after a tap.
            if (kind.equals("external") && (request.isForMainFrame() || request.hasGesture())) browser.askToLeave(tab, url);
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap icon) {
            if (view != tab.web) return;
            tab.url = url;
            tab.loading = true;
            tab.names.clear();
            tab.typed = false;
            applySettings(view, url);
            if (!Engine.hasStartScripts()) run(view, Core.startScript());
            run(view, Core.hideOn(url));
            browser.changed(tab);
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            if (view != tab.web) return;
            // Once more: the first time may have been too early for the page.
            run(view, Core.hideOn(url));
            hideNames(view);
            // The engine's own error page comes under https, also when the warning is about the http address.
            if (tab.failure == null || afterScheme(url).equals(afterScheme(tab.failedUrl))) return;
            tab.failure = null;
            browser.changed(tab);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (view != tab.web) return;
            tab.loading = false;
            hideNames(view);
            browser.panels.machine.settled(tab);
            // For what the page adds later.
            for (int wait : new int[] {1500, 5000}) view.postDelayed(() -> hideNames(view), wait);
            browser.changed(tab);
        }

        private void run(WebView view, String script) {
            if (!script.isEmpty()) view.evaluateJavascript(script, null);
        }

        /** The lists have thousands of names for ads. Only those that the page has are looked up. */
        private void hideNames(WebView view) {
            if (view != tab.web || Core.get("block", "1").equals("0") || Core.get("hide", "1").equals("0")) return;
            String page = tab.url;
            view.evaluateJavascript(Core.NAMES, answer -> {
                if (view != tab.web || !page.equals(tab.url) || answer == null || answer.equals("null")) return;
                List<String> names = new ArrayList<>();
                try {
                    for (String name : new JSONArray("[" + answer + "]").getString(0).split("\n")) {
                        if (name.length() > 1 && tab.names.add(name)) names.add(name);
                    }
                } catch (JSONException e) {
                    return;
                }
                if (!names.isEmpty()) run(view, Core.hideNamed(page, names));
            });
        }

        /** Also called when a page changes its address without loading another. */
        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            if (view != tab.web || tab.failure != null) return;
            tab.url = url;
            if (!isReload) Core.visit(url, "");
            browser.changed(tab);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (view != tab.web || !request.isForMainFrame()) return;
            tab.checkable = error.getErrorCode() != ERROR_UNSAFE_RESOURCE && error.getErrorCode() != ERROR_REDIRECT_LOOP;
            String text;
            switch (error.getErrorCode()) {
                case ERROR_HOST_LOOKUP:
                    text = t("The site was not found. Check the address for typing mistakes, and check that you are connected to the internet.");
                    break;
                case ERROR_CONNECT:
                case ERROR_IO:
                case ERROR_TIMEOUT:
                    text = t("The site did not answer. It may be down, or your internet connection may be weak.");
                    break;
                case ERROR_FAILED_SSL_HANDSHAKE:
                    notSafe(request.getUrl().toString());
                    return;
                case ERROR_REDIRECT_LOOP:
                    text = t("The site keeps sending you around in circles. Deleting cookies in Settings may help.");
                    break;
                case ERROR_UNSAFE_RESOURCE:
                    fail(request.getUrl().toString(), t("Dangerous site"), t("This site is known for tricks or harmful files, so it was not opened."));
                    return;
                default:
                    text = t("Something went wrong on the way") + " (" + error.getDescription() + ").";
            }
            fail(request.getUrl().toString(), t("This page didn't open"), text);
        }

        private void notSafe(String url) {
            fail(url, t("This connection is not safe"), t("The site could not prove who it is, so someone else may be listening or pretending to be it. "
                    + "Tidelight did not open the page. Also check that the date and time of your phone are right."));
            if (tab.failure != null && url.equals(tab.failedUrl)) tab.unsafe = true;
            browser.changed(tab);
        }

        /** Never goes on. Parts of a page are left out, and a whole page is replaced by an explanation. */
        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            handler.cancel();
            if (view != tab.web) return;
            tab.checkable = true;
            // Without the scheme, because the engine itself may have changed http to https.
            if (afterScheme(error.getUrl()).equals(afterScheme(opening))) notSafe(error.getUrl());
        }

        /** A site that Tidelight wanted over https and that only works without. */
        private void unencrypted(String url) {
            fail(url, t("No encrypted connection"), t("This site doesn't seem to offer one. Without it, others on the way can read and change "
                    + "what you see and type. You chose to be asked."), t("Open it without encryption"), url);
        }

        private void fail(String url, String... failure) {
            String plain = Core.downgrade(url);
            if (!plain.isEmpty() && failure.length == 2) {
                unencrypted(plain);
                return;
            }
            tab.failure = failure;
            tab.unsafe = false;
            tab.failedUrl = url;
            tab.url = url;
            tab.title = "";
            tab.loading = false;
            browser.changed(tab);
        }

        @Override
        public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler handler, String host, String realm) {
            browser.askForPassword(tab, handler, host);
        }

        /** The engine of the page ended: it crashed, or Android needed the memory. The app goes on. */
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == tab.web) browser.pageDied(tab, Build.VERSION.SDK_INT >= 26 && detail.didCrash());
            return true;
        }
    }

    private static final class Chrome extends WebChromeClient {
        private final BrowserActivity browser;
        private final Tab tab;

        Chrome(BrowserActivity browser, Tab tab) {
            this.browser = browser;
            this.tab = tab;
        }

        @Override
        public void onProgressChanged(WebView view, int progress) {
            if (view != tab.web) return;
            tab.progress = progress;
            browser.showProgress(tab);
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            if (view != tab.web || tab.failure != null || title == null) return;
            tab.title = title;
            // Before the page has said its name the title is its address.
            if (!tab.url.endsWith(title)) Core.visitTitle(tab.url, title);
            browser.changed(tab);
        }

        @Override
        public void onReceivedIcon(WebView view, Bitmap icon) {
            if (view == tab.web && tab.failure == null) Pictures.keepIcon(tab.url, icon);
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message result) {
            if (!isUserGesture || !browser.isCurrent(tab)) return false;
            browser.openWindow(tab, result);
            return true;
        }

        @Override
        public void onCloseWindow(WebView window) {
            if (window == tab.web && tab.parent != 0) browser.close(tab.id);
        }

        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (browser.isCurrent(tab)) browser.enterFullscreen(view, callback);
            else callback.onCustomViewHidden();
        }

        @Override
        public void onHideCustomView() {
            browser.leaveFullscreen();
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> chosen, FileChooserParams params) {
            return browser.chooseFiles(chosen, params);
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            browser.permissions.ask(tab, request);
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            browser.permissions.withdrawn(request);
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
            browser.permissions.askPlace(tab, origin, callback);
        }

        // Messages of a page appear only while the page does.

        @Override
        public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
            return hush(result);
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
            return hush(result);
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message, String value, JsPromptResult result) {
            return hush(result);
        }

        private boolean hush(JsResult result) {
            if (browser.isCurrent(tab)) return false;
            result.cancel();
            return true;
        }
    }
}
