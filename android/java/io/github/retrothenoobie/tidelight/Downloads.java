package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.Manifest;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.util.Base64;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;

/** Asks before files are saved, and shows the page with all of them. */
final class Downloads {
    private static final int MOST_INSIDE = 60 << 20;
    private final BrowserActivity browser;
    private AlertDialog dialog;

    Downloads(BrowserActivity browser) {
        this.browser = browser;
    }

    private interface Start {
        void with(boolean open);
    }

    void offer(Tab tab, String url, String agent, String disposition, String type, long length) {
        boolean ask = browser.isCurrent(tab) && dialog == null;
        // The page that was there before stays, so its address has to come back.
        browser.staysOnPage(tab);
        if (!ask) return;
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            inside(tab, url);
            return;
        }
        String host = Core.describe(url)[1];
        if (host.isEmpty()) return;
        String page = tab.url;
        String name = Files.withEnding(Core.fileName(url, disposition), type);
        question(name, length, host, open -> allowStorage(() -> {
            if (App.isPrivate) {
                hand(url, page, agent, name, type);
                return;
            }
            long id = Core.addLoad(url, page, name, type == null ? "" : type, open);
            Loader.run(id, agent == null ? Net.AGENT : agent);
            browser.say(t("Downloading") + " " + name);
            askForNotes();
        }));
    }

    private void question(String name, long length, String host, Start start) {
        String from = host.isEmpty() ? "" : t("from") + " " + host;
        String size = length > 0 ? Formatter.formatShortFileSize(browser, length) + (from.isEmpty() ? "" : ", ") : "";
        AlertDialog.Builder asking = new AlertDialog.Builder(browser)
                .setTitle(t("Download this file?"))
                .setMessage(name + "\n" + size + from)
                .setPositiveButton(t("Download"), (d, which) -> start.with(false))
                .setNegativeButton(t("Cancel"), null)
                .setOnDismissListener(d -> dialog = null);
        if (!App.isPrivate && !host.isEmpty()) asking.setNeutralButton(t("Open when done"), (d, which) -> start.with(true));
        dialog = asking.show();
    }

    private void allowStorage(Runnable then) {
        if (Build.VERSION.SDK_INT >= 29) {
            then.run();
            return;
        }
        browser.permissions.askAndroid(Collections.singletonList(Manifest.permission.WRITE_EXTERNAL_STORAGE), yes -> {
            if (yes) then.run();
            else browser.say(t("Without this permission files can't be saved"));
        });
    }

    /** Once, for the sign that tells how far a download is. */
    private void askForNotes() {
        if (Build.VERSION.SDK_INT < 33 || Core.get("asked_notes", "").equals("1")) return;
        Core.set("asked_notes", "1");
        App.saveSoon();
        browser.permissions.askAndroid(Collections.singletonList(Manifest.permission.POST_NOTIFICATIONS), yes -> {});
    }

    /** From private tabs Android downloads, so that it goes on after they are closed and our list knows nothing. */
    private void hand(String url, String page, String agent, String name, String type) {
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(name);
            if (type != null && !type.isEmpty()) request.setMimeType(type);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) request.addRequestHeader("Cookie", cookies);
            if (agent != null) request.addRequestHeader("User-Agent", agent);
            if (Core.describe(page)[1].equals(Core.describe(url)[1])) request.addRequestHeader("Referer", page);
            ((DownloadManager) browser.getSystemService(Context.DOWNLOAD_SERVICE)).enqueue(request);
            browser.say(t("Downloading") + " " + name);
        } catch (RuntimeException e) {
            // The download manager is turned off, or there is no place to save to.
            browser.say(t("The download could not start"));
        }
    }

    // Files that exist only inside a page

    /** Reads the file at once, because pages often drop it a moment after offering it. */
    private void inside(Tab tab, String url) {
        WebView web = tab.web;
        if (web == null) return;
        String box = "tide" + Long.toHexString(new java.security.SecureRandom().nextLong());
        web.evaluateJavascript("(function(u,w){var k=window[w]={s:0,d:'',t:'',n:''};document.querySelectorAll('a[download]').forEach(function(a){"
                + "if(a.href===u)k.n=a.download});fetch(u).then(function(r){return r.blob()}).then(function(b){if(b.size>" + MOST_INSIDE
                + "){k.s=-2;return}k.t=b.type;var f=new FileReader();f.onload=function(){k.d=f.result.slice(f.result.indexOf(',')+1);k.s=1};"
                + "f.onerror=function(){k.s=-1};f.readAsDataURL(b)}).catch(function(){k.s=-1})})(" + org.json.JSONObject.quote(url) + ",'" + box + "')", null);
        poll(tab, web, box, 0);
    }

    private void poll(Tab tab, WebView web, String box, int count) {
        web.postDelayed(() -> web.evaluateJavascript("(function(k){return k?[k.s,k.n,k.t,k.d.length]:[-1,'','',0]})(window." + box + ")", answer -> {
            try {
                JSONArray said = new JSONArray(answer);
                int state = said.getInt(0);
                if (state == 0 && count < 100) {
                    poll(tab, web, box, count + 1);
                    return;
                }
                if (state != 1) {
                    browser.say(t(state == -2 ? "This file is too large to be saved from inside a page" : "The page did not hand over the file"));
                    return;
                }
                String type = said.getString(2);
                String name = Files.withEnding(said.getString(1).isEmpty() ? "file" : Core.fileName("", "x;filename=\"" + said.getString(1).replace("\"", "_") + "\""), type);
                int length = said.getInt(3);
                if (dialog != null) return;
                question(name, length * 3L / 4, "", open -> allowStorage(() -> take(tab, web, box, name, type, length, new ArrayList<>())));
            } catch (JSONException | RuntimeException e) {
                browser.say(t("The page did not hand over the file"));
            }
        }), 200);
    }

    /** Fetches the text of the file piece by piece. */
    private void take(Tab tab, WebView web, String box, String name, String type, int length, List<byte[]> pieces) {
        int step = 1 << 20;
        int at = pieces.size() * step;
        if (at >= length) {
            web.evaluateJavascript("delete window." + box, null);
            String page = tab.url;
            new Thread(() -> {
                boolean saved = save(page, name, type, pieces);
                browser.runOnUiThread(() -> browser.say(t(saved ? "Saved in Downloads" : "The file could not be written. Is there room on the phone?")));
            }).start();
            return;
        }
        web.evaluateJavascript("window." + box + ".d.substr(" + at + "," + step + ")", answer -> {
            try {
                // The step is a multiple of four, so each piece can be read alone.
                pieces.add(Base64.decode(new JSONArray("[" + answer + "]").getString(0), Base64.DEFAULT));
                take(tab, web, box, name, type, length, pieces);
            } catch (JSONException | RuntimeException e) {
                browser.say(t("The page did not hand over the file"));
            }
        });
    }

    private static boolean save(String page, String name, String type, List<byte[]> pieces) {
        String place = "";
        try {
            place = Files.make(name);
            long size = 0;
            try (ParcelFileDescriptor file = Files.write(place); OutputStream out = new FileOutputStream(file.getFileDescriptor())) {
                for (byte[] piece : pieces) {
                    out.write(piece);
                    size += piece.length;
                }
            }
            place = Files.finish(place);
            if (!App.isPrivate) {
                long id = Core.addLoad("", page, Files.name(place, name), type, false);
                Core.loadStarts(id, 0, size, false, "");
                Core.loadProgress(id, 0, size);
                Core.editLoad(id, Files.name(place, name), type, place, false);
                Core.setLoad(id, "done", "");
                App.saveSoon();
            }
            return true;
        } catch (IOException | RuntimeException e) {
            Files.delete(place);
            return false;
        }
    }

    // The page with the downloads

    void open() {
        if (App.isPrivate) openFolder();
        else browser.open(page());
    }

    private void openFolder() {
        try {
            browser.startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            browser.say(t("Your files are in the Downloads folder of your phone"));
        }
    }

    void openFile(Core.Load load) {
        String type = load.type.isEmpty() || load.type.startsWith("application/octet") ? Files.typeOf(load.name) : load.type.split(";")[0];
        if (!load.place.startsWith("content:") || type.equals("application/vnd.android.package-archive")) {
            // Apps are installed by Android's own list of files, not by a browser.
            openFolder();
            return;
        }
        if (!Files.isThere(load.place)) {
            browser.say(t("The file is not there any more"));
            return;
        }
        try {
            browser.startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(load.place), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException e) {
            browser.say(t("No app on your phone opens this kind of file"));
        }
    }

    private View page() {
        Panels panels = browser.panels;
        Ui ui = browser.ui;
        LinearLayout page = panels.page(t("Downloads"));
        LinearLayout top = (LinearLayout) page.getChildAt(0);
        LinearLayout list = ui.column();
        EditText search = ui.field(t("Search downloads"));
        Map<Long, TextView> notes = new HashMap<>();
        Map<Long, long[]> before = new HashMap<>();
        String[] shown = {""};
        Runnable fill = () -> {
            StringBuilder now = new StringBuilder(search.getText());
            List<Core.Load> loads = Core.loads();
            for (Core.Load load : loads) now.append(' ').append(load.id).append(load.state).append(load.name).append(load.open);
            if (!now.toString().equals(shown[0])) {
                shown[0] = now.toString();
                list.removeAllViews();
                notes.clear();
                String query = search.getText().toString().toLowerCase();
                for (Core.Load load : loads) {
                    if (!(load.name + " " + load.url).toLowerCase().contains(query)) continue;
                    LinearLayout row = row(load);
                    notes.put(load.id, (TextView) row.getTag());
                    list.addView(row);
                }
                if (list.getChildCount() == 0) list.addView(panels.note(t(loads.isEmpty() ? "What you download is listed here. The files are in the Downloads folder of your phone."
                        : "Nothing found")));
            }
            for (Core.Load load : loads) if (notes.get(load.id) != null) notes.get(load.id).setText(note(load, before));
        };
        top.addView(ui.button(R.drawable.ic_dots, t("More for downloads"), () -> new AlertDialog.Builder(browser)
                .setItems(new String[] {t("Pause all"), t("Resume all"), t("Clear finished"), t("Open the Downloads folder")}, (d, which) -> {
                    if (which == 0) Loader.pauseAll();
                    if (which == 1) for (Core.Load load : Core.loads()) if (load.state.equals("paused")) resume(load);
                    if (which == 2) Core.clearLoads();
                    if (which == 3) openFolder();
                    App.saveSoon();
                    fill.run();
                }).show()), top.getChildCount() - 1, new LinearLayout.LayoutParams(ui.dp(44), ui.dp(48)));
        LinearLayout.LayoutParams place = Ui.wide(ui.dp(42));
        place.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(8));
        page.addView(search, place);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void afterTextChanged(Editable s) {
                fill.run();
            }
        });
        page.addView(ui.scroll(list), Panels.fill());
        Runnable[] tick = {null};
        tick[0] = () -> {
            if (!page.isAttachedToWindow()) return;
            fill.run();
            page.postDelayed(tick[0], 1000);
        };
        page.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                Loader.changed = fill;
                tick[0].run();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                Loader.changed = () -> {};
            }
        });
        fill.run();
        return page;
    }

    private String size(long bytes) {
        return Formatter.formatShortFileSize(browser, bytes);
    }

    private String note(Core.Load load, Map<Long, long[]> before) {
        switch (load.state) {
            case "done":
                return size(load.total) + (load.page.isEmpty() ? "" : " · " + Core.describe(load.page)[1]);
            case "failed":
                return load.reason;
            case "paused":
                return t("Paused") + " · " + size(load.done) + (load.total > 0 ? " " + t("of") + " " + size(load.total) : "");
            default:
                long now = android.os.SystemClock.elapsedRealtime();
                long[] last = before.get(load.id);
                // At least a second apart, or the speed jumps around.
                if (last == null || now - last[0] >= 900) {
                    long speed = last == null ? 0 : Math.max(0, (load.done - last[1]) * 1000 / (now - last[0]));
                    last = new long[] {now, load.done, speed};
                    before.put(load.id, last);
                }
                return size(load.done) + (load.total > 0 ? " " + t("of") + " " + size(load.total) : "") + (last[2] > 0 ? " · " + size(last[2]) + "/s" : "")
                        + (load.connections > 1 ? " · " + t("%s connections").replace("%s", "" + load.connections) : "");
        }
    }

    private void resume(Core.Load load) {
        // Its page isn't known here, so the browser says what it always says.
        Loader.run(load.id, browser.current() != null && browser.current().web != null
                ? browser.current().web.getSettings().getUserAgentString() : Net.AGENT);
    }

    private LinearLayout row(Core.Load load) {
        Ui ui = browser.ui;
        boolean done = load.state.equals("done");
        LinearLayout row = ui.row(done ? R.drawable.ic_file : R.drawable.ic_download, load.name, " ", () -> {
            if (done) openFile(load);
        });
        LinearLayout texts = null;
        for (int i = 0; i < row.getChildCount(); i++) if (row.getChildAt(i) instanceof LinearLayout) texts = (LinearLayout) row.getChildAt(i);
        row.setTag(texts.getChildAt(1));
        if (load.state.equals("running")) {
            row.addView(ui.button(R.drawable.ic_pause, t("Pause") + " " + load.name, () -> Loader.pause(load.id)), ui.dp(48), ui.dp(48));
        } else if (!done) {
            row.addView(ui.button(load.state.equals("failed") ? R.drawable.ic_reload : R.drawable.ic_play,
                    t(load.state.equals("failed") ? "Try again" : "Resume") + " " + load.name, () -> resume(load)), ui.dp(48), ui.dp(48));
        }
        row.addView(ui.button(R.drawable.ic_dots, t("More for") + " " + load.name, () -> more(load)), ui.dp(48), ui.dp(48));
        return row;
    }

    private void more(Core.Load load) {
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!load.state.equals("done")) {
            names.add(t(load.open ? "Don't open when done" : "Open when done"));
            actions.add(() -> {
                Core.Load now = Core.load(load.id);
                if (now != null) Core.editLoad(now.id, now.name, now.type, now.place, !now.open);
            });
        }
        if (!load.url.isEmpty()) {
            names.add(t("Copy the address"));
            actions.add(() -> browser.copy(load.url));
        }
        names.add(t(load.state.equals("done") ? "Take out of the list" : "Cancel and delete"));
        actions.add(() -> Loader.remove(Core.load(load.id) == null ? load : Core.load(load.id), false));
        if (load.state.equals("done")) {
            names.add(t("Delete the file"));
            actions.add(() -> new AlertDialog.Builder(browser).setTitle(t("Delete the file?")).setMessage(load.name)
                    .setPositiveButton(t("Delete"), (d, which) -> Loader.remove(load, true)).setNegativeButton(t("Cancel"), null).show());
        }
        new AlertDialog.Builder(browser).setTitle(load.name).setItems(names.toArray(new String[0]), (d, which) -> {
            actions.get(which).run();
            App.saveSoon();
            Loader.changed.run();
        }).show();
    }
}
