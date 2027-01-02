package io.github.retrothenoobie.tidelight;

import static io.github.retrothenoobie.tidelight.Words.t;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/** Keeps the app alive while something is downloaded, and shows how far it is. */
public final class LoadService extends Service {
    private static final String CHANNEL = "downloads";
    private static LoadService running;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::show;

    static void wake() {
        Intent intent = new Intent(App.context, LoadService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) App.context.startForegroundService(intent);
            else App.context.startService(intent);
        } catch (RuntimeException e) {
            // Without it the download goes on for as long as the app is in front.
        }
    }

    /** Ends when nothing is left to do. */
    static void look() {
        if (running != null && !Loader.busy()) {
            running.stopForeground(true);
            running.stopSelf();
        }
    }

    static void finished(long id) {
        Core.Load load = Core.load(id);
        if (load == null) return;
        if (load.open && BrowserActivity.front != null) {
            BrowserActivity.front.downloads.openFile(load);
            return;
        }
        manager().notify((int) id + 10, builder().setSmallIcon(R.drawable.ic_download).setContentTitle(load.name).setContentText(t("Downloaded"))
                .setContentIntent(page()).setAutoCancel(true).build());
    }

    private static NotificationManager manager() {
        return (NotificationManager) App.context.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static Notification.Builder builder() {
        if (Build.VERSION.SDK_INT < 26) return new Notification.Builder(App.context).setPriority(Notification.PRIORITY_LOW);
        manager().createNotificationChannel(new NotificationChannel(CHANNEL, t("Downloads"), NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(App.context, CHANNEL);
    }

    private static PendingIntent page() {
        Intent intent = new Intent(App.context, BrowserActivity.class).setAction(BrowserActivity.DOWNLOADS);
        return PendingIntent.getActivity(App.context, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification now() {
        int count = 0;
        long total = 0;
        long done = 0;
        boolean known = true;
        String name = "";
        for (Core.Load load : Core.loads()) {
            if (!load.state.equals("running")) continue;
            count++;
            name = load.name;
            total += load.total;
            done += load.done;
            known &= load.total > 0;
        }
        return builder().setSmallIcon(R.drawable.ic_download).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(page())
                .setContentTitle(count == 1 ? name : t("%s downloads").replace("%s", "" + count))
                .setProgress(1000, known && total > 0 ? (int) (done * 1000 / total) : 0, !known || total == 0).build();
    }

    private void show() {
        handler.removeCallbacks(tick);
        if (running == null) return;
        if (Loader.busy()) {
            manager().notify(1, now());
            handler.postDelayed(tick, 1000);
        } else {
            look();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        running = this;
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, now(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(1, now());
        } catch (RuntimeException e) {
            stopSelf();
        }
        show();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = null;
        handler.removeCallbacks(tick);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
