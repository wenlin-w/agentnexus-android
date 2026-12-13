package io.github.wenlin_w.agentnexus;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Build;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;

/**
 * Android 15 draws apps edge to edge (under the status and navigation bars)
 * and no longer resizes the window for the keyboard. Wrapping the content in
 * a frame padded by the system bars and the keyboard keeps the page clear of
 * both; the padding is painted in the page's header color.
 */
final class Insets {
    private Insets() {}

    static boolean night(Activity a) {
        return (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Puts content into a padded frame and makes it the activity's view. */
    static FrameLayout wrap(Activity a, View content) {
        FrameLayout root = new FrameLayout(a);
        int bar = night(a) ? 0xff171a20 : 0xffffffff; // --panel in app.css (dark / light)
        root.setBackgroundColor(bar);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        // first, so the window has its decor view: before that,
        // getInsetsController() throws on Android 16 (a NullPointerException
        // inside PhoneWindow)
        a.setContentView(root);
        Window w = a.getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, in) -> {
                android.graphics.Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets ime = in.getInsets(WindowInsets.Type.ime());
                v.setPadding(s.left, s.top, s.right, Math.max(s.bottom, ime.bottom));
                return WindowInsets.CONSUMED;
            });
            WindowInsetsController c = w.getDecorView().getWindowInsetsController();
            if (c != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(night(a) ? 0 : light, light);
            }
        } else { // Android 8–10: the system still lays the window out below the bars
            w.setStatusBarColor(bar);
            w.setNavigationBarColor(bar);
            if (night(a)) w.getDecorView().setSystemUiVisibility(0);
        }
        root.requestApplyInsets();
        return root;
    }
}
