package com.muyang.tvguard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Internal actions from notifications / the lock screen. Not exported. */
public final class GuardReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        String action = intent.getAction();
        if (GuardService.ACTION_ARM.equals(action)) {
            Store.markLocked(context, "手动锁定");
            GuardService.start(context, GuardService.ACTION_ARM);
        } else if (GuardService.ACTION_UNLOCKED.equals(action)) {
            GuardService.start(context, GuardService.ACTION_UNLOCKED);
        } else if (GuardService.ACTION_ENFORCE.equals(action)) {
            GuardService.start(context, GuardService.ACTION_ENFORCE);
        }
    }
}
