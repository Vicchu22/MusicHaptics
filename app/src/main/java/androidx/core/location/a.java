package androidx.core.location;

import android.os.Build;
import android.os.VibrationEffect;

public final class a {
    public static VibrationEffect e(VibrationEffect.Composition c) {
        if (Build.VERSION.SDK_INT >= 30 && c != null) {
            return c.compose();
        }
        return null;
    }
}
