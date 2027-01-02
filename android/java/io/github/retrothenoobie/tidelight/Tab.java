package io.github.retrothenoobie.tidelight;

import android.os.Bundle;
import android.webkit.WebView;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** A tab while the app runs. The core keeps the list; this holds the live page, if there is one. */
final class Tab {
    final long id;
    final long parent;
    /** Null while the tab sleeps or is empty. */
    WebView web;
    /** Where the page was when the tab fell asleep. */
    Bundle nap;
    /** Also read by the threads that load the parts of the page. */
    volatile String url;
    String title;
    boolean desktop;
    boolean muted;
    /** When it was last in front, in milliseconds since the phone started. */
    long seen;
    /** Somebody typed in the page, so it must not sleep. */
    boolean typed;
    boolean loading;
    int progress;
    /** Takes the scripts for the start of pages away. */
    Runnable startScripts;
    /** Classes and ids of the page that the lists were asked about already. */
    final Set<String> names = new HashSet<>();
    final AtomicInteger blocked = new AtomicInteger();
    /** Title and text of what went wrong, or null. Then maybe a name for a button, and the address it opens. */
    String[] failure;
    String failedUrl;
    /** The failure was a certificate that proves nothing. */
    boolean unsafe;
    /** Whether looking at the connection may tell why it failed. */
    boolean checkable;

    Tab(Core.TabInfo info) {
        id = info.id;
        parent = info.parent;
        url = info.url;
        title = info.title;
        desktop = info.desktop;
    }

    String name() {
        if (!title.isEmpty()) return title;
        String host = Core.describe(url)[1];
        return !host.isEmpty() ? host : url.isEmpty() ? Words.t("Empty tab") : url;
    }

    boolean isEmpty() {
        return web == null && nap == null && url.isEmpty();
    }

    void sleep() {
        if (web == null) return;
        Bundle state = new Bundle();
        nap = web.saveState(state) == null ? null : state;
        destroy();
    }

    void destroy() {
        if (web == null) return;
        WebView old = web;
        web = null;
        loading = false;
        startScripts = null;
        old.stopLoading();
        old.setWebChromeClient(null);
        old.setDownloadListener(null);
        old.destroy();
    }
}
