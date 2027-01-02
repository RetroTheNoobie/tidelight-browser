package io.github.retrothenoobie.tidelight;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Fetches the public block lists from their own servers, when they are due and the browser is open. */
final class Lists {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long MOST = 12 * 1024 * 1024;
    private static Context app;
    /** Runs on the main thread after each list, while a screen wants to know. */
    static Runnable watcher;
    static volatile boolean busy;

    private static final Runnable LOOK = Lists::look;

    private Lists() {}

    /** Reads the rules that are here. At the start, and after a change of the settings. */
    static void read() {
        WORK.execute(Core::readRules);
    }

    /** The browser is in front: looks a moment later, so that the first page comes first. */
    static void opened(Context context) {
        app = context.getApplicationContext();
        if (!App.isPrivate) soon(4000);
    }

    static void closed() {
        MAIN.removeCallbacks(LOOK);
        watcher = null;
    }

    static void soon(long wait) {
        MAIN.removeCallbacks(LOOK);
        MAIN.postDelayed(LOOK, wait);
    }

    private static void look() {
        if (busy || app == null) return;
        String[] due = Core.listsDue();
        if (due.length == 0) return;
        if (due.length == 1) {
            soon(Math.min(Long.parseLong(due[0]), 24 * 3600) * 1000 + 1000);
            return;
        }
        busy = true;
        tell();
        WORK.execute(() -> {
            boolean fresh = false;
            for (int i = 1; i + 2 < due.length; i += 3) {
                File file = new File(app.getCacheDir(), "list.part");
                Net.Answer answer = Net.fetch(due[i + 1], due[i + 2], file, MOST);
                String reason = Core.listArrived(due[i], answer.status, answer.tag, file.getPath());
                fresh |= answer.status == 200 && reason.isEmpty();
                file.delete();
                MAIN.post(Lists::tell);
            }
            if (fresh) Core.readRules();
            busy = false;
            MAIN.post(() -> {
                App.saveSoon();
                tell();
                soon(1000);
            });
        });
    }

    private static void tell() {
        if (watcher != null) watcher.run();
    }
}
