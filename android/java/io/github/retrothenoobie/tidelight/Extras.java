package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

/** Smaller things: printing, sites on the home screen, the look for a new version, and the first steps. */
final class Extras {
    private static final String LATEST = "https://github.com/RetroTheNoobie/tidelight-browser/releases/latest";

    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    Extras(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    void print(Tab tab) {
        if (tab.web == null || tab.failure != null) return;
        String name = tab.title.isEmpty() ? "Tidelight" : tab.title;
        try {
            ((PrintManager) browser.getSystemService(Context.PRINT_SERVICE)).print(name, tab.web.createPrintDocumentAdapter(name), new PrintAttributes.Builder().build());
        } catch (RuntimeException e) {
            browser.say(t("This phone can't print"));
        }
    }

    /** An icon on the home screen that opens the site in Tidelight. */
    void toHome(Tab tab) {
        ShortcutManager manager = Build.VERSION.SDK_INT >= 26 ? browser.getSystemService(ShortcutManager.class) : null;
        if (manager == null || Build.VERSION.SDK_INT < 26 || !manager.isRequestPinShortcutSupported()) {
            browser.say(t("Your home screen does not take icons from apps"));
            return;
        }
        String url = tab.url;
        EditText name = ui.field(t("Name"));
        name.setText(tab.title.isEmpty() ? Core.describe(url)[1] : tab.title);
        panels.form(t("Add to home screen"), new EditText[] {name}, () -> {
            String said = name.getText().toString().trim();
            if (said.isEmpty()) return false;
            Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(url), browser, BrowserActivity.class).putExtra(BrowserActivity.SITE, true);
            ShortcutInfo info = new ShortcutInfo.Builder(browser, "site-" + Integer.toHexString(url.hashCode())).setShortLabel(said)
                    .setIcon(Icon.createWithAdaptiveBitmap(tile(url, said))).setIntent(open).build();
            try {
                manager.requestPinShortcut(info, null);
            } catch (RuntimeException e) {
                browser.say(t("Your home screen does not take icons from apps"));
            }
            return true;
        });
    }

    private Bitmap tile(String url, String name) {
        int size = 216;
        Bitmap tile = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(tile);
        canvas.drawColor(ui.surface);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Bitmap icon = Pictures.icon(url);
        // Home screens cut off the edge, in shapes of their own.
        if (icon != null) {
            canvas.drawBitmap(icon, null, new Rect(64, 64, size - 64, size - 64), paint);
        } else {
            paint.setColor(ui.accent);
            paint.setTextSize(92);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(), size / 2f, size / 2f + 32, paint);
        }
        return tile;
    }

    /** Asks the page of Tidelight for its newest version. Only when the person taps it. */
    void checkUpdate() {
        browser.say(t("Looking…"));
        new Thread(() -> {
            String newest = "";
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL(LATEST).openConnection();
                try {
                    connection.setInstanceFollowRedirects(false);
                    connection.setRequestMethod("HEAD");
                    connection.setConnectTimeout(15_000);
                    connection.setReadTimeout(15_000);
                    connection.setRequestProperty("User-Agent", "Tidelight");
                    String to = connection.getHeaderField("Location");
                    // It leads to .../releases/tag/v1.2.3
                    if (to != null && to.matches(".*/releases/tag/v\\d+(\\.\\d+)*")) newest = to.substring(to.lastIndexOf("/v") + 2);
                } finally {
                    connection.disconnect();
                }
            } catch (IOException | RuntimeException ignored) {
                // Said below.
            }
            String found = newest;
            browser.runOnUiThread(() -> {
                if (browser.isFinishing() || browser.isDestroyed()) return;
                if (found.isEmpty()) {
                    browser.say(t("Could not find out. Are you connected to the internet?"));
                } else if (!isNewer(found, panels.version())) {
                    browser.say(t("You have the newest version"));
                } else {
                    new AlertDialog.Builder(browser).setTitle(t("There is a new version:") + " " + found)
                            .setMessage(t("Download it from Tidelight's page and install it over this one. Your tabs, bookmarks and settings stay."))
                            .setPositiveButton(t("Open the page"), (d, which) -> panels.open(LATEST)).setNegativeButton(t("Not now"), null).show();
                }
            });
        }).start();
    }

    static boolean isNewer(String other, String mine) {
        String[] a = other.split("\\.");
        String[] b = mine.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? number(a[i]) : 0;
            int y = i < b.length ? number(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int number(String text) {
        try {
            return Integer.parseInt(text.replaceAll("\\D.*", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Shown on the start page until it was opened or put away. */
    static boolean isNew() {
        return !App.isPrivate && Core.get("welcomed", "").isEmpty() && Core.bookmarks().isEmpty();
    }

    View welcome() {
        Core.set("welcomed", "1");
        App.saveSoon();
        LinearLayout page = panels.page(t("Welcome"));
        LinearLayout list = ui.column();
        list.addView(panels.note(t("Tidelight is a light browser without accounts and without statistics. What you do stays on this phone. "
                + "These are the choices that matter most; all of them are in the settings too.")));
        panels.options.choice(list, R.drawable.ic_moon, t("Theme"), "theme", "system",
                new String[] {"system", t("Same as phone"), "light", t("Light"), "dark", t("Dark")}, () -> {
                    browser.closePanels();
                    browser.recreate();
                }, this::welcome);
        list.addView(ui.row(R.drawable.ic_palette, t("Looks"), t("Colors, start page and bar"), () -> browser.open(panels.looks.view())));
        panels.options.choice(list, R.drawable.ic_find, t("Search engine"), "engine", "duckduckgo", Core.engines(), () -> {}, this::welcome);
        list.addView(ui.row(R.drawable.ic_shield, t("Ad and tracker blocking"), t("Add public lists to block more"), () -> browser.open(panels.options.blocking())));
        list.addView(ui.row(R.drawable.ic_lock, t("Privacy"), t("How much websites may find out"), () -> browser.open(panels.options.privacy())));
        list.addView(ui.row(R.drawable.ic_key, t("Vault"), t("Passwords, cards, addresses and texts"), panels.vault::openHome));
        list.addView(ui.row(R.drawable.ic_globe, t("Make Tidelight your main browser"), t("Links from other apps open here"), panels.options::openDefaultApps));
        page.addView(ui.scroll(list), Panels.fill());
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(12));
        bottom.addView(ui.action(t("Start browsing"), () -> {
            browser.closePanels();
            browser.freshStart();
        }), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }
}
