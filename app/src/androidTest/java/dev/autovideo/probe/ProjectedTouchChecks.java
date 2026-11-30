package dev.autovideo.probe;

import android.app.Instrumentation;
import android.content.Context;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Exercises projected touch delivery using real Android MotionEvent objects. */
final class ProjectedTouchChecks {
    static void run(Instrumentation instrumentation) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try { checkDelivery(instrumentation.getTargetContext()); }
            catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("projected touch delivery", failure.get());
    }

    private static void checkDelivery(Context context) {
        TvControlFrame frame = new TvControlFrame(context, true);
        frame.setMotionEventSplittingEnabled(false);
        List<MotionEvent> received = new ArrayList<>();
        View target = new View(context);
        target.setOnTouchListener((view, event) -> {
            received.add(MotionEvent.obtain(event));
            return true;
        });
        frame.addView(target, new FrameLayout.LayoutParams(-1, -1));
        frame.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY));
        frame.layout(0, 0, 800, 600);
        try {
            deliver(frame, received, MotionEvent.ACTION_DOWN, new int[]{7}, new float[]{100}, .5f);
            long downTime = received.get(0).getDownTime();
            deliver(frame, received, MotionEvent.ACTION_MOVE, new int[]{7}, new float[]{120}, 0);
            deliver(frame, received, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    new int[]{7, 13}, new float[]{130, 300}, .5f);
            // Pointer indices may change. IDs, pressure and extra axes must not become stale.
            deliver(frame, received, MotionEvent.ACTION_MOVE, new int[]{13, 7}, new float[]{320, 140}, 0);
            deliver(frame, received, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                    new int[]{13, 7}, new float[]{330, 150}, .5f);
            deliver(frame, received, MotionEvent.ACTION_UP, new int[]{13}, new float[]{340}, 0);
            for (MotionEvent event : received) check(event.getDownTime() == downTime, "gesture clock changed");
            // Reusing buffers for later events must not mutate an earlier retained event.
            check(received.get(0).getPointerId(0) == 7, "earlier pointer ID mutated");
            close(received.get(0).getX(), 100, "earlier coordinate mutated");
            close(received.get(0).getAxisValue(MotionEvent.AXIS_TILT), .5f, "earlier axis mutated");
            deliver(frame, received, MotionEvent.ACTION_DOWN, new int[]{2}, new float[]{180}, 0);
            deliver(frame, received, MotionEvent.ACTION_CANCEL, new int[]{2}, new float[]{190}, 0);
            check(received.get(received.size() - 1).getActionMasked() == MotionEvent.ACTION_CANCEL,
                    "cancel did not reach the child");
        } finally {
            for (MotionEvent event : received) event.recycle();
        }
    }

    private static void deliver(TvControlFrame frame, List<MotionEvent> received,
                                int action, int[] ids, float[] x, float tilt) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[ids.length];
        MotionEvent.PointerCoords[] coordinates = new MotionEvent.PointerCoords[ids.length];
        for (int i = 0; i < ids.length; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = ids[i];
            properties[i].toolType = MotionEvent.TOOL_TYPE_MOUSE;
            coordinates[i] = new MotionEvent.PointerCoords();
            coordinates[i].x = x[i] + 10;
            coordinates[i].y = 120 + i * 30;
            coordinates[i].pressure = .25f + i * .25f;
            coordinates[i].setAxisValue(MotionEvent.AXIS_TILT, tilt);
        }
        MotionEvent input = MotionEvent.obtain(1, 2, action, ids.length, properties, coordinates,
                KeyEvent.META_SHIFT_ON, MotionEvent.BUTTON_PRIMARY, 1, 1, 0, 0,
                InputDevice.SOURCE_MOUSE, 0);
        input.offsetLocation(-10, -20);
        int before = received.size();
        long start = SystemClock.uptimeMillis();
        try {
            check(frame.dispatchTouchEvent(input), "child did not handle event");
            check(received.size() == before + 1, "event dropped or duplicated");
            MotionEvent output = received.get(before);
            check(output.getAction() == action, "action/index changed");
            check(output.getPointerCount() == ids.length, "stale extra pointer");
            check(output.getSource() == InputDevice.SOURCE_TOUCHSCREEN, "source was not normalized");
            check(output.getButtonState() == 0, "mouse button leaked");
            check(output.getMetaState() == KeyEvent.META_SHIFT_ON, "modifier lost");
            check(output.getEventTime() >= start && output.getEventTime() <= SystemClock.uptimeMillis(),
                    "event clock was not normalized");
            for (int i = 0; i < ids.length; i++) {
                check(output.getPointerId(i) == ids[i], "pointer ID changed");
                check(output.getToolType(i) == MotionEvent.TOOL_TYPE_FINGER, "tool was not normalized");
                close(output.getX(i), x[i], "local X changed");
                close(output.getY(i), 100 + i * 30, "local Y changed");
                close(output.getPressure(i), .25f + i * .25f, "pressure changed");
                close(output.getAxisValue(MotionEvent.AXIS_TILT, i), tilt, "stale extra axis");
            }
            close(output.getRawX(), x[0] + 10, "raw X changed");
            close(output.getRawY(), 120, "raw Y changed");
            check(input.getSource() == InputDevice.SOURCE_MOUSE, "original event mutated");
        } finally { input.recycle(); }
    }

    private static void close(float actual, float expected, String message) {
        check(Math.abs(actual - expected) < .01f, message + ": " + actual + " != " + expected);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
