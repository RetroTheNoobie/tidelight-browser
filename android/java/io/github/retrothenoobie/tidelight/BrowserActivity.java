package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.net.URISyntaxException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The browser window: the page, and the bar under it. */
public class BrowserActivity extends Activity {
    /** How many pages stay in memory. The others sleep and load again when they are opened. */
    private static final int AWAKE = 3;
    private static final int FILES = 5;
    /** Where sleeping pages were, kept while the window is made anew for another theme. */
    private static final Map<Long, Bundle> NAPS = new HashMap<>();

    Ui ui;
    Permissions permissions;
    /** Asks for the page with the downloads. */
    static final String DOWNLOADS = "io.github.retrothenoobie.tidelight.DOWNLOADS";
    /** The window that the person sees now, or null. */
    static BrowserActivity front;
    Downloads downloads;
    Panels panels;

    private final Map<Long, Tab> tabs = new LinkedHashMap<>();
    private Tab tab;

    private LinearLayout window;
    private FrameLayout content;
    /** The place of the current page; one of the two holders. */
    private FrameLayout pageHolder;
    private final FrameLayout[] holders = new FrameLayout[2];
    private LinearLayout sides;
    private FrameLayout barPlace;
    private static final int PICK = 77;
    static final int UNLOCK = 78;
    /** An icon on the home screen: the tab that has the site already is used again. */
    static final String SITE = "io.github.retrothenoobie.tidelight.SITE";
    final Keys keys = new Keys(this);
    private ImageView keyButton;
    private Picked picked;
    private int side;
    /** The other page of the split view, or null. */
    private Tab beside;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LinearLayout emptyView;
    private LinearLayout failureView;
    private View progressLine;
    private LinearLayout findBar;
    private EditText findField;
    private TextView findCount;
    private ImageView backButton;
    private ImageView siteIcon;
    private TextView siteText;
    private TextView siteWarning;
    private ImageView reloadButton;
    private TextView tabsButton;
    private FrameLayout panelHolder;
    private final ArrayDeque<View> openPanels = new ArrayDeque<>();
    private FrameLayout screen;

    private View fullscreen;
    private WebChromeClient.CustomViewCallback fullscreenDone;
    private ValueCallback<Uri[]> filesWanted;
    private AlertDialog leaving;

    @Override
    protected void onCreate(Bundle state) {
        ui = new Ui(this);
        super.onCreate(state);
        permissions = new Permissions(this);
        downloads = new Downloads(this);
        panels = new Panels(this);
        build();
        for (Core.TabInfo info : Core.tabs()) know(info).nap = NAPS.remove(info.id);
        NAPS.clear();
        boolean opened = state == null && openFrom(getIntent());
        if (!opened) {
            Tab active = tabs.get(Core.activeTab());
            if (active == null) newTab("", 0);
            else select(active.id);
        }
        if (state == null) openDownloads(getIntent());
    }

    private void openDownloads(Intent intent) {
        if (intent == null || !DOWNLOADS.equals(intent.getAction())) return;
        closePanels();
        downloads.open();
    }

