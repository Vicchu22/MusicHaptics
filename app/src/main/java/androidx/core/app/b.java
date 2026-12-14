package androidx.core.app;

import android.os.Build;
import android.os.VibrationEffect;

public final class b {
    public static void j(VibrationEffect.Composition c, float scale, int delay) {
        if (Build.VERSION.SDK_INT >= 30) {
            c.addPrimitive(8, scale, delay);
        }
    }
}
