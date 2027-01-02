package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewDatabase;
import android.widget.LinearLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** What the person can take along, bring back or delete: the customization, browsing data, and everything. */
final class YourData {
    private static final String[] TIMES = {"The last hour", "The last day", "The last week", "Everything"};
    private static final long[] SECONDS = {3600, 86400, 7 * 86400, 0};

    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    YourData(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    /** The entries in the settings. */
    void rows(LinearLayout list) {
        list.addView(ui.section(t("Your data")));
        list.addView(ui.row(R.drawable.ic_chart, t("Statistics"), t("Kept on this phone only"), () -> browser.open(new Numbers(browser, panels).view())));
        list.addView(ui.row(R.drawable.ic_star, t("Bookmarks as a file"), t("Import and export"), () -> panels.marks.files(() -> {})));
        list.addView(ui.row(R.drawable.ic_file, t("Customization as a file"), t("Themes, looks, rules and settings"), () -> browser.open(custom())));
        list.addView(ui.row(R.drawable.ic_close, t("Delete browsing data"), t("History, cookies, cache and the list of downloads"),
                () -> browser.open(browsing(3, new boolean[] {true, false, false, false}))));
        list.addView(ui.row(R.drawable.ic_reload, t("Reset"), t("The settings, or everything"), () -> browser.open(resets())));
    }

    // Files

    /** Writes a text into the Downloads folder. `text` is asked for on another thread. */
    static void save(BrowserActivity browser, String name, Supplier<String> text) {
        browser.downloads.allowStorage(() -> new Thread(() -> {
            String place = "";
            String said;
            try {
                byte[] bytes = text.get().getBytes(StandardCharsets.UTF_8);
                if (bytes.length == 0) throw new IOException("Nothing to write");
                place = Files.make(name);
                try (ParcelFileDescriptor file = Files.write(place); OutputStream out = new FileOutputStream(file.getFileDescriptor())) {
                    out.write(bytes);
                }
                place = Files.finish(place);
                said = t("Saved in Downloads:") + " " + Files.name(place, name);
            } catch (IOException | RuntimeException e) {
                Files.delete(place);
                said = t("The file could not be written. Is there room on the phone?");
            }
            String message = said;
            browser.runOnUiThread(() -> browser.say(message));
        }).start());
    }

    /** Gives a chosen file to the core, as a copy of its own and on another thread. No answer if it can't be read. */
    static void read(BrowserActivity browser, Uri from, int most, Function<String, String[]> core, Consumer<String[]> then) {
        new Thread(() -> {
            File copy = new File(browser.getCacheDir(), "chosen-" + System.nanoTime());
            String[] answer = take(from, copy, most) ? core.apply(copy.getPath()) : new String[0];
            copy.delete();
            browser.runOnUiThread(() -> {
                if (!browser.isDestroyed()) then.accept(answer);
            });
        }).start();
    }

    private static boolean take(Uri from, File to, int most) {
        try (InputStream in = App.context.getContentResolver().openInputStream(from); OutputStream out = new FileOutputStream(to)) {
            if (in == null) return false;
            byte[] part = new byte[16384];
            int size = 0;
            for (int n; (n = in.read(part)) > 0; ) {
                size += n;
                if (size > most) return false;
                out.write(part, 0, n);
            }
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // The customization

    private View custom() {
        LinearLayout page = panels.page(t("Customization as a file"));
        LinearLayout list = ui.column();
        list.addView(panels.note(t("For a new phone, or to give your looks to someone. In the file: your themes, the look of Tidelight, your search engines and "
                + "blocking rules, text size, dark colors and styles for single sites, and the plain settings.")));
        list.addView(panels.note(t("Never in the file: history, bookmarks, tabs, notes, passwords, your start address, your photo, and scripts for sites. "
                + "But it names the sites for which you chose something.")));
        list.addView(ui.row(R.drawable.ic_download, t("Export"), t("Into the Downloads folder"), () -> save(browser, "tidelight-customization.txt", Core::exportCustom)));
        list.addView(ui.row(R.drawable.ic_file, t("Import"), t("Shows what is in the file before anything changes"), this::bring));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void bring() {
        browser.pick("*/*", file -> read(browser, file, 4 << 20, Core::lookAtCustom, found -> {
            if (found.length < 7) {
                new AlertDialog.Builder(browser).setTitle(t("This file can't be used"))
                        .setMessage(t("It is no customization of Tidelight, it is damaged, or a newer version made it. Nothing was changed."))
                        .setPositiveButton(t("OK"), null).show();
                return;
            }
            new AlertDialog.Builder(browser).setTitle(t("Use this customization?")).setMessage(describe(found))
                    .setPositiveButton(t("Use it"), (d, which) -> read(browser, file, 4 << 20, Core::importCustom, done -> {
                        if (done.length == 1 && done[0].equals("1")) startAnew();
                        browser.say(t(done.length == 1 && done[0].equals("1") ? "The customization is in use" : "Nothing was changed, the file could not be used"));
                    }))
                    .setNegativeButton(t("Cancel"), null).show();
        }));
    }

    /** What the core found, in words. */
    private static String describe(String[] found) {
        StringBuilder said = new StringBuilder();
        String[] names = {t("Settings:"), t("Themes:"), t("Search engines:"), t("Blocking rules:"), t("Of these, rules that allow something:")};
        for (int i = 0; i < names.length; i++) if (!found[i].equals("0")) said.append(names[i]).append(' ').append(found[i]).append('\n');
        if (!found[6].isEmpty()) said.append(t("Searches will go to:")).append(' ').append(found[6]).append('\n');
        if (found.length > 7) {
            List<String> sites = Arrays.asList(found).subList(7, found.length);
            said.append(t("Looks for sites:")).append(' ').append(String.join(", ", sites.subList(0, Math.min(8, sites.size()))))
                    .append(sites.size() > 8 ? "…" : "").append('\n');
        }
        said.append('\n').append(t("Settings of the same name are replaced. Everything else stays."));
        if (!found[5].equals("0")) {
            said.append("\n\n").append(t("Left out, because Tidelight doesn't know it or it would make browsing less safe:")).append(' ').append(found[5]);
        }
        return said.toString();
    }

    /** The settings are others now, so the window and the pages are made anew. */
    private void startAnew() {
        App.saveNow();
        Lists.read();
        Lists.soon(300);
        browser.closePanels();
        browser.recreate();
    }

    // Browsing data

    /** `what` says which are chosen: history, cookies and site data, cache, downloads. */
    private View browsing(int time, boolean[] what) {
        LinearLayout page = panels.page(t("Delete browsing data"));
        LinearLayout list = ui.column();
        boolean all = SECONDS[time] == 0;
        String[] names = new String[TIMES.length];
        for (int i = 0; i < names.length; i++) names[i] = t(TIMES[i]);
        list.addView(ui.row(R.drawable.ic_clock, t("From what time"), names[time], () -> new AlertDialog.Builder(browser).setTitle(t("From what time"))
                .setSingleChoiceItems(names, time, (dialog, which) -> {
                    dialog.dismiss();
                    browser.replace(browsing(which, what));
                }).setNegativeButton(t("Cancel"), null).show()));
        list.addView(ui.toggle(0, t("History"), t("Also all tabs that you closed"), what[0], on -> what[0] = on));
        list.addView(ui.toggle(0, t("Cookies and site data"), t("Signs you out of websites") + (all ? "" : ". " + t("Always all of them: Android's WebView can't delete them by time.")),
                what[1], on -> what[1] = on));
        list.addView(ui.toggle(0, t("Cache"), t("Parts of pages kept to load faster") + (all ? "" : ". " + t("Always all of it: Android's WebView can't delete it by time.")),
                what[2], on -> what[2] = on));
        list.addView(ui.toggle(0, t("List of downloads"), t("Unfinished downloads are canceled. The files you downloaded stay."), what[3], on -> what[3] = on));
        list.addView(panels.note(t("Open tabs and bookmarks stay. Pages that you saved in the Time Machine are deleted there.")));
        page.addView(ui.scroll(list), Panels.fill());
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(12));
        bottom.addView(ui.action(t("Delete"), () -> askToDelete(time, what.clone())), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    private void askToDelete(int time, boolean[] what) {
        String from = " (" + t(TIMES[time]) + ")";
        String whole = " (" + t("Everything") + ")";
        List<String> names = new ArrayList<>();
        if (what[0]) names.add(t("History") + from);
        if (what[1]) names.add(t("Cookies and site data") + whole);
        if (what[2]) names.add(t("Cache") + whole);
        if (what[3]) names.add(t("List of downloads") + from);
        if (names.isEmpty()) {
            browser.say(t("Nothing is chosen"));
            return;
        }
        new AlertDialog.Builder(browser).setTitle(t("Delete this?")).setMessage(String.join("\n", names))
                .setPositiveButton(t("Delete"), (d, which) -> {
                    delete(SECONDS[time] == 0 ? 0 : System.currentTimeMillis() / 1000 - SECONDS[time], what);
                    browser.closePanel();
                    browser.say(t("Deleted"));
                }).setNegativeButton(t("Cancel"), null).show();
    }

    private void delete(long since, boolean[] what) {
        if (what[0]) {
            Core.clearHistory(since);
            Pictures.forgetSince(since * 1000);
        }
        if (what[1]) {
            CookieManager.getInstance().removeAllCookies(null);
            CookieManager.getInstance().flush();
            WebStorage.getInstance().deleteAllData();
            GeolocationPermissions.getInstance().clearAll();
            WebViewDatabase.getInstance(browser).clearHttpAuthUsernamePassword();
        }
        if (what[2]) {
            WebView any = new WebView(browser);
            any.clearCache(true);
            any.destroy();
        }
        // Takes the unfinished files along, and leaves the finished ones.
        if (what[3]) for (Core.Load load : Core.loadsSince(since)) Loader.remove(load, false);
        App.saveNow();
    }

    // Resets

    private View resets() {
        LinearLayout page = panels.page(t("Reset"));
        LinearLayout list = ui.column();
        list.addView(ui.row(R.drawable.ic_sliders, t("Reset the settings"), t("Keeps bookmarks, history, tabs and notes"), this::askToReset));
        list.addView(ui.row(R.drawable.ic_close, t("Delete everything"), t("As if Tidelight had just been installed"), this::askForAll));
        list.addView(panels.note(t("Files that you downloaded always stay on your phone.")));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void askToReset() {
        new AlertDialog.Builder(browser).setTitle(t("Reset the settings?"))
                .setMessage(t("All settings become as they were at first. Your own themes, search engines, blocking rules, and what you chose for single sites "
                        + "are deleted too; you can export them before. Bookmarks, history, tabs, notes, cookies and saved pages stay."))
                .setPositiveButton(t("Reset"), (d, which) -> {
                    Core.resetSettings();
                    StartPage.dropPhoto();
                    startAnew();
                }).setNegativeButton(t("Cancel"), null).show();
    }

    private void askForAll() {
        new AlertDialog.Builder(browser).setTitle(t("Delete everything?"))
                .setMessage(t("Tabs, bookmarks, history, notes, settings, saved pages, cookies and site data: Tidelight deletes all that it keeps, and closes. "
                        + "Unfinished downloads are canceled. Files that you downloaded stay on your phone."))
                .setPositiveButton(t("Go on"), (d, which) -> new AlertDialog.Builder(browser).setTitle(t("Really everything?"))
                        .setMessage(t("This can't be undone. Your bookmarks are gone too, unless you exported them."))
                        .setPositiveButton(t("Delete everything"), (d2, which2) -> deleteAll())
                        .setNegativeButton(t("Cancel"), null).show())
                .setNegativeButton(t("Cancel"), null).show();
    }

    /** Android empties the folder of the app and ends it, so nothing in memory can be written back. */
    private void deleteAll() {
        Loader.pauseAll();
        List<Core.Load> loads = Core.loads();
        new Thread(() -> {
            // These lie outside of that folder.
            for (Core.Load load : loads) if (!load.state.equals("done")) Files.delete(load.place);
            browser.runOnUiThread(() -> {
                if (((ActivityManager) browser.getSystemService(Context.ACTIVITY_SERVICE)).clearApplicationUserData()) return;
                browser.say(t("Your phone didn't allow it. Use “Clear storage” on this page of Android."));
                try {
                    browser.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", browser.getPackageName(), null)));
                } catch (ActivityNotFoundException e) {
                    // Then the message has to do.
                }
            });
        }).start();
    }
}
