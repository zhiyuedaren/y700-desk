package com.y700.desk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

/** 接收 root MonitorDaemon 通过广播 Bundle.putBinder 交来的本地 Binder。 */
public class MonitorBinderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !"com.y700.desk.HANDOVER".equals(intent.getAction())) return;
        Bundle b = intent.getBundleExtra("b");
        if (b == null) return;
        IBinder ib = b.getBinder("binder");
        if (ib != null) MonitorClient.attach(ib);
    }
}
