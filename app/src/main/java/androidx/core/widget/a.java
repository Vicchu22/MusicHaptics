package androidx.core.widget;

import com.apprichtap.haptic.player.CustomizableHapticPlayer;

public final class a implements Runnable {
    public final int a;
    public final Object b;

    public a(Object obj, int type) {
        this.b = obj;
        this.a = type;
    }

    @Override
    public void run() {
        if (this.b instanceof CustomizableHapticPlayer) {
            ((CustomizableHapticPlayer) this.b).start();
        }
    }
}
