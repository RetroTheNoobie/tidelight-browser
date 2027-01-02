package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.webkit.CookieManager;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moves the bytes of downloads, over several connections where the server sends parts. Which part comes
 * next, and what may stay after a pause, is decided in the core.
 */
final class Loader {
    private static final int TRIES = 4;
    private static final Map<Long, Job> JOBS = new HashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Told on the main thread when a download begins or ends. */
    static Runnable changed = () -> {};

    private Loader() {}

    /** The storage failed, so trying again helps nothing. */
    private static final class NoRoom extends Exception {}

    /** What the server said makes trying again useless. */
    private static final class Refused extends Exception {
        Refused(String why) {
            super(why);
        }
    }

    static synchronized boolean busy() {
        return !JOBS.isEmpty();
    }

    /** Begins a download, or goes on with one. */
    static synchronized void run(long id, String agent) {
        Job before = JOBS.get(id);
        if (before != null && !before.stop) return;
        Core.setLoad(id, "running", "");
        Job job = new Job(id, agent, before);
        JOBS.put(id, job);
        job.start();
        LoadService.wake();
        tell();
    }

    static synchronized void pause(long id) {
        Job job = JOBS.get(id);
        if (job != null) job.end();
        Core.setLoad(id, "paused", "");
        App.saveSoon();
        tell();
    }

    static void pauseAll() {
        for (Core.Load load : Core.loads()) if (load.state.equals("running")) pause(load.id);
    }

    /** Takes one out of the list, and its file with it if it isn't complete or the person wants that. */
    static void remove(Core.Load load, boolean file) {
        if (load.state.equals("running")) pause(load.id);
        Core.removeLoad(load.id);
        if (file || !load.state.equals("done")) new Thread(() -> Files.delete(load.place)).start();
        App.saveSoon();
        tell();
    }

    private static void tell() {
        MAIN.post(() -> changed.run());
    }

    private static synchronized void over(Job job) {
        if (JOBS.get(job.id) == job) JOBS.remove(job.id);
        App.saveSoon();
        tell();
        MAIN.post(LoadService::look);
    }

    private static final class Job extends Thread {
        final long id;
        private final String agent;
        private final Job before;
        volatile boolean stop;
        private final Set<HttpURLConnection> open = new HashSet<>();

        Job(long id, String agent, Job before) {
            super("download " + id);
            this.id = id;
            this.agent = agent;
            this.before = before;
        }

        /** Waiting for bytes ends only when the connection does. */
        void end() {
            stop = true;
            new Thread(() -> {
                List<HttpURLConnection> all;
                synchronized (open) {
                    all = new ArrayList<>(open);
                }
                for (HttpURLConnection each : all) each.disconnect();
            }).start();
            interrupt();
        }

        @Override
        public void run() {
            try {
                if (before != null) before.join();
                for (int tries = 1; !stop; tries++) {
                    long had = done();
                    String problem;
                    try {
                        attempt();
                        if (stop || finished()) return;
                        problem = t("The connection broke off");
                    } catch (IOException e) {
                        problem = t("The server did not answer");
                    }
                    if (stop) return;
                    if (done() > had) tries = 1;
                    if (tries >= TRIES) throw new Refused(problem);
                    sleep(1000L << tries);
                }
            } catch (InterruptedException e) {
                // Paused.
            } catch (NoRoom e) {
                fail(t("The file could not be written. Is there room on the phone?"));
            } catch (Refused e) {
                fail(e.getMessage());
            } catch (RuntimeException e) {
                fail(t("Something went wrong"));
            } finally {
                over(this);
            }
        }

        private void fail(String why) {
            if (!stop) Core.setLoad(id, "failed", why);
        }

        private long done() {
            Core.Load load = Core.load(id);
            return load == null ? 0 : load.done;
        }

