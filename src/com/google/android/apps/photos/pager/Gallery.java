package com.google.android.apps.photos.pager;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One row per installed viewer, even if photos and videos use separate activities. */
final class Gallery {
    final ApplicationInfo app;
    final String name;
    boolean images;
    boolean videos;
    private boolean duplicate;

    private Gallery(ApplicationInfo app, PackageManager pm) {
        this.app = app;
        name = displayName(app, app.loadLabel(pm).toString());
    }

    static String displayName(ApplicationInfo app, String label) {
        if ("org.fossify.gallery".equals(app.packageName)) return "Fossify Gallery";
        // The bundled com.android.gallery3d also ships on systems other than GrapheneOS.
        if ("com.android.gallery3d".equals(app.packageName) && (app.flags & ApplicationInfo.FLAG_SYSTEM) != 0)
            return "System Gallery";
        return label;
    }

    String label() {
        return duplicate ? name + "\n" + app.packageName : name;
    }

    boolean supports(Media kind) {
        return kind == Media.VIDEO ? videos : images;
    }

    static boolean available(ActivityInfo info) {
        return info != null && info.exported && info.enabled && info.applicationInfo.enabled;
    }

    static List<Gallery> discover(PackageManager pm, String self) {
        Map<String, Gallery> packages = new HashMap<>();
        for (Media kind : Media.values()) {
            Intent query = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.parse("content://media/external/"), kind.prefix + "*");
            for (ResolveInfo result : pm.queryIntentActivities(query, PackageManager.MATCH_DEFAULT_ONLY)) {
                ActivityInfo info = result.activityInfo;
                if (!available(info) || self.equals(info.packageName)) continue;
                Gallery gallery = packages.computeIfAbsent(info.packageName, key -> new Gallery(info.applicationInfo, pm));
                if (kind == Media.PHOTO) gallery.images = true;
                else gallery.videos = true;
            }
        }
        List<Gallery> galleries = new ArrayList<>(packages.values());
        Collator collator = Collator.getInstance();
        galleries.sort((a, b) -> {
            int byName = collator.compare(a.name, b.name);
            return byName != 0 ? byName : a.app.packageName.compareTo(b.app.packageName);
        });
        for (int i = 1; i < galleries.size(); i++) {
            Gallery a = galleries.get(i - 1), b = galleries.get(i);
            if (collator.compare(a.name, b.name) == 0) a.duplicate = b.duplicate = true;
        }
        return galleries;
    }
}
