package app.sensorium;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** Handles Allow / Deny / option / inline-reply buttons on request notifications. */
public class ActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent i) {
        int id = i.getIntExtra("id", -1);
        String a = i.getAction() == null ? "" : i.getAction();
        Hub.Pending p = Hub.I.find(id);
        if (p != null) {
            if (a.endsWith(".ALLOW")) {
                Hub.I.resolve(id, true, null, false);
            } else if (a.endsWith(".DENY")) {
                Hub.I.resolve(id, false, null, false);
            } else if (a.endsWith(".OPT")) {
                int k = i.getIntExtra("opt", 0);
                String ans = (p.options != null && k < p.options.length) ? p.options[k] : null;
                Hub.I.resolve(id, true, ans, false);
            } else if (a.endsWith(".REPLY")) {
                Bundle b = RemoteInput.getResultsFromIntent(i);
                CharSequence t = b == null ? null : b.getCharSequence("answer");
                Hub.I.resolve(id, t != null, t == null ? null : t.toString(), false);
            }
        }
        Notifier.cancel(ctx, id);
    }
}
