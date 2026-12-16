// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.sleepscreen;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.ImageView;

/** Presents the sleep artwork through SurfaceFlinger and dismisses it on the next wake. */
public final class SleepScreenActivity extends Activity {
    private boolean screenWentOff;

    private final BroadcastReceiver screenState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                screenWentOff = true;
            } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) && screenWentOff) {
                finishAndRemoveTask();
            }
        }
    };

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        setShowWhenLocked(true);
        getWindow().setDecorFitsSystemWindows(false);
        var artwork = new ImageView(this);
        artwork.setBackgroundColor(Color.WHITE);
        artwork.setScaleType(ImageView.ScaleType.FIT_CENTER);
        artwork.setImageResource(R.drawable.screen_off);
        artwork.setContentDescription("Press power to wake");
        setContentView(artwork);
        var filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenState, filter, Context.RECEIVER_NOT_EXPORTED);
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && getWindow().getInsetsController() != null) {
            getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        }
    }

    @Override
    public void onDestroy() {
        unregisterReceiver(screenState);
        super.onDestroy();
    }
}
