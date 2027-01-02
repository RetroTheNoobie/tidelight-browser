package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.AlertDialog;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;

/** Copies of visited pages: when they are made, and the screens to look at them. Off until turned on. */
final class TimeMachine {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Done<T> {
        void with(T result);
    }

    private interface Work<T> {
        T get();
    }

    private final BrowserActivity browser;
    private final Panels panels;
    private final Ui ui;

    TimeMachine(BrowserActivity browser, Panels panels) {
        this.browser = browser;
        this.panels = panels;
        this.ui = browser.ui;
    }

    static boolean isOn() {
        return !App.isPrivate && !Core.get("tm", "off").equals("off");
    }

    private <T> void later(Work<T> work, Done<T> done) {
        WORK.execute(() -> {
            T result = work.get();
            MAIN.post(() -> {
                if (!browser.isDestroyed()) done.with(result);
            });
        });
    }

    // Saving

    /** A page has settled. Saved a while later, if it is one to save and still open then. */
    void settled(Tab tab) {
        if (!isOn() || Core.get("tm", "off").equals("ask")) return;
        String url = tab.url;
        long wait = Core.get("tm", "off").equals("watched") ? 4000 : 15000;
        MAIN.postDelayed(() -> {
            if (browser.isCurrent(tab) && tab.url.equals(url) && !tab.loading && tab.failure == null) save(tab, false, null);
        }, wait);
    }

    /** `done` gets what became of it, see `explain`. */
    private void save(Tab tab, boolean asked, Done<String> done) {
        WebView web = tab.web;
        String url = tab.url;
        String refused = web == null ? "notweb" : Core.copyRefusal(url, asked);
        if (!refused.isEmpty()) {
            if (done != null) done.with(refused);
            return;
        }
        web.evaluateJavascript(Core.capture(), answer -> {
            String seen;
            try {
                seen = new JSONArray("[" + answer + "]").getString(0);
            } catch (JSONException e) {
                seen = "";
            }
            if (web != tab.web || !url.equals(tab.url)) return;
            if (seen.startsWith("S") || seen.startsWith("F")) {
                if (done != null) done.with(seen.startsWith("S") ? "sensitive" : "typed");
                return;
            }
            String found = seen;
            File file = new File(browser.getCacheDir(), "copy-" + System.nanoTime() + ".mht");
            web.saveWebArchive(file.getPath(), false, name -> later(() -> {
                String result = Core.saveCopy(url, tab.title, found, file.getPath(), asked);
                file.delete();
                return result;
            }, result -> {
                if (done != null) done.with(result);
            }));
        });
    }

    private static String explain(String result) {
        switch (result) {
            case "saved":
                return t("Saved in the Time Machine");
            case "same":
                return t("Nothing changed since the last copy");
            case "typed":
                return t("Not saved, because there is typed text on the page");
            case "sensitive":
                return t("Pages to sign in or to pay are never saved");
            case "never":
                return t("This site is on your list of sites that are never saved");
            case "off":
                return t("The Time Machine is off");
            case "notweb":
                return t("There is no page to save");
            default:
                return t("The page could not be saved");
        }
    }

    /** Remembers the tabs of today. */
    static void noteDay() {
        if (!isOn()) return;
        String day = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        WORK.execute(() -> Core.noteDay(day));
    }

    // Screens

    private static String when(long at) {
        return DateUtils.formatDateTime(App.context, at * 1000, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_YEAR
                | DateUtils.FORMAT_ABBREV_MONTH);
    }

