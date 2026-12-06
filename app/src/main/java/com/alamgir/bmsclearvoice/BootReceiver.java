package com.alamgir.bmsclearvoice;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

// ফোন চালু / অ্যাপ আপডেট হলে: আপডেট-পাহারা আবার চালু; আপডেটের পর অ্যাপ নিজে আবার খোলে
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) BgUpdater.afterUpdate(c);
        BgUpdater.schedule(c);
        // Wi-Fi calls: stay ready after reboot/update (best effort; Android may refuse a background start)
        try { if (CallService.Companion.isReady(c)) CallService.Companion.startReady(c); } catch (Throwable ignored) {}
    }
}
