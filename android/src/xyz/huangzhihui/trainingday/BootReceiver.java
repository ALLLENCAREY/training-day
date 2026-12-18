package xyz.huangzhihui.trainingday;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** 开机后把上次保存的排期重新挂上，闹钟不会因为重启丢失。 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context c, Intent in) {
        if (in == null || !Intent.ACTION_BOOT_COMPLETED.equals(in.getAction())) return;
        SharedPreferences p = c.getSharedPreferences(MainActivity.PREF, Context.MODE_PRIVATE);
        String json = p.getString(MainActivity.KEY_SCHED, null);
        if (json != null && json.length() > 2) MainActivity.scheduleAll(c, json);
    }
}
