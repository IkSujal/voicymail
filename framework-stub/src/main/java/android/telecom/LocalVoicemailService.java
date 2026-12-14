package android.telecom;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.util.concurrent.Executor;

/** Compile-time signatures only. Android 17 provides the implementation. */
public abstract class LocalVoicemailService extends Service {
    public static final String SERVICE_INTERFACE = "android.telecom.LocalVoicemailService";
    public abstract void onVoicemailRequested(Call.Details details);
    public abstract void onVoicemailStopped(Call.Details details);
    public final void disconnectCall() { throw new UnsupportedOperationException(); }
    public Executor getExecutor() { throw new UnsupportedOperationException(); }
    @Override public IBinder onBind(Intent intent) { throw new UnsupportedOperationException(); }
}