    View home() {
        LinearLayout page = panels.page(t("Time Machine"));
        LinearLayout list = ui.column();
        panels.options.choice(list, R.drawable.ic_clock, t("Save pages"), "tm", "off", new String[] {
            "off", t("Off"), "smart", t("Smart: pages where you stay for a while"), "watched", t("Only sites that you watch"),
            "ask", t("Only when you ask")}, () -> {}, this::home);
        boolean on = isOn();
        if (!on) {
            list.addView(panels.note(t("Keeps copies of pages on this phone, to read without internet and to see what changed. "
                    + "Private tabs, typed text, and pages to sign in or pay are never saved.")));
        } else {
            list.addView(ui.row(R.drawable.ic_plus, t("Save this page now"), null, () -> save(browser.current(), true, result -> {
                browser.say(explain(result));
                if (result.equals("saved") && page.isShown()) browser.replace(home());
            })));
        }
        LinearLayout sites = ui.column();
        list.addView(sites);
        later(Core::copySites, found -> {
            if (found.length > 0) sites.addView(ui.section(t("Saved sites")));
            for (int i = 0; i + 2 < found.length; i += 3) {
                String site = found[i];
                String count = found[i + 1].equals("1") ? t("1 copy") : t("%s copies").replace("%s", found[i + 1]);
                sites.addView(ui.row(R.drawable.ic_globe, site, count + " · " + when(Long.parseLong(found[i + 2])), () -> browser.open(copies(site))));
            }
        });
        list.addView(ui.section(t("More")));
        list.addView(ui.row(R.drawable.ic_moon, t("Tabs of another day"), null, () -> browser.open(days())));
        words(list, t("Sites to watch"), "tm_watched");
        words(list, t("Sites that are never saved"), "tm_never");
        panels.options.choice(list, 0, t("Room for copies"), "tm_limit", "250", new String[] {"100", "100 MB", "250", "250 MB", "500", "500 MB",
            "1000", "1 GB", "2000", "2 GB"}, () -> WORK.execute(Core::shrinkCopies), this::home);
        LinearLayout delete = ui.row(R.drawable.ic_close, t("Delete all copies"), "…", this::deleteAll);
        list.addView(delete);
        later(Core::copiesSize, size -> Ui.note(delete, t("In use:") + " " + Formatter.formatShortFileSize(browser, size)));
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private void words(LinearLayout list, String title, String key) {
        String now = Core.get(key, "");
        list.addView(ui.row(0, title, now.isEmpty() ? t("None") : now.replace(" ", ", "), () -> {
            EditText text = ui.area(t("One site on each line, such as example.com"));
            text.setText(now.replace(' ', '\n'));
            LinearLayout around = ui.column();
            around.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), 0);
            around.addView(text, Ui.wide(ui.dp(150)));
            new AlertDialog.Builder(browser).setTitle(title).setView(around)
                    .setPositiveButton(t("Save"), (d, which) -> {
                        StringBuilder kept = new StringBuilder();
                        for (String word : text.getText().toString().split("\\s+")) {
                            String host = Core.describe(word.contains("://") ? word : "https://" + word)[1];
                            if (!host.isEmpty()) kept.append(kept.length() == 0 ? "" : " ").append(host);
                        }
                        Core.set(key, kept.toString());
                        App.saveSoon();
                        browser.replace(home());
                    })
                    .setNegativeButton(t("Cancel"), null).show();
        }));
    }

    private void deleteAll() {
        new AlertDialog.Builder(browser).setTitle(t("Delete all copies?")).setMessage(t("The tabs of other days go too."))
                .setPositiveButton(t("Delete"), (d, which) -> later(Core::clearCopies, gone -> {
                    browser.say(gone ? t("Deleted") : t("Some files could not be deleted"));
                    browser.replace(home());
                }))
                .setNegativeButton(t("Cancel"), null).show();
    }

    private View days() {
        LinearLayout page = panels.page(t("Tabs of another day"));
        LinearLayout list = ui.column();
        later(Core::days, days -> {
            if (days.isEmpty()) list.addView(panels.note(t("Nothing here yet. Days are kept while the Time Machine is on.")));
            for (String[] day : days) {
                list.addView(ui.section(day[0]));
                for (int i = 1; i + 1 < day.length; i += 2) {
                    String url = day[i];
                    list.addView(ui.row(R.drawable.ic_globe, day[i + 1].isEmpty() ? url : day[i + 1], url, () -> panels.open(url)));
                }
                list.addView(ui.row(R.drawable.ic_plus, t("Open all tabs of this day"), null, () -> {
                    browser.closePanels();
                    for (int i = 1; i + 1 < day.length; i += 2) browser.newTabBehind(day[i]);
                }));
            }
        });
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private View copies(String site) {
        LinearLayout page = panels.page(site);
        LinearLayout list = ui.column();
        later(() -> Core.copies(site), copies -> {
            for (Core.Copy copy : copies) {
                LinearLayout row = ui.row(R.drawable.ic_clock, when(copy.at), (copy.title.isEmpty() ? "" : copy.title + "\n") + copy.url,
                        () -> browser.open(copy(copy, copies)));
                row.addView(ui.button(R.drawable.ic_close, t("Delete this copy"), () -> later(() -> Core.deleteCopy(copy.id), gone -> browser.replace(copies(site)))),
                        ui.dp(48), ui.dp(48));
                list.addView(row);
            }
            if (copies.isEmpty()) list.addView(panels.note(t("Nothing here.")));
            else list.addView(ui.row(R.drawable.ic_close, t("Delete all of this site"), null, () -> later(() -> Core.deleteCopiesOf(site), gone -> {
                browser.closePanel();
                if (browser.hasPanel()) browser.replace(home());
            })));
        });
        page.addView(ui.scroll(list), Panels.fill());
        return page;
    }

    private View copy(Core.Copy copy, List<Core.Copy> all) {
        LinearLayout page = panels.page(when(copy.at));
        FrameLayout place = new FrameLayout(browser);
        LinearLayout buttons = ui.bar();
        buttons.setPadding(ui.dp(8), ui.dp(4), ui.dp(8), ui.dp(4));
        chip(buttons, t("Page"), () -> fill(place, viewer(copy.id)));
        chip(buttons, t("Text"), () -> {
            TextView text = panels.note("");
            text.setTextIsSelectable(true);
            text.setTextColor(ui.text);
            fill(place, ui.scroll(text));
            later(() -> Core.copyText(copy.id), text::setText);
        });
        chip(buttons, t("Links"), () -> {
            LinearLayout list = ui.column();
            fill(place, ui.scroll(list));
            later(() -> Core.copyThings(copy.id), things -> {
                for (int i = 0, n = 0; i + 2 < things.length && n < 400; i += 3, n++) {
                    String url = things[i + 1];
                    boolean picture = things[i].equals("I");
                    String name = !things[i + 2].isEmpty() ? things[i + 2] : picture ? t("Picture") : url;
                    LinearLayout row = ui.row(picture ? R.drawable.ic_star : R.drawable.ic_globe, name, url, () -> panels.open(url));
                    row.setOnLongClickListener(v -> {
                        browser.copy(url);
                        return true;
                    });
                    list.addView(row);
                }
                if (things.length == 0) list.addView(panels.note(t("Nothing here.")));
            });
        });
        chip(buttons, t("Compare"), () -> {
            List<Core.Copy> others = new ArrayList<>();
            for (Core.Copy each : all) if (each.id != copy.id && each.url.equals(copy.url)) others.add(each);
            if (others.isEmpty()) {
                browser.say(t("There is no other copy of this page yet"));
                return;
            }
            String[] names = new String[others.size()];
            for (int i = 0; i < names.length; i++) names[i] = when(others.get(i).at);
            new AlertDialog.Builder(browser).setTitle(t("Compare with"))
                    .setItems(names, (d, which) -> {
                        Core.Copy other = others.get(which);
                        browser.open(other.at < copy.at ? compare(other, copy) : compare(copy, other));
                    }).show();
        });
        page.addView(buttons);
        page.addView(place, Panels.fill());
        fill(place, viewer(copy.id));
        return page;
    }

    private void chip(LinearLayout bar, String name, Runnable action) {
        TextView view = ui.heading(name, 14);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine();
        view.setBackground(ui.pressable(ui.surface, 20));
        view.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams place = Ui.rest(ui.dp(42));
        place.setMargins(ui.dp(3), 0, ui.dp(3), 0);
        bar.addView(view, place);
    }

    private void fill(FrameLayout place, View view) {
        place.removeAllViews();
        place.addView(view, Ui.FILL, Ui.FILL);
    }

    /** Shows a copy. No scripts run in it, and nothing is fetched from the network. */
    private WebView viewer(long id) {
        WebView web = new WebView(browser) {
            @Override
            protected void onDetachedFromWindow() {
                super.onDetachedFromWindow();
                post(this::destroy);
            }
        };
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(false);
        s.setBlockNetworkLoads(true);
        s.setAllowContentAccess(false);
        // Only for the one file below; a saved page has no way to ask for others.
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (request.hasGesture() && Core.classify(url).equals("web")) {
                    new AlertDialog.Builder(browser).setTitle(t("Open the page of today?")).setMessage(url)
                            .setPositiveButton(t("Open"), (d, which) -> panels.open(url)).setNegativeButton(t("Cancel"), null).show();
                }
                return true;
            }
        });
        File file = new File(browser.getCacheDir(), "view-" + id + ".mht");
        later(() -> Core.openCopy(id, file.getPath()), there -> {
            if (there) web.loadUrl("file://" + file.getPath());
            else browser.say(t("This copy can't be opened"));
        });
        return web;
    }

    /** Files of copies that were looked at. */
    static void tidy() {
        WORK.execute(() -> {
            File[] files = App.context.getCacheDir().listFiles((dir, name) -> name.endsWith(".mht"));
            if (files != null) for (File file : files) file.delete();
        });
    }

    private View compare(Core.Copy old, Core.Copy fresh) {
        LinearLayout page = panels.page(t("What changed"));
        page.addView(panels.note(when(old.at) + "  →  " + when(fresh.at)));
        FrameLayout place = new FrameLayout(browser);
        LinearLayout buttons = ui.bar();
        buttons.setPadding(ui.dp(8), 0, ui.dp(8), ui.dp(4));
        Runnable text = () -> {
            LinearLayout list = ui.column();
            fill(place, ui.scroll(list));
            later(() -> Core.compareCopies(old.id, fresh.id), lines -> showChanges(list, lines));
        };
        chip(buttons, t("Text"), text);
        chip(buttons, t("Appearance"), () -> fill(place, divided(old, fresh)));
        page.addView(buttons);
        page.addView(place, Panels.fill());
        text.run();
        return page;
    }

    private void showChanges(LinearLayout list, String[] lines) {
        int same = 0;
        int shown = 0;
        boolean any = false;
        for (String line : lines) {
            if (line.startsWith("=")) {
                same++;
                continue;
            }
            any = true;
            if (shown++ > 600) {
                list.addView(panels.note("…"));
                return;
            }
            if (same > 0) list.addView(panels.note(same == 1 ? t("1 line the same") : t("%s lines the same").replace("%s", "" + same)));
            same = 0;
            boolean added = line.startsWith("+");
            TextView view = ui.text((added ? "+ " : "− ") + line.substring(1), 15, ui.text);
            view.setContentDescription((added ? t("Added:") : t("Removed:")) + " " + line.substring(1));
            view.setTextIsSelectable(true);
            view.setPadding(ui.dp(18), ui.dp(5), ui.dp(18), ui.dp(5));
            view.setBackgroundColor(added ? 0x3330A060 : 0x33D05030);
            list.addView(view);
        }
        if (!any) list.addView(panels.note(t("The text is the same.")));
    }

    /** The old page on the left of a divider, and the new one on the right, at the same place. */
    private View divided(Core.Copy old, Core.Copy fresh) {
        LinearLayout whole = ui.column();
        FrameLayout both = new FrameLayout(browser);
        WebView under = viewer(fresh.id);
        WebView over = viewer(old.id);
        both.addView(under, Ui.FILL, Ui.FILL);
        both.addView(over, Ui.FILL, Ui.FILL);
        View line = new View(browser);
        line.setBackgroundColor(ui.accent);
        both.addView(line, new FrameLayout.LayoutParams(ui.dp(3), Ui.FILL));
        SeekBar bar = new SeekBar(browser);
        bar.setContentDescription(t("Divider between old and new"));
        bar.setMax(1000);
        Runnable cut = () -> {
            int at = both.getWidth() * bar.getProgress() / 1000;
            over.setClipBounds(new Rect(0, 0, at, both.getHeight()));
            line.setTranslationX(at - ui.dp(1.5f));
        };
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar view, int progress, boolean byPerson) {
                cut.run();
            }

            @Override
            public void onStartTrackingTouch(SeekBar view) {}

            @Override
            public void onStopTrackingTouch(SeekBar view) {}
        });
        both.addOnLayoutChangeListener((v, a, b, c, d, e, f, g, h) -> cut.run());
        // The upper page takes all touches, and the other follows.
        over.setOnScrollChangeListener((v, x, y, oldX, oldY) -> under.scrollTo(x, y));
        bar.setProgress(500);
        whole.addView(both, Panels.fill());
        LinearLayout names = ui.bar();
        names.setPadding(ui.dp(18), ui.dp(4), ui.dp(18), ui.dp(4));
        names.addView(ui.text(t("Old"), 13, ui.quiet));
        names.addView(bar, Ui.rest(ui.dp(40)));
        names.addView(ui.text(t("New"), 13, ui.quiet));
        whole.addView(names);
        return whole;
    }
}