        private boolean finished() throws NoRoom {
            if (!Core.loadComplete(id)) return false;
            Core.Load load = Core.load(id);
            if (load == null) return true;
            try {
                String place = Files.finish(load.place);
                Core.editLoad(id, Files.name(place, load.name), load.type, place, load.open);
            } catch (IOException | RuntimeException e) {
                throw new NoRoom();
            }
            Core.setLoad(id, "done", "");
            MAIN.post(() -> LoadService.finished(id));
            return true;
        }

        private void attempt() throws IOException, NoRoom, Refused, InterruptedException {
            Core.Load load = Core.load(id);
            if (load == null) throw new InterruptedException();
            if (Core.loadComplete(id)) return;
            long from = Files.isThere(load.place) ? Core.loadNext(id) : 0;
            HttpURLConnection first = ask(load, from, 0, from > 0 ? load.mark : "");
            try {
                int status = first.getResponseCode();
                if (status == 416 && from == 0) {
                    // An empty file has no first byte to ask for.
                    drop(first);
                    first = ask(load, -1, 0, "");
                    status = first.getResponseCode();
                }
                if (status == 401 || status == 403) throw new Refused(t("The server doesn't allow it. Sign in on the site and try again."));
                if (status == 404 || status == 410) throw new Refused(t("The file is not there any more"));
                if (status >= 500 || status == 429 || status == 408) throw new IOException();
                if (status != 200 && status != 206) throw new Refused(t("The server answered with an error") + " (" + status + ")");
                long total = Math.max(0, number(first.getHeaderField("Content-Length")));
                boolean ranges = false;
                if (status == 206) {
                    // bytes 0-99/1000
                    String range = first.getHeaderField("Content-Range");
                    String[] parts = range == null ? new String[0] : range.replace("bytes", "").trim().split("[-/]");
                    if (parts.length != 3 || number(parts[0]) != Math.max(0, from)) throw new Refused(t("The server sent something else than what was asked for"));
                    total = Math.max(0, number(parts[2]));
                    ranges = total > 0;
                } else {
                    from = 0;
                }
                String mark = first.getHeaderField("ETag");
                if (mark == null || mark.startsWith("W/")) mark = first.getHeaderField("Last-Modified");
                boolean stays = Core.loadStarts(id, Math.max(0, from), total, ranges, mark == null ? "" : mark);
                if (!stays && from > 0) return;
                if (load.place.isEmpty() || !Files.isThere(load.place)) {
                    load.place = make(load);
                }
                long[] part = {0, 0, total == 0 ? Long.MAX_VALUE : total};
                if (stays) part = Core.loadMore(id);
                if (part == null) return;
                try (ParcelFileDescriptor file = Files.write(load.place); FileChannel out = new FileOutputStream(file.getFileDescriptor()).getChannel()) {
                    if (!stays) out.truncate(0);
                    List<Thread> helpers = new ArrayList<>();
                    int most = Energy.saves() ? 1 : Math.max(1, Math.min(8, Core.number("connections", 4)));
                    if (ranges && mark != null) {
                        for (int i = 1; i < most; i++) {
                            Thread helper = new Thread(() -> help(load, out), "download part");
                            helpers.add(helper);
                            helper.start();
                        }
                    }
                    IOException broken = null;
                    try {
                        boolean end = copy(first, part, out);
                        if (end && total == 0) Core.loadEnded(id);
                    } catch (IOException e) {
                        broken = e;
                    } finally {
                        Core.loadRelease(id, part[0]);
                    }
                    if (broken == null && ranges && mark != null) help(load, out);
                    for (Thread helper : helpers) {
                        // Also after a pause, because they write into the file that is closed next.
                        while (helper.isAlive()) {
                            try {
                                helper.join();
                            } catch (InterruptedException e) {
                                stop = true;
                            }
                        }
                    }
                    if (noRoom) throw new NoRoom();
                    if (broken != null && !Core.loadComplete(id)) throw broken;
                }
            } finally {
                drop(first);
            }
        }

        private volatile boolean noRoom;

