package dev.autovideo.probe;

import com.google.android.apps.auto.sdk.CarActivity;
import com.google.android.apps.auto.sdk.CarActivityService;

/** Legacy Android Auto projection service; no root or host patching in this APK. */
public final class CarService extends CarActivityService {
    @Override public void onCreate() {
        // Persist before entering the remote SDK, which can terminate startup with an exception.
        getSharedPreferences("probe", MODE_PRIVATE).edit()
                .putString("carServiceState", "starting").commit();
        try {
            super.onCreate();
        } catch (RuntimeException | LinkageError error) {
            getSharedPreferences("probe", MODE_PRIVATE).edit()
                    .putString("carServiceState", "error: " + error.getClass().getSimpleName()).commit();
            throw error;
        }
        getSharedPreferences("probe", MODE_PRIVATE).edit()
                .putString("carServiceState", "created").apply();
    }

    @Override public Class<? extends CarActivity> getCarActivity() {
        return CarVideoActivity.class;
    }

    @Override public void onDestroy() {
        getSharedPreferences("probe", MODE_PRIVATE).edit()
                .putString("carServiceState", "destroyed").apply();
        super.onDestroy();
    }
}
