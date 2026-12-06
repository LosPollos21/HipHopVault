package de.vault.hiphop.next;

import android.app.Application;

public final class VaultApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        VaultJobs.start(this);
    }
}
