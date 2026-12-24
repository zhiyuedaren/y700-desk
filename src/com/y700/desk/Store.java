package com.y700.desk;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

final class Store {
    private static SharedPreferences sp;

    static synchronized SharedPreferences sp(Context c) {
        if (sp == null) sp = c.getApplicationContext().getSharedPreferences("y700desk", Context.MODE_PRIVATE);
        return sp;
    }

    static boolean defaultDark(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    static boolean dark(Context c) {
        return sp(c).getBoolean("dark", defaultDark(c));
    }

    static boolean extDock(Context c) { return sp(c).getBoolean("ext_dock", true); }
    static boolean autoExtOnPlug(Context c) { return sp(c).getBoolean("auto_ext_plug", false); }
    static int outputState(Context c) { return sp(c).getInt("output_state", 0); }
    static boolean controlExt(Context c) { return sp(c).getBoolean("control_ext", true); }
    static boolean confirmRight(Context c) { return sp(c).getBoolean("confirm_right", false); }
}
