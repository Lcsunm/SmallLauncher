package com.banafun.smalllauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class Catalog {
    // Use the same query for counts and details, including disabled and private activities.
    private static final int ACTIVITY_FLAGS =
            PackageManager.GET_ACTIVITIES | PackageManager.GET_DISABLED_COMPONENTS;

    static final class Entry {
        final ApplicationInfo app;
        final String title;
        final ActivityInfo activity;
        final int activityCount;

        Entry(PackageInfo pkg, String title) {
            this.app = pkg.applicationInfo;
            this.title = title;
            this.activity = null;
            this.activityCount = pkg.activities.length;
        }

        Entry(ActivityInfo activity, String title) {
            this.app = activity.applicationInfo;
            this.title = title;
            this.activity = activity;
            this.activityCount = 0;
        }

        ComponentName component() {
            return new ComponentName(app.packageName, activity.name);
        }
    }

    private final PackageManager pm;
    private final String self;

    Catalog(Context context) {
        pm = context.getPackageManager();
        self = context.getPackageName();
    }

    private boolean visible(ApplicationInfo app, boolean showSystem) {
        int systemFlags = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        return app != null && app.enabled && !self.equals(app.packageName)
                && (showSystem || (app.flags & systemFlags) == 0);
    }

    List<Entry> apps(boolean showSystem, boolean browse) {
        List<Entry> rows = new ArrayList<>();
        if (browse) {
            // Include packages that have activities but no LAUNCHER icon.
            for (PackageInfo pkg : pm.getInstalledPackages(ACTIVITY_FLAGS)) {
                ApplicationInfo app = pkg.applicationInfo;
                if (visible(app, showSystem) && pkg.activities != null && pkg.activities.length > 0) {
                    rows.add(new Entry(pkg, app.loadLabel(pm).toString()));
                }
            }
        } else {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            Set<String> seen = new HashSet<>();
            for (ResolveInfo result : pm.queryIntentActivities(query, 0)) {
                ActivityInfo activity = result.activityInfo;
                ApplicationInfo app = activity.applicationInfo;
                if (activity.exported && visible(app, showSystem) && seen.add(app.packageName)) {
                    rows.add(new Entry(activity, result.loadLabel(pm).toString()));
                }
            }
        }
        Collator collator = Collator.getInstance();
        Collections.sort(rows, (a, b) -> collator.compare(a.title, b.title));
        return rows;
    }

    List<Entry> activities(String packageName) {
        List<Entry> rows = new ArrayList<>();
        try {
            ActivityInfo[] infos = pm.getPackageInfo(packageName, ACTIVITY_FLAGS).activities;
            if (infos == null) return rows;
            Intent launch = pm.getLaunchIntentForPackage(packageName);
            ComponentName main = launch == null ? null : launch.getComponent();
            for (ActivityInfo info : infos) {
                Entry entry = new Entry(info, info.loadLabel(pm).toString());
                if (entry.component().equals(main)) {
                    rows.add(0, entry);
                } else {
                    rows.add(entry);
                }
            }
        } catch (PackageManager.NameNotFoundException ignored) {
            // The app was removed between the tap and the package lookup.
        }
        return rows;
    }
}
