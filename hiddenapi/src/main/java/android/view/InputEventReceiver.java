package android.view;

import android.os.Looper;

/**
 * 编译期存根：对应 frameworks/base/core/java/android/view/InputEventReceiver.java (@hide)。
 */
public abstract class InputEventReceiver {

    public InputEventReceiver(InputChannel inputChannel, Looper looper) {
        throw new RuntimeException("Stub!");
    }

    public void onInputEvent(InputEvent event) {
        throw new RuntimeException("Stub!");
    }

    public final void finishInputEvent(InputEvent event, boolean handled) {
        throw new RuntimeException("Stub!");
    }

    public void dispose() {
        throw new RuntimeException("Stub!");
    }
}
