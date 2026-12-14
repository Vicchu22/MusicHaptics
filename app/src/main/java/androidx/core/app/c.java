package androidx.core.app;

import android.os.Build;
import android.os.Vibrator;

public final class c {
    public static boolean i(Vibrator v, int... ids) {
        if (Build.VERSION.SDK_INT >= 30) {
            return v.areAllPrimitivesSupported(ids);
        }
        return false;
    }
}
