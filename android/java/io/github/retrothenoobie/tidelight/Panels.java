package io.github.retrothenoobie.tidelight;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What opens over the page: address, menu, tabs, bookmarks, history, settings and about. */
final class Panels {
    private static final String GUNWALE = "https://github.com/Hansolox80/gunwale";
    private static final String HOME = "https://github.com/RetroTheNoobie/tidelight-browser";

    private final BrowserActivity browser;
    private final Ui ui;

    Panels(BrowserActivity browser) {
        this.browser = browser;
        this.ui = browser.ui;
    }

    /** A page of our own with a title. Its content goes below. */
    private LinearLayout page(String title) {
        LinearLayout page = ui.column();
        page.setBackgroundColor(ui.back);
        page.setClickable(true);
        LinearLayout top = ui.bar();
        top.setPadding(ui.dp(18), ui.dp(4), ui.dp(4), 0);
        TextView name = ui.heading(title, 21);
        top.addView(name, Ui.rest(Ui.WRAP));
        top.addView(ui.button(R.drawable.ic_close, "Close", browser::closePanel), ui.dp(48), ui.dp(48));
        page.addView(top, Ui.wide(ui.dp(56)));
        return page;
    }

    private static LinearLayout.LayoutParams fill() {
        return new LinearLayout.LayoutParams(Ui.FILL, 0, 1);
    }

