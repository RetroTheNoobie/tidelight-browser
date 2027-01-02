package io.github.retrothenoobie.tidelight;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.util.LruCache;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small pictures of tabs, and the icons of sites. Private ones stay in memory. */
final class Pictures {
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final LruCache<String, Bitmap> MEMORY = new LruCache<String, Bitmap>(6 << 20) {
        @Override
        protected int sizeOf(String key, Bitmap picture) {
            return picture.getByteCount();
        }
    };

    private Pictures() {}

    private static File file(String name) {
        return new File(App.context.getCacheDir(), "pictures/" + name);
    }

    private static void keep(String name, Bitmap picture, Bitmap.CompressFormat format) {
        MEMORY.put(name, picture);
        if (App.isPrivate) return;
        WORK.execute(() -> {
            File file = file(name);
            file.getParentFile().mkdirs();
            try (FileOutputStream out = new FileOutputStream(file)) {
                picture.compress(format, 70, out);
            } catch (IOException e) {
                file.delete();
            }
        });
    }

    private static Bitmap find(String name) {
        Bitmap picture = MEMORY.get(name);
        if (picture == null && !App.isPrivate && file(name).exists()) {
            picture = BitmapFactory.decodeFile(file(name).getPath());
            if (picture != null) MEMORY.put(name, picture);
        }
        return picture;
    }

    /** Draws what a page shows now. */
    static void take(Tab tab) {
        View view = tab.web;
        if (view == null || view.getWidth() == 0 || tab.failure != null || tab.url.isEmpty()) return;
        try {
            float scale = 300f / Math.min(view.getWidth(), view.getHeight() * 2);
            int height = Math.min((int) (view.getHeight() * scale), 400);
            Bitmap picture = Bitmap.createBitmap((int) (view.getWidth() * scale), Math.max(1, height), Bitmap.Config.RGB_565);
            picture.eraseColor(0xFFFFFFFF);
            Canvas canvas = new Canvas(picture);
            canvas.scale(scale, scale);
            canvas.translate(-view.getScrollX(), -view.getScrollY());
            view.draw(canvas);
            keep("tab-" + tab.id + ".jpg", picture, Bitmap.CompressFormat.JPEG);
        } catch (RuntimeException | OutOfMemoryError e) {
            // No picture is no harm.
        }
    }

    static Bitmap ofTab(long id) {
        return find("tab-" + id + ".jpg");
    }

    static void forgetTab(long id) {
        MEMORY.remove("tab-" + id + ".jpg");
        if (!App.isPrivate) WORK.execute(() -> file("tab-" + id + ".jpg").delete());
    }

    private static String iconName(String url) {
        return "site-" + Core.describe(url)[1].replaceAll("[^a-z0-9.-]", "_") + ".png";
    }

    static void keepIcon(String url, Bitmap icon) {
        if (icon.getWidth() < 2 || Core.describe(url)[1].isEmpty()) return;
        keep(iconName(url), Bitmap.createScaledBitmap(icon, 64, 64, true), Bitmap.CompressFormat.PNG);
    }

    static Bitmap icon(String url) {
        return find(iconName(url));
    }

    /** With the history goes what shows where the person was. */
    static void forgetAll() {
        forgetSince(0);
    }

    /** Those that were made since a moment, in milliseconds since 1970. */
    static void forgetSince(long moment) {
        MEMORY.evictAll();
        WORK.execute(() -> {
            File[] files = new File(App.context.getCacheDir(), "pictures").listFiles();
            if (files != null) for (File file : files) if (file.lastModified() >= moment) file.delete();
        });
    }
}