        private String make(Core.Load load) throws NoRoom {
            try {
                String place = Files.make(load.name);
                Core.editLoad(id, load.name, load.type, place, load.open);
                return place;
            } catch (IOException | RuntimeException e) {
                throw new NoRoom();
            }
        }

        /** Takes one part after the other until none is left. */
        private void help(Core.Load load, FileChannel out) {
            while (!stop && !noRoom) {
                long[] part = Core.loadMore(id);
                if (part == null) return;
                HttpURLConnection connection = null;
                try {
                    connection = ask(load, part[1], part[2], Core.load(id).mark);
                    String range = connection.getHeaderField("Content-Range");
                    if (connection.getResponseCode() != 206 || range == null || !range.replace("bytes", "").trim().startsWith(part[1] + "-")) return;
                    copy(connection, part, out);
                } catch (IOException | Refused | RuntimeException e) {
                    // The others go on, and what is missing is asked for again at the end.
                    return;
                } finally {
                    Core.loadRelease(id, part[0]);
                    if (connection != null) drop(connection);
                }
            }
        }

        /** Returns whether the answer came to its end. */
        private boolean copy(HttpURLConnection connection, long[] part, FileChannel out) throws IOException {
            long at = part[1];
            long end = part[2];
            byte[] bytes = new byte[65536];
            int pieces = 0;
            try (InputStream in = connection.getInputStream()) {
                while (at < end && !stop && !noRoom) {
                    int n = in.read(bytes, 0, (int) Math.min(bytes.length, end - at));
                    if (n < 0) return true;
                    ByteBuffer buffer = ByteBuffer.wrap(bytes, 0, n);
                    try {
                        for (long to = at; buffer.hasRemaining(); ) to += out.write(buffer, to);
                    } catch (IOException e) {
                        if (!stop) noRoom = true;
                        throw e;
                    }
                    at += n;
                    end = Core.loadProgress(id, part[0], n);
                    if (++pieces % 64 == 0) App.saveSoon();
                }
            }
            return false;
        }

        /** Asks for the bytes from `from` on, all of them when `to` is 0, or the whole file when `from` is -1. */
        private HttpURLConnection ask(Core.Load load, long from, long to, String mark) throws IOException, Refused {
            String address = load.url;
            for (int hop = 0; hop < 10; hop++) {
                HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
                synchronized (open) {
                    open.add(connection);
                }
                if (stop) throw new IOException();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(20_000);
                connection.setReadTimeout(30_000);
                connection.setUseCaches(false);
                // Packed answers have other lengths than the file.
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", agent);
                if (from >= 0) connection.setRequestProperty("Range", "bytes=" + from + "-" + (to > 0 ? "" + (to - 1) : ""));
                if (!mark.isEmpty()) connection.setRequestProperty("If-Range", mark);
                // For each address its own cookies, as the browser would send them.
                String cookies = CookieManager.getInstance().getCookie(address);
                if (cookies != null) connection.setRequestProperty("Cookie", cookies);
                // Only to the site itself; others don't need to know the page.
                if (Core.describe(load.page)[1].equals(Core.describe(address)[1])) connection.setRequestProperty("Referer", load.page.split("#")[0]);
                int status = connection.getResponseCode();
                String next = connection.getHeaderField("Location");
                if (status / 100 != 3 || next == null) return connection;
                drop(connection);
                String target = new URL(new URL(address), next).toString();
                if (!target.startsWith("https:") && (address.startsWith("https:") || !target.startsWith("http:"))) {
                    throw new Refused(t("The server wanted to send the file without encryption"));
                }
                address = target;
            }
            throw new Refused(t("The server keeps sending you around in circles"));
        }

        private void drop(HttpURLConnection connection) {
            synchronized (open) {
                open.remove(connection);
            }
            connection.disconnect();
        }

        private static long number(String text) {
            try {
                return text == null ? -1 : Long.parseLong(text.trim());
            } catch (NumberFormatException e) {
                return -1;
            }
        }
    }
}
