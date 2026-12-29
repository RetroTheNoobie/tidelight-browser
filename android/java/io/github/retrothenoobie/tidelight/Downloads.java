package io.github.retrothenoobie.tidelight;

import android.Manifest;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.format.Formatter;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import java.util.Collections;

/** Hands files to Android's download manager, after asking. */
final class Downloads {
    private final BrowserActivity browser;
    private AlertDialog dialog;

    Downloads(BrowserActivity browser) {
        this.browser = browser;
    }

    void offer(Tab tab, String url, String agent, String disposition, String type, long length) {
        boolean ask = browser.isCurrent(tab) && dialog == null;
        // The page that was there before stays, so its address has to come back.
        browser.staysOnPage(tab);
        if (!ask) return;
        String host = Core.describe(url)[1];
        if (host.isEmpty()) {
            // blob: and data: exist only inside the page, where the download manager can't reach.
            browser.say("Tidelight can't save this kind of file yet");
            return;
        }
        String page = tab.url;
        String name = URLUtil.guessFileName(url, disposition, type);
        String size = length > 0 ? Formatter.formatShortFileSize(browser, length) + ", from " : "From ";
        dialog = new AlertDialog.Builder(browser)
                .setTitle("Download this file?")
                .setMessage(name + "\n" + size + host)
                .setPositiveButton("Download", (d, which) -> allowStorage(() -> start(url, page, agent, name, type)))
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(d -> dialog = null)
                .show();
    }

    private void allowStorage(Runnable then) {
        if (Build.VERSION.SDK_INT >= 29) {
            then.run();
            return;
        }
        browser.permissions.askAndroid(Collections.singletonList(Manifest.permission.WRITE_EXTERNAL_STORAGE), yes -> {
            if (yes) then.run();
            else browser.say("Without this permission files can't be saved");
        });
    }

    private void start(String url, String page, String agent, String name, String type) {
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(name);
            if (type != null && !type.isEmpty()) request.setMimeType(type);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) request.addRequestHeader("Cookie", cookies);
            if (agent != null) request.addRequestHeader("User-Agent", agent);
            // Only to the site itself; others don't need to know the page.
            if (Core.describe(page)[1].equals(Core.describe(url)[1])) request.addRequestHeader("Referer", page);
            ((DownloadManager) browser.getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(request);
            browser.say("Downloading " + name);
        } catch (RuntimeException e) {
            // The download manager is turned off, or there is no place to save to.
            browser.say("The download could not start");
        }
    }

    void open() {
        try {
            browser.startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            browser.say("Your files are in the Downloads folder of your phone");
        }
    }
}