    /** The address another app wants to open, or null. */
    protected String addressIn(Intent intent) {
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) || intent.getData() == null) return null;
        return intent.getDataString();
    }

    private boolean openFrom(Intent intent) {
        if (intent == null || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false;
        String url = addressIn(intent);
        if (url == null || url.isEmpty() || !Core.classify(url).equals("web") || Core.describe(url)[1].isEmpty()) return false;
        closePanels();
        if (intent.getBooleanExtra(SITE, false)) {
            for (Tab each : tabs.values()) {
                if (!each.isEmpty() && Core.describe(each.url)[1].equals(Core.describe(url)[1])) {
                    select(each.id);
                    return true;
                }
            }
        }
        if (tab != null && tab.isEmpty()) load(url);
        else newTab(url, 0);
        return true;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openFrom(intent);
        openDownloads(intent);
    }

    @Override
    protected void onStart() {
        super.onStart();
        App.wipePrivateIfClosed(this);
        Lists.opened(this);
        // Closed private tabs need a moment to end.
        new Handler(Looper.getMainLooper()).postDelayed(() -> App.wipePrivateIfClosed(getApplicationContext()), 2000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        front = this;
        if (tab != null && tab.web != null) tab.web.onResume();
        if (beside != null && beside.web != null) beside.web.onResume();
        tick();
        if (!App.isPrivate) {
            Vault.closed = this::hideVault;
            if (Vault.isOpen()) Vault.used();
            panels.vault.watch();
        }
    }

    /** The vault closed: nothing of it stays on the screen. */
    private void hideVault() {
        for (View panel : openPanels) {
            if (panel.getTag(R.id.vault) != null) {
                closePanels();
                return;
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        panels.vault.rest();
        if (!App.isPrivate) Vault.left();
        front = null;
        if (tab != null && tab.web != null) tab.web.onPause();
        if (beside != null && beside.web != null) beside.web.onPause();
        handler.removeCallbacks(clock);
        CookieManager.getInstance().flush();
        App.saveNow();
        TimeMachine.noteDay();
    }

    @Override
    protected void onStop() {
        super.onStop();
        Lists.closed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        leaveFullscreen();
        if (filesWanted != null) filesWanted.onReceiveValue(null);
        filesWanted = null;
        for (FrameLayout holder : holders) holder.removeAllViews();
        for (Tab each : tabs.values()) {
            if (isFinishing()) {
                each.destroy();
            } else {
                each.sleep();
                if (each.nap != null) NAPS.put(each.id, each.nap);
            }
        }
        App.saveNow();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && level != TRIM_MEMORY_UI_HIDDEN) rest(1);
    }

    // The window

    private void build() {
        window = ui.column();
        content = new FrameLayout(this);
        sides = new LinearLayout(this);
        for (int i = 0; i < 2; i++) {
            int which = i;
            holders[i] = new FrameLayout(this) {
                @Override
                public boolean onInterceptTouchEvent(MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN && beside != null && which != side) changeSide();
                    return false;
                }
            };
            sides.addView(holders[i]);
        }
        holders[1].setVisibility(View.GONE);
        pageHolder = holders[0];
        side = 0;
        turnSides();
        content.addView(sides, Ui.FILL, Ui.FILL);
        emptyView = ui.column();
        emptyView.setBackgroundColor(ui.back);
        content.addView(ui.scroll(emptyView), Ui.FILL, Ui.FILL);
        failureView = ui.column();
        failureView.setGravity(Gravity.CENTER);
        failureView.setPadding(ui.dp(32), ui.dp(24), ui.dp(32), ui.dp(24));
        failureView.setBackgroundColor(ui.back);
        content.addView(failureView, Ui.FILL, Ui.FILL);
        window.addView(content, new LinearLayout.LayoutParams(Ui.FILL, 0, 1));

        progressLine = new View(this);
        progressLine.setBackgroundColor(ui.accent);
        progressLine.setPivotX(0);
        FrameLayout track = new FrameLayout(this);
        track.setBackgroundColor(ui.line);
        track.addView(progressLine, Ui.FILL, Ui.FILL);
        boolean above = Core.get("bar_place", "bottom").equals("top");
        window.addView(track, above ? 0 : 1, Ui.wide(ui.dp(2)));

        buildFindBar();
        window.addView(findBar, Ui.wide(ui.dp(56)));
        barPlace = new FrameLayout(this);
        window.addView(barPlace, above ? 0 : window.getChildCount(), Ui.wide(ui.dp(60 * ui.room)));
        newBar();

        panelHolder = new FrameLayout(this);
        panelHolder.setVisibility(View.GONE);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        screen = new FrameLayout(this);
        screen.setBackgroundColor(ui.back);
        screen.addView(window, Ui.FILL, Ui.FILL);
        screen.addView(panelHolder, Ui.FILL, Ui.FILL);
        setContentView(screen);
    }

    /** The bar with the buttons that are chosen now. */
    void newBar() {
        barPlace.removeAllViews();
        barPlace.addView(buildBar(), Ui.FILL, Ui.FILL);
        if (tab != null) render();
    }

    /** Draws the start page anew after something about it changed. */
    void freshStart() {
        panels.fillStart(emptyView);
    }

    /** Whether the page has something that the vault could fill in. */
    void showKey(boolean on) {
        keyButton.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return tab != null && openPanels.isEmpty() && keys.pressed(event) || super.dispatchKeyEvent(event);
    }

    /** What a shortcut of the keyboard asks for. */
    void act(String what) {
        List<Long> order = new ArrayList<>();
        for (Core.TabInfo each : Core.tabs()) order.add(each.id);
        int at = order.indexOf(tab.id);
        switch (what) {
            case "new": newTab("", 0); break;
            case "close": close(tab.id); break;
            case "reopen": if (!App.isPrivate && Core.closedTabs().length > 0) reopen(0); break;
            case "next": select(order.get((at + 1) % order.size())); break;
            case "last": select(order.get((at + order.size() - 1) % order.size())); break;
            case "address": openAddress(); break;
            case "reload": reloadOrStop(); break;
            case "find": if (tab.web != null && tab.failure == null) openFind(); break;
            case "mark": if (!App.isPrivate) bookmark(); break;
            case "history": if (!App.isPrivate) open(panels.history()); break;
            case "downloads": downloads.open(); break;
            case "back": if (canGoBack()) back(); break;
            case "forward": if (canGoForward()) forward(); break;
            case "private": if (App.isPrivate) newTab("", 0); else panels.openPrivate(); break;
            case "print": panels.extras.print(tab); break;
            case "tabs": open(panels.tabs.view()); break;
            default:
        }
    }

    private void goHome() {
        newTab("", 0);
    }

    private void bookmark() {
        if (tab.isEmpty()) return;
        boolean marked = Core.isBookmarked(tab.url);
        if (marked) Core.removeBookmark(tab.url);
        else Core.bookmark(tab.url, tab.title);
        App.saveSoon();
        say(t(marked ? "Bookmark removed" : "Bookmark added"));
    }

    interface Picked {
        void file(Uri uri);
    }

    /** Lets the person choose a file for Tidelight itself. */
    void pick(String type, Picked then) {
        picked = then;
        try {
            startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE), PICK);
        } catch (ActivityNotFoundException e) {
            picked = null;
            say(t("There is no app to choose files with"));
        }
    }

    private View buildBar() {
        LinearLayout bar = ui.bar();
        bar.setBackgroundColor(ui.back);
        bar.setPadding(ui.dp(4), 0, ui.dp(4), 0);
        backButton = ui.button(R.drawable.ic_back, t("Back"), this::back);
        List<String> chosen = Looks.buttons();
        int wide = ui.dp(chosen.size() > 3 ? 42 : 48);
        if (chosen.contains("back")) bar.addView(backButton, wide, ui.dp(48));
        if (chosen.contains("forward")) bar.addView(ui.button(R.drawable.ic_forward, t("Forward"), this::forward), wide, ui.dp(48));
        if (chosen.contains("home")) bar.addView(ui.button(R.drawable.ic_home, t("Start page"), this::goHome), wide, ui.dp(48));

        LinearLayout pill = ui.bar();
        pill.setBackground(ui.pressable(ui.surface, 23));
        pill.setPadding(ui.dp(14), 0, 0, 0);
        siteIcon = ui.image(R.drawable.ic_lock, ui.quiet);
        siteIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(ui.dp(17), ui.dp(17));
        place.rightMargin = ui.dp(8);
        pill.addView(siteIcon, place);
        siteText = ui.oneLine("", 15, ui.text);
        siteText.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        siteWarning = ui.oneLine(t("Not secure"), 11, ui.warning);
        siteWarning.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout site = ui.column();
        site.addView(siteText);
        site.addView(siteWarning);
        pill.addView(site, Ui.rest(Ui.WRAP));
        pill.setId(R.id.address);
        keyButton = ui.button(R.drawable.ic_key, t("Fill in"), () -> panels.vault.openFor(tab));
        keyButton.setVisibility(panels.vault.found.isEmpty() ? View.GONE : View.VISIBLE);
        pill.addView(keyButton, ui.dp(40), ui.dp(46));
        reloadButton = ui.button(R.drawable.ic_reload, t("Reload"), this::reloadOrStop);
        pill.addView(reloadButton, ui.dp(46), ui.dp(46));
        pill.setOnClickListener(v -> openAddress());
        bar.addView(pill, Ui.rest(ui.dp(46)));

        tabsButton = ui.heading("1", 13);
        tabsButton.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable box = ui.shape(0, 7);
        box.setStroke(ui.dp(2), ui.text);
        tabsButton.setBackground(box);
        FrameLayout tabsPlace = new FrameLayout(this);
        tabsPlace.setId(R.id.tabs);
        tabsPlace.addView(tabsButton, new FrameLayout.LayoutParams(ui.dp(25), ui.dp(25), Gravity.CENTER));
        tabsPlace.setOnClickListener(v -> open(panels.tabs.view()));
        tabsPlace.setOnLongClickListener(v -> {
            newTab("", 0);
            return true;
        });
        if (chosen.contains("new")) bar.addView(ui.button(R.drawable.ic_plus, t("New tab"), () -> newTab("", 0)), wide, ui.dp(48));
        if (chosen.contains("mark")) bar.addView(ui.button(R.drawable.ic_star, t("Bookmark"), this::bookmark), wide, ui.dp(48));
        if (chosen.contains("share")) bar.addView(ui.button(R.drawable.ic_share, t("Share"), () -> {
            if (!tab.isEmpty()) share(tab.url);
        }), wide, ui.dp(48));
        if (chosen.contains("tabs")) bar.addView(tabsPlace, wide, ui.dp(48));
        bar.addView(ui.button(R.drawable.ic_menu, t("Menu"), () -> open(panels.menu(tab))), wide, ui.dp(48));
        return bar;
    }

    private void buildFindBar() {
        findBar = ui.bar();
        findBar.setBackgroundColor(ui.back);
        findBar.setPadding(ui.dp(8), 0, ui.dp(4), 0);
        findBar.setVisibility(View.GONE);
        findField = ui.field(t("Find in page"));
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        findField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                findCount.setText("");
                if (tab != null && tab.web != null) tab.web.findAllAsync(s.toString());
            }
        });
        findField.setOnEditorActionListener((v, action, event) -> {
            findNext(true);
            return true;
        });
        findBar.addView(findField, Ui.rest(ui.dp(44)));
        findCount = ui.text("", 13, ui.quiet);
        findCount.setPadding(ui.dp(8), 0, ui.dp(4), 0);
        findBar.addView(findCount);
        findBar.addView(ui.button(R.drawable.ic_up, t("Previous match"), () -> findNext(false)), ui.dp(44), ui.dp(48));
        findBar.addView(ui.button(R.drawable.ic_down, t("Next match"), () -> findNext(true)), ui.dp(44), ui.dp(48));
        findBar.addView(ui.button(R.drawable.ic_close, t("Close search"), this::closeFind), ui.dp(44), ui.dp(48));
    }

    /** Draws what the current tab shows. */
    private void render() {
        if (tab == null) return;
        String[] site = Core.describe(tab.url);
        boolean empty = tab.isEmpty();
        boolean bad = site[0].equals("insecure") || (tab.failure != null && tab.unsafe);
        siteIcon.setImageResource(empty ? R.drawable.ic_find : bad ? R.drawable.ic_unlocked
                : site[0].equals("secure") ? R.drawable.ic_lock : R.drawable.ic_globe);
        int tint = bad ? ui.warning : ui.quiet;
        siteIcon.setImageTintList(android.content.res.ColorStateList.valueOf(tint));
        String shown = empty ? t("Search or address") : site[1].isEmpty() ? tab.url : site[1];
        siteText.setText(shown);
        siteText.setTextColor(empty ? ui.quiet : ui.text);
        siteWarning.setVisibility(bad ? View.VISIBLE : View.GONE);
        findViewById(R.id.address).setContentDescription(
                empty ? t("Search or address") : (t("Address:") + " ") + shown + (bad ? t(", not secure") : site[0].equals("secure") ? t(", encrypted") : ""));
        reloadButton.setVisibility(empty ? View.GONE : View.VISIBLE);
        reloadButton.setImageResource(tab.loading ? R.drawable.ic_close : R.drawable.ic_reload);
        reloadButton.setContentDescription(tab.loading ? t("Stop") : t("Reload"));
        tabsButton.setText(tabs.size() > 99 ? "∞" : "" + tabs.size());
        ((View) tabsButton.getParent()).setContentDescription(tabs.size() == 1 ? t("1 tab open") : tabs.size() + " " + t("tabs open"));
        boolean canGoBack = canGoBack();
        backButton.setEnabled(canGoBack);
        backButton.setAlpha(canGoBack ? 1f : 0.35f);

        View start = (View) emptyView.getParent();
        if (empty && start.getVisibility() != View.VISIBLE || empty && emptyView.getChildCount() == 0) panels.fillStart(emptyView);
        start.setVisibility(empty ? View.VISIBLE : View.GONE);
        failureView.setVisibility(tab.failure != null ? View.VISIBLE : View.GONE);
        sides.setVisibility(empty || tab.failure != null ? View.INVISIBLE : View.VISIBLE);
        if (tab.failure != null) {
            failureView.removeAllViews();
            TextView title = ui.heading(tab.failure[0], 21);
            title.setGravity(Gravity.CENTER);
            failureView.addView(title);
            TextView text = ui.text(tab.failure[1], 15, ui.quiet);
            text.setGravity(Gravity.CENTER);
            text.setPadding(0, ui.dp(10), 0, ui.dp(22));
            failureView.addView(text);
            if (tab.failure.length == 4) {
                failureView.addView(ui.action(t("Go back"), this::leaveFailure), new LinearLayout.LayoutParams(Ui.WRAP, ui.dp(48)));
                String instead = tab.failure[3];
                TextView on = ui.text(tab.failure[2], 15, ui.warning);
                on.setGravity(Gravity.CENTER);
                on.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
                on.setOnClickListener(v -> {
                    Core.allowUnencrypted(instead);
                    load(instead);
                });
                failureView.addView(on);
            } else {
                failureView.addView(ui.action(t("Try again"), this::reloadOrStop), new LinearLayout.LayoutParams(Ui.WRAP, ui.dp(48)));
                String behind = Core.behind(tab.failedUrl == null ? "" : tab.failedUrl);
                if (!behind.isEmpty()) {
                    // The link went through a service that counts clicks, and that is what failed or was blocked.
                    TextView on = ui.text(t("Go straight to") + " " + Core.describe(behind)[1], 15, ui.accent);
                    on.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), 0);
                    on.setOnClickListener(v -> load(behind));
                    failureView.addView(on, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
                }
                if (tab.checkable) {
                    String failed = tab.failedUrl;
                    TextView check = ui.text(t("Find out what is wrong"), 15, ui.accent);
                    check.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
                    check.setOnClickListener(v -> Checkup.open(this, failed));
                    failureView.addView(check, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
                }
            }
        }
        showProgress(tab);
    }

    void showProgress(Tab changed) {
        if (changed != tab) return;
        boolean loading = tab.loading && tab.progress < 100;
        progressLine.setVisibility(loading ? View.VISIBLE : View.INVISIBLE);
        progressLine.setScaleX(Math.max(tab.progress, 6) / 100f);
    }

    /** Something about a tab is different now. */
    void changed(Tab changed) {
        if (!tabs.containsKey(changed.id)) return;
        Core.updateTab(changed.id, changed.url, changed.title);
        App.saveSoon();
        if (changed == tab) render();
    }

    void say(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    // Tabs

    boolean isCurrent(Tab other) {
        return other == tab && !isFinishing() && !isDestroyed();
    }

    Tab current() {
        return tab;
    }

    Tab tab(long id) {
        return tabs.get(id);
    }

    private Tab add(String url, long parent) {
        return know(Core.newTab(url, parent));
    }

    private Tab know(Core.TabInfo info) {
        Tab known = new Tab(info);
        for (Core.TabMore more : Core.tabsMore()) if (more.id == info.id) known.muted = more.muted;
        tabs.put(info.id, known);
        return known;
    }

    /** A tab that the core made. */
    Tab know(long id) {
        for (Core.TabInfo info : Core.tabs()) if (info.id == id) return know(info);
        return null;
    }

    void reopen(int place) {
        Tab again = know(Core.reopen(place));
        if (again != null) select(again.id);
    }

    /** The core has other tabs now: those of another workspace. */
    /** Ends all pages, before something changes that they were made with. */
    void forgetPages() {
        endSplit();
        closeFind();
        leaveFullscreen();
        pageHolder.removeAllViews();
        for (Tab each : tabs.values()) each.destroy();
        tabs.clear();
        tab = null;
    }

    void readTabs() {
        forgetPages();
        for (Core.TabInfo info : Core.tabs()) know(info);
        if (tabs.isEmpty()) newTab("", 0);
        else select(Core.activeTab());
    }

    // Two pages at once. One of them is the current tab, and the bar belongs to it.

    boolean isSplit() {
        return beside != null;
    }

    void split(long id) {
        Tab other = tabs.get(id);
        if (other == null || other == tab) return;
        endSplit();
        beside = other;
        FrameLayout place = holders[1 - side];
        place.setVisibility(View.VISIBLE);
        if (other.web == null) {
            other.web = Pages.make(this, other);
            if (other.web == null) {
                noJar(other);
                return;
            }
            Bundle nap = other.nap;
            other.nap = null;
            if (nap == null || other.web.restoreState(nap) == null) Pages.open(other.web, other.url, "");
        }
        if (other.web.getParent() != null) ((ViewGroup) other.web.getParent()).removeView(other.web);
        place.addView(other.web, Ui.FILL, Ui.FILL);
        other.web.onResume();
        markSide();
        rest(AWAKE);
    }

    void endSplit() {
        if (beside == null) return;
        holders[1 - side].removeAllViews();
        holders[1 - side].setVisibility(View.GONE);
        if (beside.web != null) beside.web.onPause();
        beside = null;
        markSide();
    }

    /** The other page was touched: the bar belongs to it from now on. */
    private void changeSide() {
        Tab other = beside;
        beside = tab;
        tab = other;
        side = 1 - side;
        pageHolder = holders[side];
        closeFind();
        Core.select(tab.id);
        tab.seen = SystemClock.elapsedRealtime();
        App.saveSoon();
        markSide();
        render();
    }

    private void markSide() {
        for (int i = 0; i < 2; i++) {
            android.graphics.drawable.GradientDrawable edge = ui.shape(0, 0);
            edge.setStroke(ui.dp(2), i == side ? ui.accent : ui.line);
            holders[i].setForeground(beside == null ? null : edge);
        }
    }

    private void turnSides() {
        boolean wide = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        sides.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        for (FrameLayout holder : holders) {
            holder.setLayoutParams(wide ? new LinearLayout.LayoutParams(0, Ui.FILL, 1) : new LinearLayout.LayoutParams(Ui.FILL, 0, 1));
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration changed) {
        super.onConfigurationChanged(changed);
        turnSides();
    }

    // Sleeping

    /** Lets tabs sleep that were not in front for the time that the person chose. */
    private final Runnable clock = this::tick;

    private void tick() {
        handler.removeCallbacks(clock);
        int minutes = Energy.saves() ? 5 : Core.number("sleep", 30);
        long now = SystemClock.elapsedRealtime();
        boolean more = false;
        for (Tab each : tabs.values()) {
            if (each.web == null || each == tab || each == beside || each.typed || minutes == 0) continue;
            if (now - each.seen >= minutes * 60_000L) each.sleep();
            else more = true;
        }
        if (more) handler.postDelayed(clock, 60_000);
    }

    /** All but the current one. */
    void restNow() {
        for (Tab each : tabs.values()) if (each != tab && each != beside) each.sleep();
    }

    void newTab(String url, long parent) {
        if (url.isEmpty() && !App.isPrivate && Core.get("start", "").equals("site")) url = Core.get("start_url", "");
        select(add(url, parent).id);
    }

    /** A tab that waits: its page loads when it is opened. */
    void newTabBehind(String url) {
        add(url, tab.id);
        App.saveSoon();
        render();
        say(t("Opened in a new tab"));
    }

    void select(long id) {
        Tab next = tabs.get(id);
        if (next == null) return;
        if (next == beside) {
            changeSide();
            return;
        }
        closeFind();
        leaveFullscreen();
        if (tab != null && tab != next && tab.web != null) {
            Pictures.take(tab);
            tab.seen = SystemClock.elapsedRealtime();
            tab.web.onPause();
        }
        pageHolder.removeAllViews();
        tab = next;
        Core.select(id);
        App.saveSoon();
        if (tab.web == null && tab.failure == null && (tab.nap != null || !tab.url.isEmpty())) wake();
        if (tab.web != null) {
            show(tab.web);
            tab.web.onResume();
        }
        rest(AWAKE);
        tick();
        render();
    }

    private void show(WebView web) {
        if (web.getParent() != null) ((ViewGroup) web.getParent()).removeView(web);
        pageHolder.addView(web, Ui.FILL, Ui.FILL);
        if (openPanels.isEmpty()) web.requestFocus();
    }

    /** Better no page than one with the sign-ins of another workspace. */
    private void noJar(Tab other) {
        other.failure = new String[] {t("This page didn't open"), t("This workspace has sign-ins of its own, and the Android System WebView of this phone can't keep them apart now. Update it, or turn that off for this workspace.")};
        other.failedUrl = other.url;
    }

    private void wake() {
        tab.web = Pages.make(this, tab);
        if (tab.web == null) {
            noJar(tab);
            return;
        }
        Bundle nap = tab.nap;
        tab.nap = null;
        if (nap == null || tab.web.restoreState(nap) == null) tab.web.loadUrl(tab.url);
    }

    /** Puts the tabs that were not used for longest to sleep. */
    private void rest(int keep) {
        List<Long> awake = new ArrayList<>();
        int most = Energy.saves() ? 1 : keep == AWAKE ? Core.number("awake", AWAKE) : keep;
        for (Tab each : tabs.values()) {
            if (each.web == null) continue;
            // What was typed would be lost, and the other half of the screen would go dark.
            if (each != tab && (each.typed && keep != 1 || each == beside)) most = Math.max(1, most - 1);
            else awake.add(each.id);
        }
        for (long id : Core.toSleep(most, awake)) tabs.get(id).sleep();
    }

    void close(long id) {
        if (beside != null && (id == beside.id || tab != null && id == tab.id)) {
            // The one that stays gets the whole window.
            if (id == tab.id) changeSide();
            endSplit();
        }
        Tab closed = tabs.remove(id);
        if (closed == null) return;
        Pictures.forgetTab(id);
        long next = Core.closeTab(id);
        App.saveSoon();
        if (closed == tab) {
            closeFind();
            leaveFullscreen();
            pageHolder.removeAllViews();
            tab = null;
        }
        closed.destroy();
        if (tabs.isEmpty()) {
            if (App.isPrivate) finishAndRemoveTask();
            else newTab("", 0);
        } else if (tab == null) {
            select(next);
        } else {
            render();
        }
    }

    void closeAll() {
        closePanels();
        for (Long id : new ArrayList<>(tabs.keySet())) {
            if (tab == null || id != tab.id) close(id);
        }
        // The last one closes the private window, or leaves an empty tab.
        if (tab != null) close(tab.id);
    }

    void openWindow(Tab opener, Message result) {
        Tab opened = add("", opener.id);
        opened.web = Pages.make(this, opened);
        if (opened.web == null) {
            noJar(opened);
            return;
        }
        opened.url = "about:blank";
        ((WebView.WebViewTransport) result.obj).setWebView(opened.web);
        result.sendToTarget();
        select(opened.id);
    }

    void pageDied(Tab died, boolean crashed) {
        if (died == tab) {
            leaveFullscreen();
            pageHolder.removeAllViews();
        }
        if (died == beside) endSplit();
        died.destroy();
        died.failure = new String[] {t("This page stopped"), crashed
                ? t("Something in the page made it fail. Your other tabs are fine.")
                : t("Your phone needed the memory for something else. Your other tabs are fine.")};
        died.failedUrl = died.url;
        died.checkable = false;
        changed(died);
    }

    /** What was opening turned out to be no page. */
    void staysOnPage(Tab other) {
        if (other.web == null) return;
        String url = other.web.getUrl();
        other.loading = false;
        if (url != null && !url.equals("about:blank")) {
            other.url = url;
            changed(other);
        } else if (other.parent != 0) {
            close(other.id);
        } else {
            if (other == tab) pageHolder.removeAllViews();
            other.destroy();
            other.url = "";
            changed(other);
        }
    }

    // Going places

    /** Opens a website in this tab. */
    void load(String address) {
        String gate = Core.gate(address, false);
        String url = gate.isEmpty() ? address : gate;
        closePanels();
        closeFind();
        tab.failure = null;
        tab.nap = null;
        tab.url = url;
        tab.title = "";
        tab.loading = true;
        tab.progress = 0;
        if (tab.web == null) {
            tab.web = Pages.make(this, tab);
            if (tab.web == null) {
                noJar(tab);
                changed(tab);
                return;
            }
            show(tab.web);
            rest(AWAKE);
        }
        Pages.open(tab.web, url, "");
        changed(tab);
    }

    /** Opens what was typed. */
    void go(String text) {
        String[] target = Core.resolve(text);
        switch (target[0]) {
            case "web":
                load(target[1]);
                break;
            case "external":
                closePanels();
                askToLeave(tab, target[1]);
                break;
            case "refused":
                say(t("Tidelight doesn't open this kind of address"));
                break;
            default:
                closePanels();
        }
    }

    private boolean canGoBack() {
        return tab.failure != null || tab.parent != 0 && tabs.containsKey(tab.parent) || tab.web != null && tab.web.canGoBack();
    }

    /** One step back; false when there is nowhere to go. */
    private boolean goBack() {
        if (tab.failure != null && tab.web != null) {
            String shown = tab.web.getUrl();
            if (shown != null && !Pages.afterScheme(shown).equals(Pages.afterScheme(tab.failedUrl)) && !shown.equals("about:blank")) {
                // The failed page never replaced the one before it.
                tab.failure = null;
                tab.url = shown;
                changed(tab);
                return true;
            }
        }
        if (tab.web != null && tab.web.canGoBack()) {
            tab.failure = null;
            tab.web.goBack();
            render();
            return true;
        }
        if (tab.parent != 0 && tabs.containsKey(tab.parent)) {
            close(tab.id);
            return true;
        }
        if (tab.failure != null) {
            // Nothing before the failed page: an empty tab.
            pageHolder.removeAllViews();
            tab.destroy();
            tab.failure = null;
            tab.nap = null;
            tab.url = "";
            changed(tab);
            return true;
        }
        return false;
    }

    private void leaveFailure() {
        if (!goBack()) close(tab.id);
    }

    private void back() {
        goBack();
    }

    boolean canGoForward() {
        return tab.web != null && tab.web.canGoForward();
    }

    void forward() {
        if (!canGoForward()) return;
        tab.failure = null;
        tab.web.goForward();
        render();
    }

    /** Also a page that is still loading, so that a change counts for it. */
    void reload() {
        if (tab.loading) reloadOrStop();
        reloadOrStop();
    }

    void reloadOrStop() {
        if (tab.loading && tab.web != null) {
            tab.web.stopLoading();
            tab.loading = false;
            render();
        } else if (tab.failure != null || tab.web == null) {
            load(tab.failedUrl != null && tab.failure != null ? tab.failedUrl : tab.url);
        } else {
            tab.web.reload();
        }
    }

    void setDesktop(boolean desktop) {
        tab.desktop = desktop;
        Core.setDesktop(tab.id, desktop);
        App.saveSoon();
        if (tab.web == null) return;
        Pages.applyDesktop(tab.web, desktop);
        tab.web.reload();
    }

    void applySettings() {
        for (Tab each : tabs.values()) if (each.web != null) Pages.applySettings(each.web, each.url);
    }

    void applyScripts() {
        for (Tab each : tabs.values()) if (each.web != null) Pages.applyScripts(each.web, each);
    }

    @Override
    public void onBackPressed() {
        if (fullscreen != null) leaveFullscreen();
        else if (!openPanels.isEmpty()) closePanel();
        else if (findBar.getVisibility() == View.VISIBLE) closeFind();
        else if (!goBack()) moveTaskToBack(true);
    }

    // Panels over the window

    /** The tag of a panel that is made anew when it comes into view again. */
    interface Again {
        View view();
    }

    void open(View panel) {
        hideKeyboard();
        if (!openPanels.isEmpty()) openPanels.peek().setVisibility(View.GONE);
        openPanels.push(panel);
        panelHolder.addView(panel, Ui.FILL, Ui.FILL);
        panelHolder.setVisibility(View.VISIBLE);
        window.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    /** Shows a panel again after something in it changed, at the same place. */
    void replace(View panel) {
        if (!openPanels.isEmpty()) {
            View old = openPanels.pop();
            panelHolder.removeView(old);
            ScrollView from = scrollIn(old);
            ScrollView to = scrollIn(panel);
            if (from != null && to != null) to.post(() -> to.scrollTo(0, from.getScrollY()));
        }
        openPanels.push(panel);
        panelHolder.addView(panel, Ui.FILL, Ui.FILL);
    }

    boolean hasPanel() {
        return !openPanels.isEmpty();
    }

    private static ScrollView scrollIn(View view) {
        if (view instanceof ScrollView) return (ScrollView) view;
        if (view instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
                ScrollView found = scrollIn(((ViewGroup) view).getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    void closePanel() {
        closePanel(true);
    }

    private void closePanel(boolean shownNext) {
        if (openPanels.isEmpty()) return;
        hideKeyboard();
        panelHolder.removeView(openPanels.pop());
        if (!openPanels.isEmpty()) {
            View next = openPanels.peek();
            next.setVisibility(View.VISIBLE);
            // The page that was closed may have changed what this one tells.
            if (shownNext) refresh();
            return;
        }
        panelHolder.setVisibility(View.GONE);
        window.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        // Bookmarks may have changed.
        if (tab != null && tab.isEmpty()) panels.fillStart(emptyView);
        if (tab != null) render();
    }

    /** Makes the panel in front anew, if it is one that can change. */
    void refresh() {
        if (!openPanels.isEmpty() && openPanels.peek().getTag() instanceof Again) replace(((Again) openPanels.peek().getTag()).view());
    }

    void closePanels() {
        while (!openPanels.isEmpty()) closePanel(false);
    }

    private void openAddress() {
        String text = tab.url.equals("about:blank") ? "" : tab.url;
        EditText field = ui.field(t("Search or type an address"));
        field.setText(text);
        open(panels.address(field));
        field.requestFocus();
        field.selectAll();
        field.post(() -> keyboard().showSoftInput(field, 0));
    }

    private InputMethodManager keyboard() {
        return (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
    }

    private void hideKeyboard() {
        keyboard().hideSoftInputFromWindow(screen.getWindowToken(), 0);
    }

    // Find in page

    void openFind() {
        if (tab.web == null) return;
        findBar.setVisibility(View.VISIBLE);
        findField.setText("");
        findField.requestFocus();
        findField.post(() -> keyboard().showSoftInput(findField, 0));
        tab.web.setFindListener((at, count, done) -> {
            if (findField.length() > 0) findCount.setText(count == 0 ? t("None") : (at + 1) + " " + t("of") + " " + count);
        });
    }

    private void findNext(boolean forward) {
        if (tab.web != null) tab.web.findNext(forward);
        hideKeyboard();
    }

    private void closeFind() {
        if (findBar.getVisibility() != View.VISIBLE) return;
        findBar.setVisibility(View.GONE);
        hideKeyboard();
        if (tab != null && tab.web != null) {
            tab.web.clearMatches();
            tab.web.setFindListener(null);
            tab.web.requestFocus();
        }
    }

    // Fullscreen video

    void enterFullscreen(View view, WebChromeClient.CustomViewCallback done) {
        if (fullscreen != null) {
            done.onCustomViewHidden();
            return;
        }
        closePanels();
        fullscreen = view;
        fullscreenDone = done;
        view.setBackgroundColor(0xFF000000);
        screen.addView(view, Ui.FILL, Ui.FILL);
        window.setVisibility(View.INVISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void leaveFullscreen() {
        if (fullscreen == null) return;
        screen.removeView(fullscreen);
        fullscreen = null;
        window.setVisibility(View.VISIBLE);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Back to what the theme asks for: dark symbols on a light bar, or none of that.
        int flags = 0;
        if (!ui.dark) {
            flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 27) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(flags);
        WebChromeClient.CustomViewCallback done = fullscreenDone;
        fullscreenDone = null;
        done.onCustomViewHidden();
    }

    // Files for pages

    boolean chooseFiles(ValueCallback<Uri[]> chosen, WebChromeClient.FileChooserParams params) {
        if (filesWanted != null) filesWanted.onReceiveValue(null);
        filesWanted = chosen;
        Intent intent = params.createIntent();
        if (params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(intent, FILES);
        } catch (ActivityNotFoundException e) {
            filesWanted = null;
            say(t("There is no app to choose files with"));
            return false;
        }
        return true;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == UNLOCK) {
            panels.vault.answered(result == RESULT_OK);
            return;
        }
        if (request == PICK && picked != null) {
            Picked then = picked;
            picked = null;
            if (result == RESULT_OK && data != null && data.getData() != null && "content".equals(data.getData().getScheme())) then.file(data.getData());
            return;
        }
        if (request != FILES || filesWanted == null) return;
        List<Uri> files = new ArrayList<>();
        if (result == RESULT_OK && data != null) {
            ClipData many = data.getClipData();
            if (many != null) for (int i = 0; i < many.getItemCount(); i++) addFile(files, many.getItemAt(i).getUri());
            else addFile(files, data.getData());
        }
        filesWanted.onReceiveValue(files.isEmpty() ? null : files.toArray(new Uri[0]));
        filesWanted = null;
    }

    /** Another app can answer with any address; one that leads to our own files is not for websites. */
    private void addFile(List<Uri> files, Uri file) {
        if (file == null || !"content".equals(file.getScheme()) || String.valueOf(file.getAuthority()).startsWith(getPackageName())) return;
        files.add(file);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        permissions.answered(request, names, results);
    }

    // Links

    boolean longPress(Tab pressed) {
        if (pressed.web == null) return false;
        WebView.HitTestResult hit = pressed.web.getHitTestResult();
        int type = hit.getType();
        if (type == WebView.HitTestResult.IMAGE_TYPE) {
            linkMenu(pressed, null, hit.getExtra());
            return true;
        }
        if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return false;
        // Only this answers with the link and the picture both.
        pressed.web.requestFocusNodeHref(new Handler(Looper.getMainLooper(), message -> {
            linkMenu(pressed, message.getData().getString("url"),
                    type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ? message.getData().getString("src") : null);
            return true;
        }).obtainMessage());
        return true;
    }

    private void linkMenu(Tab pressed, String link, String picture) {
        if (!isCurrent(pressed)) return;
        List<String> names = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (link != null && !Core.describe(link)[1].isEmpty()) {
            names.add(t("Open in new tab"));
            actions.add(() -> newTabBehind(link));
            if (App.HAS_PRIVATE && !App.isPrivate) {
                names.add(t("Open in private tab"));
                actions.add(() -> PrivateActivity.open(this, link));
            }
            names.add(t("Copy link"));
            actions.add(() -> copy(link));
            names.add(t("Share link"));
            actions.add(() -> share(link));
        }
        if (picture != null && !Core.describe(picture)[1].isEmpty()) {
            names.add(t("Save picture"));
            actions.add(() -> downloads.offer(pressed, picture, pressed.web == null ? null : pressed.web.getSettings().getUserAgentString(), null, null, 0));
        }
        if (names.isEmpty()) return;
        new AlertDialog.Builder(this)
                .setTitle(link != null ? link : picture)
                .setItems(names.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    void copy(String text) {
        ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Link", text));
        say(t("Copied"));
    }

    void share(String url) {
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url);
        startActivity(Intent.createChooser(intent, t("Share link")));
    }

    /** A page or a person wants to open something that belongs to another app. */
    void askToLeave(Tab from, String url) {
        if (!isCurrent(from) || leaving != null) return;
        String[] fallback = {null};
        Intent intent;
        try {
            intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
        } catch (URISyntaxException e) {
            return;
        }
        fallback[0] = intent.getStringExtra("browser_fallback_url");
        // A link may only say what it wants, not which part of which app gets it or with what rights.
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.setComponent(null);
        intent.setSelector(null);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        String scheme = intent.getData() == null ? "" : String.valueOf(intent.getData().getScheme()).toLowerCase(java.util.Locale.ROOT);
        if (scheme.equals("file") || scheme.equals("content") || scheme.equals("javascript") || getPackageName().equals(intent.getPackage())) return;
        String site = Core.describe(from.url)[1];
        leaving = new AlertDialog.Builder(this)
                .setTitle(t("Open another app?"))
                .setMessage((site.isEmpty() ? t("This") : site) + " " + t("wants to open a link outside Tidelight."))
                .setPositiveButton(t("Open"), (d, which) -> {
                    try {
                        startActivity(intent);
                    } catch (ActivityNotFoundException | SecurityException e) {
                        if (fallback[0] != null && Core.classify(fallback[0]).equals("web") && isCurrent(from)) load(fallback[0]);
                        else say(t("No app on this phone can open it"));
                    }
                })
                .setNegativeButton(t("Stay here"), null)
                .setOnDismissListener(d -> leaving = null)
                .show();
        if (from.loading && from.web != null && !url.equals(from.web.getUrl())) staysOnPage(from);
    }

    /** A site protected by a name and a password of the old kind. */
    void askForPassword(Tab from, HttpAuthHandler handler, String host) {
        if (!isCurrent(from)) {
            handler.cancel();
            return;
        }
        EditText name = ui.field(t("Name"));
        EditText password = ui.field(t("Password"));
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout fields = ui.column();
        fields.setPadding(ui.dp(18), ui.dp(10), ui.dp(18), 0);
        fields.addView(name, Ui.wide(ui.dp(48)));
        fields.addView(password, Ui.wide(ui.dp(48)));
        boolean[] answered = {false};
        new AlertDialog.Builder(this)
                .setTitle(host + " " + t("asks for a password"))
                .setView(fields)
                .setPositiveButton(t("Sign in"), (d, which) -> {
                    answered[0] = true;
                    handler.proceed(name.getText().toString(), password.getText().toString());
                })
                .setNegativeButton(t("Cancel"), null)
                .setOnDismissListener(d -> {
                    if (!answered[0]) handler.cancel();
                })
                .show();
    }
}
