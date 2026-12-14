package androidx.core.content.pm;

import android.os.Build;
import android.os.VibrationEffect;

public final class b {
    public static VibrationEffect.Composition f() {
        if (Build.VERSION.SDK_INT >= 30) {
            return VibrationEffect.startComposition();
        }
        return null;
    }
}
