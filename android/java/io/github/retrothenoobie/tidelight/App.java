package io.github.retrothenoobie.tidelight;

import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class App extends Application {
    /** Private tabs need a WebView folder of their own, which Android has since version 9. */
    static final boolean HAS_PRIVATE = Build.VERSION.SDK_INT >= 28;

    private static final String SUFFIX = "tidelightprivate";
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable SAVE = () -> WRITER.execute(Core::save);

    /** Whether this process is the one of the private tabs. */
    static boolean isPrivate;
    static Context context;

    @Override
    public void onCreate() {
        super.onCreate();
        context = this;
        isPrivate = HAS_PRIVATE && getProcessName().endsWith(":private");
        if (isPrivate) {
            wipePrivate(this);
            if (Build.VERSION.SDK_INT >= 28) WebView.setDataDirectorySuffix(SUFFIX);
        }
        Core.start(getFilesDir().getPath(), isPrivate);
        Numbers.zone();
        Lists.read();
        TimeMachine.tidy();
    }

    /** Writes changes to the storage a moment later, many at once. */
    static void saveSoon() {
        MAIN.removeCallbacks(SAVE);
        MAIN.postDelayed(SAVE, 700);
    }

    static void saveNow() {
        MAIN.removeCallbacks(SAVE);
        Core.save();
    }

    /** Removes what private tabs left, also after Android ended them without a word. Only while none are open. */
    static void wipePrivateIfClosed(Context context) {
        if (!HAS_PRIVATE || isPrivate) return;
        Context app = context.getApplicationContext();
        WRITER.execute(() -> {
            if (!privateIsRunning(app)) wipePrivate(app);
        });
    }

    private static boolean privateIsRunning(Context context) {
        ActivityManager manager = (ActivityManager) context.getSystemService(ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> all = manager.getRunningAppProcesses();
        if (all == null) return true;
        for (ActivityManager.RunningAppProcessInfo process : all) {
            if (process.processName.endsWith(":private")) return true;
        }
        return false;
    }

    static void wipePrivate(Context context) {
        for (File dir : new File[] {context.getCacheDir(), context.getDataDir(), context.getCodeCacheDir()}) {
            File[] files = dir.listFiles((parent, name) -> name.contains(SUFFIX));
            if (files != null) for (File file : files) delete(file);
        }
    }

    private static void delete(File file) {
        // Deleting a link must not delete what it points to: listFiles follows links, delete() does not.
        if (!file.delete()) {
            File[] inside = file.listFiles();
            if (inside != null) for (File child : inside) delete(child);
            file.delete();
        }
    }
}
