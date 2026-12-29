package io.github.retrothenoobie.tidelight;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Notices when the private tabs are swiped away from the list of recent apps, and ends them. */
public final class PrivateGuard extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent root) {
        // The normal browser is a task of its own and must not end the private tabs.
        if (root == null || root.getComponent() == null
                || !PrivateActivity.class.getName().equals(root.getComponent().getClassName())) return;
        stopSelf();
        PrivateActivity.end(this);
    }
}