    private TextView note(String text) {
        TextView view = ui.text(text, 15, ui.quiet);
        view.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(12));
        return view;
    }

    // An empty tab

    void fillStart(LinearLayout start) {
        start.removeAllViews();
        start.setPadding(0, ui.dp(36), 0, ui.dp(16));
        Ui.Horizon picture = ui.new Horizon();
        picture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        start.addView(picture, Ui.wide(ui.dp(150)));
        TextView name = ui.heading(App.isPrivate ? "Private tab" : "Tidelight", 24);
        name.setGravity(Gravity.CENTER);
        start.addView(name);
        TextView hint = ui.text(App.isPrivate
                ? "When you close your private tabs, their history, cookies and site data are deleted. Files you download stay. "
                    + "Websites and your internet provider can still see your visits."
                : "Tap the bar below to search or open a site.", 15, ui.quiet);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(ui.dp(32), ui.dp(6), ui.dp(32), ui.dp(18));
        start.addView(hint);
        List<Core.Page> marks = Core.bookmarks();
        if (marks.isEmpty()) return;
        start.addView(ui.section("Bookmarks"));
        for (int i = 0; i < Math.min(8, marks.size()); i++) {
            Core.Page mark = marks.get(i);
            start.addView(ui.row(R.drawable.ic_star, mark.title, Core.describe(mark.url)[1], () -> browser.load(mark.url)));
        }
    }

    // The address

    View address(EditText field) {
        LinearLayout page = ui.column();
        page.setBackgroundColor(ui.back);
        page.setClickable(true);
        LinearLayout found = ui.column();
        found.setGravity(Gravity.BOTTOM);
        ScrollView scroll = ui.scroll(found);
        page.addView(scroll, fill());
        String engine = Core.get("engine", "duckduckgo");
        String[] engines = Core.engines();
        for (int i = 0; i + 1 < engines.length; i += 2) {
            if (engines[i].equals(engine)) page.addView(note("Words are searched with " + engines[i + 1]));
        }
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        int options = EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI;
        // So that the keyboard doesn't learn from private tabs.
        if (App.isPrivate && Build.VERSION.SDK_INT >= 26) options |= EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        field.setImeOptions(options);
        field.setOnEditorActionListener((v, action, event) -> {
            // A keyboard with keys reports the press and the release.
            if (event == null || event.getAction() == android.view.KeyEvent.ACTION_DOWN) browser.go(field.getText().toString());
            return true;
        });
        String before = field.getText().toString();
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void afterTextChanged(Editable typed) {
                found.removeAllViews();
                if (typed.toString().equals(before)) return;
                List<Core.Page> pages = Core.suggest(typed.toString());
                // The best one is nearest to the keyboard.
                Collections.reverse(pages);
                for (Core.Page each : pages) {
                    found.addView(ui.row(each.bookmark ? R.drawable.ic_star : R.drawable.ic_clock, each.title, each.url, () -> browser.load(each.url)));
                }
                // Not fullScroll, which takes the focus away from the field.
                scroll.post(() -> scroll.scrollTo(0, found.getHeight()));
            }
        });
        LinearLayout bar = ui.bar();
        bar.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(8));
        bar.addView(ui.button(R.drawable.ic_back, "Cancel", browser::closePanel), ui.dp(48), ui.dp(48));
        bar.addView(field, Ui.rest(ui.dp(48)));
        bar.addView(ui.button(R.drawable.ic_close, "Clear text", () -> field.setText("")), ui.dp(48), ui.dp(48));
        page.addView(bar);
        return page;
    }

    // The menu

    View menu(Tab tab) {
        LinearLayout back = ui.column();
        back.setGravity(Gravity.BOTTOM);
        back.setBackgroundColor(0x88000000);
        back.setContentDescription("Close menu");
        back.setOnClickListener(v -> browser.closePanel());
        LinearLayout sheet = ui.column();
        sheet.setClickable(true);
        sheet.setPadding(0, ui.dp(8), 0, ui.dp(8));
        android.graphics.drawable.GradientDrawable shape = ui.shape(ui.back, 0);
        float r = ui.dp(22);
        shape.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(shape);

        boolean site = !Core.describe(tab.url)[1].isEmpty();
        if (site) {
            LinearLayout top = ui.bar();
            boolean marked = Core.isBookmarked(tab.url);
            quick(top, R.drawable.ic_forward, "Forward", browser.canGoForward(), browser::forward);
            if (!App.isPrivate) {
                quick(top, marked ? R.drawable.ic_star_on : R.drawable.ic_star, marked ? "Saved" : "Bookmark", true, () -> {
                    if (marked) Core.removeBookmark(tab.url);
                    else Core.bookmark(tab.url, tab.title);
                    App.saveSoon();
                    browser.say(marked ? "Bookmark removed" : "Bookmark added");
                });
            }
            quick(top, R.drawable.ic_share, "Share", true, () -> browser.share(tab.url));
            quick(top, R.drawable.ic_find, "Find", tab.web != null && tab.failure == null, browser::openFind);
            sheet.addView(top, Ui.wide(ui.dp(68)));
        }
        entry(sheet, R.drawable.ic_plus, App.isPrivate ? "New private tab" : "New tab", () -> browser.newTab("", 0));
        if (App.isPrivate) {
            entry(sheet, R.drawable.ic_close, "Close all private tabs", browser::closeAll);
        } else {
            entry(sheet, R.drawable.ic_moon, "New private tab", this::openPrivate);
            entry(sheet, R.drawable.ic_star, "Bookmarks", () -> browser.open(bookmarks()));
            entry(sheet, R.drawable.ic_clock, "History", () -> browser.open(history()));
        }
        entry(sheet, R.drawable.ic_download, "Downloads", browser.downloads::open);
        if (site) {
            sheet.addView(ui.toggle(R.drawable.ic_desktop, "Desktop site", null, tab.desktop, on -> {
                browser.closePanels();
                browser.setDesktop(on);
            }));
            if (!App.isPrivate && !Core.get("block", "1").equals("0")) {
                int count = tab.blocked.get();
                String note = count == 0 ? "Nothing blocked on this page" : count + " blocked on this page";
                sheet.addView(ui.toggle(R.drawable.ic_shield, "Block ads on this site", note, !Core.siteAllowed(tab.url), on -> {
                    Core.setSiteAllowed(tab.url, !on);
                    App.saveSoon();
                    browser.closePanels();
                    browser.reloadOrStop();
                }));
            }
        }
        if (!App.isPrivate) entry(sheet, R.drawable.ic_sliders, "Settings", () -> browser.open(settings()));
        ScrollView scroll = new ScrollView(browser);
        scroll.addView(sheet);
        back.addView(scroll, Ui.wide(Ui.WRAP));
        return back;
    }

    private void entry(LinearLayout sheet, int icon, String name, Runnable action) {
        sheet.addView(ui.row(icon, name, null, () -> {
            browser.closePanels();
            action.run();
        }));
    }

    private void quick(LinearLayout bar, int icon, String name, boolean enabled, Runnable action) {
        LinearLayout item = ui.column();
        item.setGravity(Gravity.CENTER);
        item.setBackground(ui.pressable(0, 14));
        item.addView(ui.image(icon, ui.text), ui.dp(48), ui.dp(30));
        TextView label = ui.text(name, 12, ui.quiet);
        label.setGravity(Gravity.CENTER);
        item.addView(label);
        item.setEnabled(enabled);
        item.setAlpha(enabled ? 1f : 0.35f);
        item.setOnClickListener(v -> {
            browser.closePanels();
            action.run();
        });
        bar.addView(item, Ui.rest(Ui.FILL));
    }

    private void openPrivate() {
        if (App.HAS_PRIVATE) PrivateActivity.open(browser, "");
        else browser.say("Private tabs need Android 9 or newer");
    }

    // Tabs

    View tabs() {
        LinearLayout page = page(App.isPrivate ? "Private tabs" : "Tabs");
        LinearLayout list = ui.column();
        list.setPadding(ui.dp(12), 0, ui.dp(12), ui.dp(8));
        ScrollView scroll = ui.scroll(list);
        for (Core.TabInfo info : Core.tabs()) {
            Tab tab = browser.tab(info.id);
            if (tab == null) continue;
            boolean here = tab == browser.current();
            String host = Core.describe(tab.url)[1];
            String title = !tab.title.isEmpty() ? tab.title : !host.isEmpty() ? host : tab.url.isEmpty() ? "Empty tab" : tab.url;
            String note = host.isEmpty() ? null : tab.web == null ? host + " · asleep" : host;
            LinearLayout card = ui.row(0, title, note, () -> {
                browser.closePanels();
                browser.select(tab.id);
            });
            card.setMinimumHeight(ui.dp(62));
            card.setPadding(ui.dp(16), ui.dp(6), ui.dp(4), ui.dp(6));
            android.graphics.drawable.GradientDrawable shape = ui.shape(ui.surface, 16);
            if (here) shape.setStroke(ui.dp(2), ui.accent);
            card.setBackground(shape);
            card.setContentDescription((here ? "Current tab: " : "Tab: ") + title);
            card.addView(ui.button(R.drawable.ic_close, "Close " + title, () -> {
                browser.close(tab.id);
                if (!browser.isFinishing()) browser.replace(tabs());
            }), ui.dp(48), ui.dp(48));
            LinearLayout.LayoutParams place = Ui.wide(Ui.WRAP);
            place.bottomMargin = ui.dp(8);
            list.addView(card, place);
            if (here) scroll.post(() -> scroll.scrollTo(0, Math.max(0, card.getTop() - ui.dp(80))));
        }
        page.addView(scroll, fill());
        LinearLayout bottom = ui.bar();
        bottom.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(12));
        if (!App.isPrivate) {
            TextView other = ui.heading("Private tabs", 15);
            other.setGravity(Gravity.CENTER);
            other.setBackground(ui.pressable(ui.surface, 24));
            other.setOnClickListener(v -> {
                browser.closePanels();
                openPrivate();
            });
            LinearLayout.LayoutParams place = Ui.rest(ui.dp(48));
            place.rightMargin = ui.dp(10);
            bottom.addView(other, place);
        }
        bottom.addView(ui.action(App.isPrivate ? "New private tab" : "New tab", () -> {
            browser.closePanels();
            browser.newTab("", 0);
        }), Ui.rest(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    // Bookmarks and history

    private View bookmarks() {
        LinearLayout page = page("Bookmarks");
        List<Core.Page> marks = Core.bookmarks();
        if (marks.isEmpty()) page.addView(note("Nothing here yet. Open a site, then tap Menu and Bookmark."));
        LinearLayout list = ui.column();
        for (Core.Page mark : marks) {
            LinearLayout row = ui.row(R.drawable.ic_star, mark.title, mark.url, () -> browser.load(mark.url));
            row.setPadding(ui.dp(18), ui.dp(7), ui.dp(4), ui.dp(7));
            row.setOnLongClickListener(v -> {
                rename(mark);
                return true;
            });
            row.addView(ui.button(R.drawable.ic_close, "Remove " + mark.title, () -> {
                Core.removeBookmark(mark.url);
                App.saveSoon();
                browser.replace(bookmarks());
            }), ui.dp(48), ui.dp(48));
            list.addView(row);
        }
        if (!marks.isEmpty()) list.addView(note("Hold a bookmark to rename it."));
        page.addView(ui.scroll(list), fill());
        return page;
    }

    private void rename(Core.Page mark) {
        EditText name = ui.field("Name");
        name.setText(mark.title);
        LinearLayout around = ui.column();
        around.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), 0);
        around.addView(name, Ui.wide(ui.dp(48)));
        new AlertDialog.Builder(browser)
                .setTitle("Rename bookmark")
                .setView(around)
                .setPositiveButton("Save", (d, which) -> {
                    Core.bookmark(mark.url, name.getText().toString());
                    App.saveSoon();
                    browser.replace(bookmarks());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private View history() {
        LinearLayout page = page("History");
        EditText search = ui.field("Search history");
        LinearLayout.LayoutParams place = Ui.wide(ui.dp(46));
        place.setMargins(ui.dp(14), 0, ui.dp(14), ui.dp(6));
        page.addView(search, place);
        TextView nothing = note("Nothing here.");
        page.addView(nothing);
        List<Core.Page> visits = new ArrayList<>();
        ListView list = new ListView(browser);
        list.setDivider(null);
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return visits.size();
            }

            @Override
            public Object getItem(int at) {
                return visits.get(at);
            }

            @Override
            public long getItemId(int at) {
                return at;
            }

            @Override
            public View getView(int at, View old, ViewGroup parent) {
                Core.Page visit = visits.get(at);
                CharSequence when = DateUtils.getRelativeDateTimeString(browser, visit.at * 1000, DateUtils.MINUTE_IN_MILLIS, 2 * DateUtils.DAY_IN_MILLIS, 0);
                LinearLayout row = ui.row(R.drawable.ic_clock, visit.title, Core.describe(visit.url)[1] + " · " + when, () -> browser.load(visit.url));
                row.setPadding(ui.dp(18), ui.dp(7), ui.dp(4), ui.dp(7));
                row.addView(ui.button(R.drawable.ic_close, "Forget " + visit.title, () -> {
                    Core.forget(visit);
                    App.saveSoon();
                    visits.remove(visit);
                    notifyDataSetChanged();
                }), ui.dp(48), ui.dp(48));
                return row;
            }
        };
        Runnable fill = () -> {
            visits.clear();
            visits.addAll(Core.history(search.getText().toString(), 500));
            nothing.setVisibility(visits.isEmpty() ? View.VISIBLE : View.GONE);
            adapter.notifyDataSetChanged();
        };
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                fill.run();
            }
        });
        list.setAdapter(adapter);
        fill.run();
        page.addView(list, fill());
        LinearLayout bottom = ui.column();
        bottom.setPadding(ui.dp(12), ui.dp(6), ui.dp(12), ui.dp(12));
        bottom.addView(ui.action("Clear history", () -> clearHistory(fill)), Ui.wide(ui.dp(48)));
        page.addView(bottom);
        return page;
    }

    private void clearHistory(Runnable then) {
        String[] names = {"The last hour", "The last day", "Everything"};
        new AlertDialog.Builder(browser)
                .setTitle("Clear history")
                .setItems(names, (d, which) -> {
                    long now = System.currentTimeMillis() / 1000;
                    Core.clearHistory(which == 0 ? now - 3600 : which == 1 ? now - 86400 : 0);
                    App.saveSoon();
                    browser.say("History cleared");
                    then.run();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // Settings

    private View settings() {
        LinearLayout page = page("Settings");
        LinearLayout list = ui.column();
        list.addView(ui.section("Browsing"));
        choice(list, R.drawable.ic_find, "Search engine", "engine", "duckduckgo", Core.engines(), () -> {});
        choice(list, R.drawable.ic_info, "Page text size", "zoom", "100",
                new String[] {"85", "Small", "100", "Normal", "115", "Large", "130", "Larger", "150", "Largest"}, browser::applySettings);
        choice(list, R.drawable.ic_moon, "Theme", "theme", "system",
                new String[] {"system", "Same as phone", "light", "Light", "dark", "Dark"}, () -> {
                    browser.closePanels();
                    browser.recreate();
                });
        list.addView(ui.row(R.drawable.ic_globe, "Make Tidelight your main browser", "Links from other apps open here", this::openDefaultApps));

        list.addView(ui.section("Privacy and safety"));
        list.addView(ui.toggle(R.drawable.ic_shield, "Block ads and trackers", "A small list, so some ads still show", !Core.get("block", "1").equals("0"), on -> {
            Core.set("block", on ? "1" : "0");
            App.saveSoon();
        }));
        String[] allowed = Core.allowedSites();
        if (allowed.length > 0) {
            list.addView(ui.row(0, "Sites where ads are allowed", String.join(", ", allowed), () -> allowedSites(allowed)));
        }
        if (Build.VERSION.SDK_INT >= 26) {
            list.addView(ui.toggle(R.drawable.ic_unlocked, "Warn about dangerous sites", "Uses Google Safe Browsing, part of your phone's WebView",
                    !Core.get("safe", "1").equals("0"), on -> {
                        Core.set("safe", on ? "1" : "0");
                        App.saveSoon();
                        browser.applySettings();
                    }));
        }
        list.addView(ui.row(R.drawable.ic_clock, "Clear history", null, () -> clearHistory(() -> {})));
        list.addView(ui.row(R.drawable.ic_close, "Delete cookies and site data", "Signs you out of websites", this::deleteSiteData));

        list.addView(ui.section("Tidelight"));
        list.addView(ui.row(R.drawable.ic_info, "About & licenses", "Version " + version(), () -> browser.open(about())));
        page.addView(ui.scroll(list), fill());
        return page;
    }

    /** `values` holds identifier and name of each choice, one after the other. */
    private void choice(LinearLayout list, int icon, String title, String key, String otherwise, String[] values, Runnable then) {
        String now = Core.get(key, otherwise);
        String[] names = new String[values.length / 2];
        int chosen = 0;
        for (int i = 0; i < names.length; i++) {
            names[i] = values[2 * i + 1];
            if (values[2 * i].equals(now)) chosen = i;
        }
        int marked = chosen;
        list.addView(ui.row(icon, title, names[marked], () -> new AlertDialog.Builder(browser)
                .setTitle(title)
                .setSingleChoiceItems(names, marked, (dialog, which) -> {
                    dialog.dismiss();
                    Core.set(key, values[2 * which]);
                    App.saveSoon();
                    browser.replace(settings());
                    then.run();
                })
                .setNegativeButton("Cancel", null)
                .show()));
    }

    private void allowedSites(String[] sites) {
        new AlertDialog.Builder(browser)
                .setTitle("Tap a site to block its ads again")
                .setItems(sites, (d, which) -> {
                    Core.setSiteAllowed("https://" + sites[which] + "/", false);
                    App.saveSoon();
                    browser.replace(settings());
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void openDefaultApps() {
        try {
            browser.startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        } catch (ActivityNotFoundException e) {
            browser.say("Look for default apps in the settings of your phone");
        }
    }

    private void deleteSiteData() {
        new AlertDialog.Builder(browser)
                .setTitle("Delete cookies and site data?")
                .setMessage("You will be signed out of websites.")
                .setPositiveButton("Delete", (d, which) -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                    WebStorage.getInstance().deleteAllData();
                    WebView any = new WebView(browser);
                    any.clearCache(true);
                    any.destroy();
                    browser.say("Deleted");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // About

    private String version() {
        try {
            return browser.getPackageManager().getPackageInfo(browser.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private View about() {
        LinearLayout page = page("About & licenses");
        LinearLayout list = ui.column();
        list.addView(note("Tidelight " + version() + ", a light browser for Android. It has no accounts, sends no statistics, "
                + "and keeps your history, bookmarks and tabs on this phone only."));
        list.addView(ui.row(R.drawable.ic_globe, "Tidelight's page", HOME, () -> open(HOME)));

        list.addView(ui.section("Credit"));
        list.addView(note("Based on ideas and code from Gunwale by Hansolox80 and contributors, used under the MIT License.\n\n"
                + "Tidelight is an unofficial, separate project. It is not made, checked or endorsed by Gunwale's authors, "
                + "so please don't report Tidelight problems to them."));
        list.addView(ui.row(R.drawable.ic_globe, "Gunwale's page", GUNWALE, () -> open(GUNWALE)));
        list.addView(note("From Gunwale: the way typed text is told apart from addresses, and the list of ad and tracker hosts, both changed."));

        list.addView(ui.section("License of Gunwale"));
        list.addView(legal("gunwale-license.txt"));
        list.addView(ui.section("Other software in this app"));
        list.addView(legal("licenses.txt"));
        page.addView(ui.scroll(list), fill());
        return page;
    }

    private void open(String url) {
        browser.closePanels();
        browser.newTab(url, 0);
    }

    private TextView legal(String asset) {
        TextView view = note(read(asset));
        view.setTextSize(12);
        view.setTextIsSelectable(true);
        return view;
    }

    private String read(String asset) {
        try (InputStream in = browser.getAssets().open(asset)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] part = new byte[4096];
            for (int size; (size = in.read(part)) > 0; ) out.write(part, 0, size);
            return out.toString("UTF-8");
        } catch (IOException e) {
            return "Also on " + HOME;
        }
    }
}
