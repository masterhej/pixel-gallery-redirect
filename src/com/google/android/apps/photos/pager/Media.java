package com.google.android.apps.photos.pager;

import android.content.SharedPreferences;
import com.google.android.apps.photos.R;

/** A missing preference prompts once. An empty package means ask on every preview. */
enum Media {
    PHOTO("photo_viewer", "image/", "Photos", "photo", R.id.photos, R.drawable.photo, R.color.blue),
    VIDEO("video_viewer", "video/", "Videos", "video", R.id.videos, R.drawable.video, R.color.green);

    static final String ASK = "";
    final String key, prefix, title, singular;
    final int panel, icon, color;

    Media(String key, String prefix, String title, String singular, int panel, int icon, int color) {
        this.key = key;
        this.prefix = prefix;
        this.title = title;
        this.singular = singular;
        this.panel = panel;
        this.icon = icon;
        this.color = color;
    }

    String choice(SharedPreferences prefs) {
        // Inherit v1.1's single preference until this specific type is configured.
        String legacy = prefs.getBoolean("ask_every_time", false) ? ASK : prefs.getString("package", null);
        return prefs.getString(key, legacy);
    }

    boolean save(SharedPreferences prefs, String choice) {
        return prefs.edit().putString(key, choice).commit();
    }
}
