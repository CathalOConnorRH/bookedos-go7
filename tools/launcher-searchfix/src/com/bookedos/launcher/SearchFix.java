// SPDX-License-Identifier: AGPL-3.0-only
package com.bookedos.launcher;

import android.app.search.SearchAction;
import android.app.search.SearchTarget;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.util.Log;
import java.io.File;
import java.util.List;

/**
 * BookedOS, 2026-11-14 ("Search on Google, YouTube, Maps showing in grey for icons ... inject the icons, but it
 * takes you to Play Store to install them if they aren't installed"). Android System Intelligence offers "Search on
 * Google / YouTube / Maps" rows in the launcher's search even when those apps are not installed: no icon (grey square)
 * and an intent for the missing package (a tap did nothing). The launcher calls fix() first thing when its on-device
 * results arrive (o3.b(List)). A row whose intent names an app that is not installed, and for which BookedOS ships the
 * app's real icon in /system/etc/booxos/icons/PACKAGE.png, gets that icon and opens the app's Play Store page. Installed
 * apps and every other row are left exactly as they came. Any failure leaves the list untouched.
 */
public final class SearchFix {
    private static final String ICONS = "/system/etc/booxos/icons/";

    private SearchFix() {}

    public static void fix(Context context, List list) {
        if (context == null || list == null) return;
        try {
            PackageManager pm = context.getPackageManager();
            for (int i = 0; i < list.size(); i++) {
                Object o = list.get(i);
                if (!(o instanceof SearchTarget)) continue;
                SearchTarget t = (SearchTarget) o;
                SearchAction a = t.getSearchAction();
                if (a == null || a.getIntent() == null) continue;
                String pkg = a.getIntent().getPackage();
                if (pkg == null || installed(pm, pkg)) continue;
                File icon = new File(ICONS + pkg + ".png");
                if (!icon.exists()) continue;
                Intent market = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg))
                        .setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                SearchAction.Builder ab = new SearchAction.Builder(a.getId(), String.valueOf(a.getTitle()))
                        .setIcon(Icon.createWithFilePath(icon.getPath())).setIntent(market);
                if (a.getSubtitle() != null) ab.setSubtitle(a.getSubtitle());
                if (a.getContentDescription() != null) ab.setContentDescription(a.getContentDescription());
                if (a.getUserHandle() != null) ab.setUserHandle(a.getUserHandle());
                if (a.getExtras() != null) ab.setExtras(a.getExtras());
                SearchTarget.Builder tb = new SearchTarget.Builder(t.getResultType(), t.getLayoutType(), t.getId())
                        .setScore(t.getScore()).setShouldHide(t.isHidden()).setSearchAction(ab.build());
                if (t.getParentId() != null) tb.setParentId(t.getParentId());
                if (t.getPackageName() != null) tb.setPackageName(t.getPackageName());
                if (t.getUserHandle() != null) tb.setUserHandle(t.getUserHandle());
                if (t.getExtras() != null) tb.setExtras(t.getExtras());
                list.set(i, tb.build());
            }
        } catch (Throwable e) {
            Log.w("BooxSearchFix", "left the search results as they came", e);
        }
    }

    private static boolean installed(PackageManager pm, String pkg) {
        try {
            pm.getApplicationInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
