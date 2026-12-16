// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.sleepscreen;

import android.app.Activity;
import android.os.Bundle;
import android.util.AtomicFile;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class FrontLightActivity extends Activity {
    private static final int MAX_LEVEL = 32;
    private static final Executor WRITES = Executors.newSingleThreadExecutor();

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        var layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        layout.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars());
            view.setPadding(padding + bars.left, padding + bars.top,
                    padding + bars.right, padding + bars.bottom);
            return insets;
        });

        var title = new TextView(this);
        title.setText("Front Light");
        title.setTextAppearance(android.R.style.TextAppearance_Material_Headline);
        layout.addView(title);

        var label = new TextView(this);
        label.setText("Warmth");
        label.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
        label.setPadding(0, padding, 0, 0);
        layout.addView(label);

        var warmth = new AtomicFile(new File(createDeviceProtectedStorageContext().getFilesDir(), "warmth"));
        var slider = new SeekBar(this);
        slider.setId(View.generateViewId());
        slider.setMax(MAX_LEVEL);
        slider.setProgress(readLevel(warmth));
        label.setLabelFor(slider.getId());
        slider.setContentDescription("Front light warmth");
        layout.addView(slider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int level, boolean fromUser) {
                if (fromUser) WRITES.execute(() -> writeLevel(warmth, level));
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        setContentView(layout);
    }

    private static int readLevel(AtomicFile warmth) {
        try {
            byte[] data = Files.readAllBytes(warmth.getBaseFile().toPath());
            int level = Integer.parseInt(new String(data, StandardCharsets.US_ASCII));
            return Math.max(0, Math.min(MAX_LEVEL, level));
        } catch (NoSuchFileException absent) {
            return 0;
        } catch (IOException | NumberFormatException error) {
            Log.w("FrontLight", "Cannot read warmth level", error);
            return 0;
        }
    }

    private static void writeLevel(AtomicFile warmth, int level) {
        FileOutputStream output = null;
        try {
            output = warmth.startWrite();
            output.write(Integer.toString(level).getBytes(StandardCharsets.US_ASCII));
            warmth.finishWrite(output);
        } catch (IOException error) {
            warmth.failWrite(output);
            Log.w("FrontLight", "Cannot save warmth level", error);
        }
    }
}
