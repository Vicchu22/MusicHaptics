package androidx.core.app;

import android.os.Build;
import android.os.VibrationEffect;

public final class g {
    public static void i(VibrationEffect.Composition c, float scale, int delay) {
        if (Build.VERSION.SDK_INT >= 30) {
            c.addPrimitive(7, scale, delay);
        }
    }
}
