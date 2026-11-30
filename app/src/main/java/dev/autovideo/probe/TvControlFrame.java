package dev.autovideo.probe;

import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import java.util.Arrays;
import java.util.function.Consumer;

/** Edge pull is captured above both WebView and Chromium's separate fullscreen view. */
public final class TvControlFrame extends FrameLayout {
    private final float edgeHeight;
    private final float threshold;
    private final float holdSlop;
    private boolean enabled;
    private boolean tracking;
    private boolean captured;
    private boolean multiTouch;
    private float downX;
    private float downY;
    private Runnable reveal;
    private View controls;
    private boolean controlsTouch;
    private Consumer<Boolean> controlsContact;
    private final boolean projectedInput;
    private long gestureDownTime;
    private Consumer<String> touchInfo;
    private MotionEvent edgeDown;
    private MotionEvent.PointerProperties[] pointerProperties = new MotionEvent.PointerProperties[0];
    private MotionEvent.PointerCoords[] pointerCoordinates = new MotionEvent.PointerCoords[0];
    private final Runnable revealOnHold = () -> {
        if (enabled && tracking && !captured && !multiTouch && edgeDown != null)
            captureEdgePull(edgeDown);
    };

    public TvControlFrame(Context context, boolean projectedInput) {
        super(context);
        this.projectedInput = projectedInput;
        float density = getResources().getDisplayMetrics().density;
        edgeHeight = 64 * density;
        threshold = 24 * density;
        holdSlop = 12 * density;
    }

    public void setEdgeRevealEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) resetEdgeGesture();
    }

    public void setOnRevealControls(Runnable reveal) { this.reveal = reveal; }
    public void setTouchInfoListener(Consumer<String> listener) { touchInfo = listener; }

    public void setControlOverlay(View controls, Consumer<Boolean> contact) {
        this.controls = controls;
        controlsContact = contact;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        boolean touchAction = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP;
        if (!projectedInput || !touchAction) return dispatchProjectedTouch(event);
        long time = SystemClock.uptimeMillis();
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN || gestureDownTime == 0) {
            gestureDownTime = time;
            if (touchInfo != null) touchInfo.accept("source=" + event.getSource()
                    + ", tool=" + event.getToolType(0)
                    + ", buttons=" + event.getButtonState()
                    + ", age=" + (time - event.getEventTime()));
        }
        int count = event.getPointerCount();
        ensurePointerCapacity(count);
        float rawOffsetX = event.getRawX() - event.getX();
        float rawOffsetY = event.getRawY() - event.getY();
        for (int i = 0; i < count; i++) {
            event.getPointerProperties(i, pointerProperties[i]);
            pointerProperties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            event.getPointerCoords(i, pointerCoordinates[i]);
            pointerCoordinates[i].x += rawOffsetX;
            pointerCoordinates[i].y += rawOffsetY;
        }
        // Preserve pointer IDs and coordinates while adapting the projected
        // stream to Android's touchscreen clock/source contract for WebView.
        // obtain copies the pointer data before dispatch; reuse the buffers on MOVE.
        MotionEvent touch = MotionEvent.obtain(gestureDownTime, time, event.getAction(), count,
                pointerProperties, pointerCoordinates, event.getMetaState(), 0, event.getXPrecision(),
                event.getYPrecision(), event.getDeviceId(), event.getEdgeFlags(),
                InputDevice.SOURCE_TOUCHSCREEN, event.getFlags());
        touch.offsetLocation(-rawOffsetX, -rawOffsetY);
        try { return dispatchProjectedTouch(touch); }
        finally { touch.recycle(); }
    }

    private void ensurePointerCapacity(int count) {
        int previous = pointerProperties.length;
        if (count <= previous) return;
        pointerProperties = Arrays.copyOf(pointerProperties, count);
        pointerCoordinates = Arrays.copyOf(pointerCoordinates, count);
        for (int i = previous; i < count; i++) {
            pointerProperties[i] = new MotionEvent.PointerProperties();
            pointerCoordinates[i] = new MotionEvent.PointerCoords();
        }
    }

    private boolean dispatchProjectedTouch(MotionEvent event) {
        // Route explicitly to the revealed overlay, including when Chromium's
        // fullscreen view owns the underlying touch target in the legacy host.
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            resetEdgeGesture();
            Rect bounds = new Rect();
            if (controls != null) controls.getHitRect(bounds);
            controlsTouch = controls != null && controls.getVisibility() == View.VISIBLE
                    && bounds.contains((int) event.getX(), (int) event.getY());
            if (controlsTouch && controlsContact != null) controlsContact.accept(true);
        }
        if (controlsTouch) {
            boolean finished = event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL;
            if (finished) controlsTouch = false;
            MotionEvent local = MotionEvent.obtain(event);
            local.offsetLocation(-controls.getLeft(), -controls.getTop());
            controls.dispatchTouchEvent(local);
            local.recycle();
            if (finished && controlsContact != null) controlsContact.accept(false);
            return true;
        }
        if (!enabled || reveal == null) return super.dispatchTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                // Start inside the application's bottom edge, above Android
                // Auto's own bar. The head unit may reserve its top for climate.
                tracking = downY >= getHeight() - Math.min(edgeHeight, getHeight() * .22f);
                captured = false;
                multiTouch = false;
                if (tracking) {
                    edgeDown = MotionEvent.obtain(event);
                    // A stationary hold in the bottom centre is a fallback for
                    // head units that deliver taps but coalesce drag events.
                    if (downX >= getWidth() * .2f && downX <= getWidth() * .8f)
                        postDelayed(revealOnHold, 650);
                }
                boolean handled = super.dispatchTouchEvent(event);
                // Keep receiving the rest of an edge gesture even when the
                // separate Chromium fullscreen child declined its initial DOWN.
                return handled || tracking;
            case MotionEvent.ACTION_POINTER_DOWN:
                multiTouch = true;
                tracking = false;
                removeCallbacks(revealOnHold);
                if (captured) return true;
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (captured) return true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(event.getX() - downX) > holdSlop || Math.abs(event.getY() - downY) > holdSlop)
                    removeCallbacks(revealOnHold);
                if (tracking && !captured && !multiTouch && event.getPointerCount() == 1
                        && isUpwardPull(event)) captureEdgePull(event);
                if (captured) return true;
                break;
            case MotionEvent.ACTION_UP:
                // Some projected input streams omit intermediate MOVE events.
                if (tracking && !captured && !multiTouch && isUpwardPull(event)) captureEdgePull(event);
                if (captured) {
                    resetEdgeGesture();
                    return true;
                }
                resetEdgeGesture();
                break;
            case MotionEvent.ACTION_CANCEL:
                boolean consumed = captured;
                resetEdgeGesture();
                if (consumed) return true;
                break;
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean isUpwardPull(MotionEvent event) {
        float upward = downY - event.getY();
        return upward >= threshold && upward > Math.abs(event.getX() - downX);
    }

    private void captureEdgePull(MotionEvent event) {
        removeCallbacks(revealOnHold);
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
        captured = true;
        // Reveal during the drag: losing UP to the system bar cannot strand the
        // user in fullscreen. Remaining events are consumed, never clicked through.
        if (reveal != null) reveal.run();
    }

    private void resetEdgeGesture() {
        removeCallbacks(revealOnHold);
        tracking = false;
        captured = false;
        multiTouch = false;
        if (edgeDown != null) { edgeDown.recycle(); edgeDown = null; }
    }

    @Override protected void onDetachedFromWindow() {
        resetEdgeGesture();
        super.onDetachedFromWindow();
    }
}
