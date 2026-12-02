package com.muyang.tvguard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;


/** Launcher entry: routes to setup, the active lock, or authenticated settings. */
public final class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent next;
        if (!Store.isProvisioned(this)) {
            next = new Intent(this, SetupActivity.class);
        } else if (Store.isLocked(this)) {
            next = new Intent(this, LockActivity.class);
            next.putExtra(LockActivity.EXTRA_FROM_GUARD, false);
        } else {
            next = new Intent(this, SettingsActivity.class);
        }
        next.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(next);
        finish();
    }
}
