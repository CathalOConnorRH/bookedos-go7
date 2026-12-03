// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.systemui;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import java.util.List;

/**
 * SystemUI's "Viewing full screen" notice (ImmersiveModeConfirmation) is skipped for the device's own apps: every
 * com.bookedos.* app and every app preinstalled on the system image (the sleep and lock screens, the reader, Settings).
 * An app the person installed still gets Android's notice the first time it hides the system bars (2026-12-02).
 * Called by the patched ImmersiveModeConfirmation.immersiveModeChanged (tools/patch-systemui-immersive.py) just before
 * it schedules the notice; any failure answers false, so the stock behaviour wins.
 */
public final class ImmersiveFilter {
    private ImmersiveFilter() {}

    public static boolean isOwnApp(Context context) {
        try {
            ActivityManager am = context.getSystemService(ActivityManager.class);
            if (am == null) return false;
            @SuppressWarnings("deprecation")
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty() || tasks.get(0).topActivity == null) return false;
            String pkg = tasks.get(0).topActivity.getPackageName();
            if (pkg.startsWith("com.bookedos.")) return true;
            ApplicationInfo ai = context.getPackageManager().getApplicationInfo(pkg, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (Throwable t) {
            return false;
        }
    }
}
