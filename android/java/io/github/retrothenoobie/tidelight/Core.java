package io.github.retrothenoobie.tidelight;

import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The way to the Rust library. The numbers are the same as in core/src/lib.rs. */
final class Core {
    static {
        System.loadLibrary("tidelight");
    }

    private Core() {}

    private static native byte[] call(int op, byte[] args);

    private static String[] ask(int op, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String arg : args) {
            byte[] text = (arg == null ? "" : arg).getBytes(StandardCharsets.UTF_8);
            out.write(ByteBuffer.allocate(4).putInt(text.length).array(), 0, 4);
            out.write(text, 0, text.length);
        }
        byte[] answer = call(op, out.toByteArray());
        if (answer == null) {
            Log.e("Tidelight", "The core failed at operation " + op);
            return new String[0];
        }
        List<String> fields = new ArrayList<>();
        ByteBuffer in = ByteBuffer.wrap(answer);
        while (in.remaining() >= 4) {
            byte[] text = new byte[in.getInt()];
            in.get(text);
            fields.add(new String(text, StandardCharsets.UTF_8));
        }
        return fields.toArray(new String[0]);
    }

    private static String one(int op, String... args) {
        String[] answer = ask(op, args);
        return answer.length == 0 ? "" : answer[0];
    }

    private static boolean yes(int op, String... args) {
        return "1".equals(one(op, args));
    }

    private static long number(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String flag(boolean value) {
        return value ? "1" : "0";
    }

    static void start(String dir, boolean isPrivate) {
        ask(1, dir, flag(isPrivate));
    }

    /** Writes what changed. May take a moment. */
    static boolean save() {
        return yes(29);
    }

    static final class TabInfo {
        long id;
        String url;
        String title;
        long parent;
        boolean desktop;
    }

    static List<TabInfo> tabs() {
        String[] a = ask(2);
        List<TabInfo> tabs = new ArrayList<>();
        for (int i = 1; i + 4 < a.length; i += 5) {
            TabInfo tab = new TabInfo();
            tab.id = number(a[i]);
            tab.url = a[i + 1];
            tab.title = a[i + 2];
            tab.parent = number(a[i + 3]);
            tab.desktop = "1".equals(a[i + 4]);
            tabs.add(tab);
        }
        return tabs;
    }

    static long activeTab() {
        return number(one(2));
    }

    static long newTab(String url, long parent) {
        return number(one(3, url, "" + parent));
    }

    /** Returns the tab that is active now, or 0 when none is left. */
    static long closeTab(long id) {
        return number(one(4, "" + id));
    }

    static void select(long id) {
        ask(5, "" + id);
    }

    static void updateTab(long id, String url, String title) {
        ask(6, "" + id, url, title);
    }

    static void setDesktop(long id, boolean desktop) {
        ask(7, "" + id, flag(desktop));
    }

    static List<Long> toSleep(int keep, List<Long> live) {
        String[] args = new String[live.size() + 1];
        args[0] = "" + keep;
        for (int i = 0; i < live.size(); i++) args[i + 1] = "" + live.get(i);
        List<Long> ids = new ArrayList<>();
        for (String id : ask(8, args)) ids.add(number(id));
        return ids;
    }

    /** What typed text means: {kind, address}, with the kind web, external, refused or empty. */
    static String[] resolve(String text) {
        String[] answer = ask(9, text);
        return answer.length == 2 ? answer : new String[] {"empty", ""};
    }

    /** What a link is: web, external or refused. */
    static String classify(String url) {
        return one(10, url);
    }

    /** {secure, insecure or none; host}. */
    static String[] describe(String url) {
        String[] answer = ask(11, url);
        return answer.length == 2 ? answer : new String[] {"none", ""};
    }

    /** Whether a part of a page is left out. `accept` and `dest` are headers of its request, or empty. */
    static boolean shouldBlock(String page, String request, String accept, String dest) {
        return yes(40, page, request, accept, dest);
    }

    /** Takes a moment. */
    static void readRules() {
        ask(41);
    }

    static final class BlockList {
        String id;
        String name;
        String home;
        String license;
        boolean used;
        boolean here;
        long fresh;
        /** connection, server, content, storage, or empty. */
        String reason;
    }

    static List<BlockList> lists() {
        String[] a = ask(42);
        List<BlockList> lists = new ArrayList<>();
        for (int i = 0; i + 7 < a.length; i += 8) {
            BlockList list = new BlockList();
            list.id = a[i];
            list.name = a[i + 1];
            list.home = a[i + 2];
            list.license = a[i + 3];
            list.used = "1".equals(a[i + 4]);
            list.here = "1".equals(a[i + 5]);
            list.fresh = number(a[i + 6]);
            list.reason = a[i + 7];
            lists.add(list);
        }
        return lists;
    }

    /** Seconds until the next one, then identifier, address and mark of each list that is due. */
    static String[] listsDue() {
        return ask(43);
    }

    /** Returns the reason why it can't be used, or nothing. Takes a moment. */
    static String listArrived(String id, int status, String tag, String file) {
        return one(44, id, "" + status, tag, file);
    }

    /** The script that hides what the lists name on a page. */
    static String hideOn(String page) {
        return one(45, page);
    }

    /** The same for classes and ids that were found on it. */
    static String hideNamed(String page, List<String> names) {
        String[] args = new String[names.size() + 1];
        args[0] = page;
        for (int i = 0; i < names.size(); i++) args[i + 1] = names.get(i);
        return one(46, args);
    }

    /** The script that tells them. */
    static final String NAMES = one(47);

    static String startScript() {
        return one(48, flag(Energy.saves()));
    }

    static String rules() {
        return one(49);
    }

    /** Null if they can't be kept; else the lines that do nothing. */
    static List<String> setRules(String text) {
        String[] a = ask(50, text);
        if (a.length == 0 || !"1".equals(a[0])) return null;
        return new ArrayList<>(java.util.Arrays.asList(a).subList(1, a.length));
    }

    static void refreshLists() {
        ask(51);
    }

    // Privacy

    /** What to open instead of an address; empty when only the warning page is left. */
    static String gate(String url, boolean redirect) {
        return one(80, url, flag(redirect));
    }

    static void allowUnencrypted(String url) {
        ask(81, url);
    }

    /** The http address of a page that Tidelight tried over https, or nothing. */
    static String downgrade(String url) {
        return one(82, url);
    }

    /** Where a link through an advertising site leads in the end, or nothing. */
    static String target(String url) {
        return one(83, url);
    }

    static String privacyLevel() {
        return one(84);
    }

    static void setPrivacyLevel(String level) {
        ask(85, level);
    }

    static boolean privacyOff(String url) {
        return yes(86, url);
    }

    static void setPrivacyOff(String url, boolean off) {
        ask(87, url, flag(off));
    }

    static boolean protects(String name) {
        return yes(88, name);
    }

    // Address bar

    /** The typed start of an address with its rest, or nothing. */
    static String complete(String typed) {
        return one(90, typed);
    }

    /** Keyword, name and address of each engine of the person. */
    static String[] ownEngines() {
        return ask(91);
    }

    /** What is wrong with it: word, name, address, or nothing. */
    static String setEngine(String word, String name, String url) {
        return one(92, word, name, url);
    }

    static void removeEngine(String word) {
        ask(93, word);
    }

    // Tabs, more

    static final class TabMore {
        long id;
        boolean pinned;
        boolean muted;
        long group;
    }

    /** In their order. */
    static List<TabMore> tabsMore() {
        String[] a = ask(100);
        List<TabMore> tabs = new ArrayList<>();
        for (int i = 0; i + 3 < a.length; i += 4) {
            TabMore tab = new TabMore();
            tab.id = number(a[i]);
            tab.pinned = "1".equals(a[i + 1]);
            tab.muted = "1".equals(a[i + 2]);
            tab.group = number(a[i + 3]);
            tabs.add(tab);
        }
        return tabs;
    }

    static void setPinned(long id, boolean pinned) {
        ask(101, "" + id, flag(pinned));
    }

    static void setMuted(long id, boolean muted) {
        ask(102, "" + id, flag(muted));
    }

    static void moveTab(long id, int places) {
        ask(103, "" + id, "" + places);
    }

    static long duplicate(long id) {
        return number(one(104, "" + id));
    }

    /** Address and title of each, the last one first. */
    static String[] closedTabs() {
        return ask(105);
    }

    static long reopen(int place) {
        return number(one(106, "" + place));
    }

    static final class Group {
        long id;
        String name;
        String color;
        boolean folded;
    }

    static List<Group> groups() {
        String[] a = ask(107);
        List<Group> groups = new ArrayList<>();
        for (int i = 0; i + 3 < a.length; i += 4) {
            Group group = new Group();
            group.id = number(a[i]);
            group.name = a[i + 1];
            group.color = a[i + 2];
            group.folded = "1".equals(a[i + 3]);
            groups.add(group);
        }
        return groups;
    }

    /** 0 for no group. */
    static void setGroup(long tab, long group) {
        ask(108, "" + tab, "" + group);
    }

    static long newGroup(long tab, String name, String color) {
        return number(one(109, "" + tab, name, color));
    }

    static void editGroup(long id, String name, String color, boolean folded) {
        ask(110, "" + id, name, color, flag(folded));
    }

    /** The name of the open workspace, then name and number of tabs of each other one. */
    static String[] spaces() {
        return ask(113);
    }

    static boolean openSpace(String name) {
        return yes(114, name);
    }

    static boolean nameSpace(String name) {
        return yes(115, name);
    }

    static boolean deleteSpace(String name) {
        return yes(116, name);
    }

    static List<Long> searchTabs(String query) {
        List<Long> ids = new ArrayList<>();
        for (String id : ask(117, query)) ids.add(number(id));
        return ids;
    }

    /** What the person chose for one site only, or nothing. */
    static String siteValue(String url, String key) {
        return one(118, url, key);
    }

    static void setSiteValue(String url, String key, String value) {
        ask(119, url, key, value);
    }

    // Themes

    static final class Theme {
        String id;
        String name;
        boolean dark;
        boolean own;
        /** back, surface, text, quiet, accent, line, warning */
        int[] colors;
    }

    static List<Theme> themes() {
        String[] a = ask(150);
        List<Theme> themes = new ArrayList<>();
        for (int i = 0; i + 4 < a.length; i += 5) {
            Theme theme = new Theme();
            theme.id = a[i];
            theme.name = a[i + 1];
            theme.dark = "1".equals(a[i + 2]);
            theme.own = "1".equals(a[i + 3]);
            theme.colors = hex(a[i + 4].split(" "));
            themes.add(theme);
        }
        return themes;
    }

    private static int[] hex(String[] all) {
        int[] colors = new int[all.length];
        for (int i = 0; i < all.length; i++) colors[i] = 0xFF000000 | Integer.parseInt(all[i], 16);
        return colors;
    }

    /** The colors to draw with; the last one is for texts on the accent. */
    static int[] colors(boolean dark) {
        int[] colors = hex(ask(151, flag(dark)));
        // Even if the core failed, something has to be on the screen.
        return colors.length == 8 ? colors : new int[] {0xFFFFFFFF, 0xFFEEEEEE, 0xFF000000, 0xFF444444, 0xFF0B6B70, 0xFFCCCCCC, 0xFFA8321A, 0xFFFFFFFF};
    }

    static String setTheme(String id, String name, boolean dark, String colors) {
        return one(152, id, name, flag(dark), colors);
    }

    static void removeTheme(String id) {
        ask(153, id);
    }

    /** Part, its contrast and the needed one, for each that is hard to read. */
    static String[] themeProblems(String colors) {
        return ask(154, colors);
    }

    static String exportTheme(String id) {
        return one(155, id);
    }

    /** Returns its identifier, or nothing if this is no theme. */
    static String importTheme(String line) {
        return one(156, line);
    }

    /** The place of its own for cookies that the open workspace has, or nothing. */
    static String jar() {
        return one(120);
    }

    /** Those of all workspaces. */
    static String[] jars() {
        return ask(122);
    }

    static void setJar(boolean own) {
        ask(121, flag(own));
    }

    /** Where a link of a tracker leads in the end, or nothing. */
    static String behind(String url) {
        return one(83, url);
    }

    // The vault

    /** An entry as lists show it, without its secrets. */
    static final class Secret {
        long id;
        String title;
        String note;
    }

    static boolean vaultOpen(String text) {
        return one(200, text).equals("1");
    }

    /** What has to be encrypted. */
    static String vaultText() throws java.io.IOException {
        String[] a = ask(201);
        // Never write an empty vault over a full one because something failed.
        if (a.length == 0) throw new java.io.IOException("The vault is closed");
        return a[0];
    }

    static void vaultClose() {
        ask(202);
    }

    static List<Secret> vaultList(String kind, String query) {
        return secrets(ask(204, kind, query));
    }

    static List<Secret> vaultLogins(String url) {
        return secrets(ask(208, url));
    }

    private static List<Secret> secrets(String[] a) {
        List<Secret> all = new ArrayList<>();
        for (int i = 0; i + 2 < a.length; i += 3) {
            Secret secret = new Secret();
            secret.id = Long.parseLong(a[i]);
            secret.title = a[i + 1];
            secret.note = a[i + 2];
            all.add(secret);
        }
        return all;
    }

    /** Kind, title and fields. */
    static String[] vaultGet(long id) {
        return ask(205, "" + id);
    }

    /** Title and fields. Returns the identifier, or "!" and what is wrong. */
    static String vaultSet(long id, String kind, String[] values) {
        String[] args = new String[values.length + 2];
        args[0] = "" + id;
        args[1] = kind;
        System.arraycopy(values, 0, args, 2, values.length);
        String said = one(206, args);
        return said.isEmpty() ? "!closed" : said;
    }

    static void vaultRemove(long id) {
        ask(207, "" + id);
    }

    /** "new", "update" or nothing, and the identifier of the known one. */
    static String[] vaultCompare(String url, String user, String password) {
        String[] a = ask(209, url, user, password);
        return a.length == 2 ? a : new String[] {"", "0"};
    }

    static String vaultFill(long id, String url) {
        return one(210, "" + id, url);
    }

    static String vaultScript(String what, String url) {
        return one(211, what, url);
    }

    static String vaultCsv() {
        return one(212);
    }

    static String[] vaultImport(String text) {
        return ask(213, text);
    }

    /** The place that passwords of a page belong to, or nothing where none may be used. */
    static String vaultOrigin(String url) {
        return one(214, url);
    }

    // Downloads

    static final class Load {
        long id;
        String url;
        String page;
        String name;
        String type;
        /** Where the file is: a content address, or a path on old Android versions. */
        String place;
        /** running, paused, done or failed */
        String state;
        String reason;
        long total;
        long done;
        String mark;
        boolean open;
        int connections;
    }

    /** The newest first. */
    static List<Load> loads() {
        String[] a = ask(130);
        List<Load> loads = new ArrayList<>();
        for (int i = 0; i + 12 < a.length; i += 13) {
            Load load = new Load();
            load.id = number(a[i]);
            load.url = a[i + 1];
            load.page = a[i + 2];
            load.name = a[i + 3];
            load.type = a[i + 4];
            load.place = a[i + 5];
            load.state = a[i + 6];
            load.reason = a[i + 7];
            load.total = number(a[i + 8]);
            load.done = number(a[i + 9]);
            load.mark = a[i + 10];
            load.open = "1".equals(a[i + 11]);
            load.connections = (int) number(a[i + 12]);
            loads.add(load);
        }
        return loads;
    }

    static Load load(long id) {
        for (Load load : loads()) if (load.id == id) return load;
        return null;
    }

    static long addLoad(String url, String page, String name, String type, boolean open) {
        return number(one(131, url, page, name, type, flag(open)));
    }

    /** The answer came. Yes when what is already here stays. */
    static boolean loadStarts(long id, long from, long total, boolean ranges, String mark) {
        return yes(132, "" + id, "" + from, "" + total, flag(ranges), mark);
    }

    /** Number, next byte and end of the next part, or null. */
    static long[] loadMore(long id) {
        String[] a = ask(133, "" + id);
        return a.length < 3 ? null : new long[] {number(a[0]), number(a[1]), number(a[2])};
    }

    /** Returns where the part ends now, or 0 when the download was stopped. */
    static long loadProgress(long id, long part, long written) {
        return number(one(134, "" + id, "" + part, "" + written));
    }

    static void loadRelease(long id, long part) {
        ask(135, "" + id, "" + part);
    }

    static void loadEnded(long id) {
        ask(136, "" + id);
    }

    static boolean loadComplete(long id) {
        return yes(137, "" + id);
    }

    static void setLoad(long id, String state, String reason) {
        ask(138, "" + id, state, reason);
    }

    static void removeLoad(long id) {
        ask(139, "" + id);
    }

    static void clearLoads() {
        ask(140);
    }

    static String fileName(String url, String disposition) {
        return one(141, url, disposition == null ? "" : disposition);
    }

    static void editLoad(long id, String name, String type, String place, boolean open) {
        ask(142, "" + id, name, type, place, flag(open));
    }

    static long loadNext(long id) {
        return number(one(143, "" + id));
    }

    // Time Machine. All but the first two take a moment.

    /** Why a page is not saved, or nothing. */
    static String copyRefusal(String url, boolean asked) {
        return one(60, url, flag(asked));
    }

    /** The script that reads a page. */
    static String capture() {
        return one(75);
    }

    static String saveCopy(String url, String title, String seen, String file, boolean asked) {
        return one(61, url, title, seen, file, flag(asked));
    }

    /** Site, number of copies, and time of the last one, one after the other. */
    static String[] copySites() {
        return ask(62);
    }

    static final class Copy {
        long id;
        String url;
        String title;
        long at;
    }

    static List<Copy> copies(String site) {
        String[] a = ask(63, site);
        List<Copy> copies = new ArrayList<>();
        for (int i = 0; i + 3 < a.length; i += 4) {
            Copy copy = new Copy();
            copy.id = number(a[i]);
            copy.url = a[i + 1];
            copy.title = a[i + 2];
            copy.at = number(a[i + 3]);
            copies.add(copy);
        }
        return copies;
    }

    static boolean openCopy(long id, String file) {
        return yes(64, "" + id, file);
    }

    static String copyText(long id) {
        return one(65, "" + id);
    }

    /** L or I, address, and text of each link and picture. */
    static String[] copyThings(long id) {
        return ask(66, "" + id);
    }

    /** Lines that start with -, + or =. */
    static String[] compareCopies(long old, long fresh) {
        return ask(67, "" + old, "" + fresh);
    }

    static boolean deleteCopy(long id) {
        return yes(68, "" + id);
    }

    static boolean deleteCopiesOf(String site) {
        return yes(72, site);
    }

    static boolean clearCopies() {
        return yes(69);
    }

    static long copiesSize() {
        return number(one(70));
    }

    /** Each day with the address and title of its tabs after it. */
    static List<String[]> days() {
        String[] a = ask(71);
        List<String[]> days = new ArrayList<>();
        for (int i = 0; i < a.length; ) {
            int size = (int) number(a[i]);
            if (size < 1 || i + 1 + size > a.length) break;
            days.add(java.util.Arrays.copyOfRange(a, i + 1, i + 1 + size));
            i += 1 + size;
        }
        return days;
    }

    static void noteDay(String day) {
        ask(73, day);
    }

    static void shrinkCopies() {
        ask(74);
    }

    static void visit(String url, String title) {
        ask(13, url, title);
    }

    /** Gives the last visit to a page its title. */
    static void visitTitle(String url, String title) {
        ask(31, url, title);
    }

    static final class Page {
        final String url;
        final String title;
        final long at;
        final boolean bookmark;

        Page(String url, String title, long at, boolean bookmark) {
            this.url = url;
            this.title = title.isEmpty() ? url : title;
            this.at = at;
            this.bookmark = bookmark;
        }
    }

    static List<Page> history(String query, int limit) {
        String[] a = ask(14, query, "" + limit);
        List<Page> pages = new ArrayList<>();
        for (int i = 0; i + 2 < a.length; i += 3) pages.add(new Page(a[i], a[i + 1], number(a[i + 2]), false));
        return pages;
    }

    static void clearHistory(long since) {
        ask(15, "" + since);
    }

    static void forget(Page page) {
        ask(16, page.url, "" + page.at);
    }

    static List<Page> bookmarks() {
        String[] a = ask(17);
        List<Page> pages = new ArrayList<>();
        for (int i = 0; i + 1 < a.length; i += 2) pages.add(new Page(a[i], a[i + 1], 0, true));
        return pages;
    }

    /** Those of one folder, or those in none. */
    static List<Page> bookmarksIn(String folder) {
        String[] a = ask(160);
        List<Page> pages = new ArrayList<>();
        for (int i = 0; i + 2 < a.length; i += 3) if (a[i + 2].equals(folder)) pages.add(new Page(a[i], a[i + 1], 0, true));
        return pages;
    }

    static void moveBookmark(String url, String folder) {
        ask(161, url, folder);
    }

    /** Name and number of bookmarks of each folder. */
    static List<String[]> folders() {
        String[] a = ask(162);
        List<String[]> folders = new ArrayList<>();
        for (int i = 0; i + 1 < a.length; i += 2) folders.add(new String[] {a[i], a[i + 1]});
        return folders;
    }

    /** No new name takes the bookmarks out of it. */
    static void renameFolder(String old, String name) {
        ask(163, old, name);
    }

    static void deleteFolder(String name) {
        ask(164, name);
    }

    static String exportBookmarks() {
        return one(165);
    }

    /** How many are new, were known, and are no websites. Takes a moment. */
    static String[] importBookmarks(String file) {
        return ask(166, file);
    }

    // Statistics

    static void setZone(int seconds) {
        ask(170, "" + seconds);
    }

    /** Pages today, in seven days and in all; the same for blocked requests; downloads, their bytes, and since when. */
    static long[] numbers() {
        String[] a = ask(171);
        long[] numbers = new long[9];
        for (int i = 0; i < Math.min(numbers.length, a.length); i++) numbers[i] = number(a[i]);
        return numbers;
    }

    /** Site and number of its pages, one after the other. */
    static String[] topSites() {
        return ask(172);
    }

    static void resetNumbers() {
        ask(173);
    }

    /** 1 if it is encrypted, host and port of an address. */
    static String[] serverOf(String url) {
        return ask(175, url);
    }

    // Customization and resets

    static String exportCustom() {
        return one(180);
    }

    /** Settings, themes, engines, rules, exceptions in them, what is left out, where searches go, and the sites. */
    static String[] lookAtCustom(String file) {
        return ask(181, file);
    }

    static String[] importCustom(String file) {
        return ask(182, file);
    }

    static void resetSettings() {
        ask(190);
    }

    static List<Load> loadsSince(long since) {
        List<String> ids = java.util.Arrays.asList(ask(191, "" + since));
        List<Load> loads = new ArrayList<>();
        for (Load load : loads()) if (ids.contains("" + load.id)) loads.add(load);
        return loads;
    }

    static void bookmark(String url, String title) {
        ask(18, url, title);
    }

    static void removeBookmark(String url) {
        ask(19, url);
    }

    static boolean isBookmarked(String url) {
        return yes(21, url);
    }

    static List<Page> suggest(String text) {
        String[] a = ask(22, text);
        List<Page> pages = new ArrayList<>();
        for (int i = 0; i + 2 < a.length; i += 3) pages.add(new Page(a[i + 1], a[i + 2], 0, "1".equals(a[i])));
        return pages;
    }

    static String get(String key, String otherwise) {
        String value = one(23, key);
        return value.isEmpty() ? otherwise : value;
    }

    static int number(String key, int otherwise) {
        try {
            return Integer.parseInt(get(key, ""));
        } catch (NumberFormatException e) {
            return otherwise;
        }
    }

    static void set(String key, String value) {
        ask(24, key, value);
    }

    static boolean siteAllowed(String url) {
        return yes(25, url);
    }

    static void setSiteAllowed(String url, boolean allowed) {
        ask(26, url, flag(allowed));
    }

    static String[] allowedSites() {
        return ask(27);
    }

    /** Identifier and name of each search engine, one after the other. */
    static String[] engines() {
        return ask(28);
    }

    static void reloadSettings() {
        ask(30);
    }
}
