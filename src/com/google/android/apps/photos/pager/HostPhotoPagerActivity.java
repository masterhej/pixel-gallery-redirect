package com.google.android.apps.photos.pager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.apps.photos.R;
import java.util.List;

/** Bridges Pixel Camera's Google Photos contract to a user-selected media viewer. */
public final class HostPhotoPagerActivity extends Activity {
    private static final String TAG = "PixelGalleryRedirect";
    private static final int TEST_PHOTO = 1, TEST_VIDEO = 2;
    private boolean dispatched;
    private Media choosing;
    private String testTarget;
    private Intent pendingTest;
    private boolean unlocking;
    private boolean resumed;
    private String explanation;
    private String pendingPackage;
    private AlertDialog picker;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            dispatched = state.getBoolean("dispatched");
            choosing = (Media) state.getSerializable("choosing");
            testTarget = state.getString("testTarget");
            pendingTest = state.getParcelable("pendingTest");
            explanation = state.getString("explanation");
            pendingPackage = state.getString("pendingPackage");
        }
        if (dispatched) finish();
    }

    @Override public void onSaveInstanceState(Bundle state) {
        state.putBoolean("dispatched", dispatched);
        state.putSerializable("choosing", choosing);
        state.putString("testTarget", testTarget);
        state.putParcelable("pendingTest", pendingTest);
        state.putString("explanation", explanation);
        state.putString("pendingPackage", pendingPackage);
        super.onSaveInstanceState(state);
    }

    @Override public void onResume() {
        super.onResume();
        resumed = true;
        proceed();
    }

    @Override public void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override public void onDestroy() {
        if (picker != null) picker.dismiss();
        super.onDestroy();
    }

    private void proceed() {
        if (!resumed || dispatched || isFinishing() || isDestroyed() || unlocking) return;
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        if (keyguard.isKeyguardLocked()) {
            unlocking = true;
            keyguard.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override public void onDismissSucceeded() {
                    unlocking = false;
                    // onResume also retries if the callback arrives while paused.
                    proceed();
                }
                @Override public void onDismissCancelled() { unlocking = false; finish(); }
                @Override public void onDismissError() { unlocking = false; finish(); }
            });
            return;
        }
        if (isLauncher()) {
            showSettings();
            if (choosing != null && picker == null) showPicker(choosing, explanation);
            if (pendingTest != null) {
                Intent test = pendingTest;
                pendingTest = null;
                if (!openMedia(test, true)) toast("This app couldn’t open the test item. Try another app.");
            }
            return;
        }
        if (picker != null) return;
        Intent view = mediaIntent(getIntent());
        String type = view != null ? view.getType() : getIntent().getType();
        Media kind = type != null && type.startsWith("video/") ? Media.VIDEO : Media.PHOTO;
        String target = pendingPackage != null ? pendingPackage : kind.choice(preferences());
        if (choosing != null || target == null || Media.ASK.equals(target)) showPicker(kind, explanation);
        else redirect(kind, target, view);
    }

    boolean isLauncher() {
        return Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER);
    }

    private SharedPreferences preferences() { return getSharedPreferences("gallery", MODE_PRIVATE); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }

    private void showSettings() {
        if (findViewById(R.id.settings) == null) setContentView(R.layout.settings);
        List<Gallery> apps = Gallery.discover(getPackageManager(), getPackageName());
        for (Media kind : Media.values()) {
            View panel = findViewById(kind.panel);
            TextView title = panel.findViewById(R.id.kind);
            title.setText(kind.title);
            title.setTextColor(getColor(kind.color));
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(kind.icon, 0, 0, 0);

            String selected = kind.choice(preferences());
            Gallery current = null;
            for (Gallery app : apps) {
                if (app.app.packageName.equals(selected) && app.supports(kind)) current = app;
            }
            TextView label = panel.findViewById(R.id.viewer);
            ImageView icon = panel.findViewById(R.id.icon);
            icon.setVisibility(current == null ? View.GONE : View.VISIBLE);
            if (current != null) {
                label.setText(current.label());
                icon.setImageDrawable(current.app.loadIcon(getPackageManager()));
            } else if (Media.ASK.equals(selected)) label.setText("Ask every time");
            else if (selected == null) label.setText("No app chosen");
            else label.setText("App unavailable");

            Button choose = panel.findViewById(R.id.choose);
            choose.setText(current == null ? "Choose app" : "Change app");
            choose.setContentDescription("Choose " + kind.singular + " app");
            choose.setOnClickListener(v -> showPicker(kind, null));
            Button test = panel.findViewById(R.id.test);
            test.setText("Test " + kind.singular);
            test.setVisibility(current == null ? View.GONE : View.VISIBLE);
            test.setOnClickListener(v -> startTest(kind, selected));
        }
    }

    private void startTest(Media kind, String selected) {
        testTarget = selected;
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(kind.prefix + "*");
        try {
            startActivityForResult(pick, kind == Media.PHOTO ? TEST_PHOTO : TEST_VIDEO);
        } catch (ActivityNotFoundException | SecurityException e) {
            testTarget = null;
            toast("No file picker available. Try a preview in Pixel Camera.");
        }
    }

    @Override protected void onActivityResult(int requestCode, int result, Intent data) {
        super.onActivityResult(requestCode, result, data);
        if (!isLauncher() || (requestCode != TEST_PHOTO && requestCode != TEST_VIDEO)) return;
        String target = testTarget;
        testTarget = null;
        if (result != RESULT_OK || data == null || target == null) return;
        Media kind = requestCode == TEST_PHOTO ? Media.PHOTO : Media.VIDEO;
        // Never send a chosen document to a different app if settings changed mid-test.
        if (!target.equals(kind.choice(preferences()))) return;
        Intent view = mediaIntent(data);
        if (view == null || !view.getType().startsWith(kind.prefix)) {
            toast("Choose a " + kind.singular + " to test this app.");
            return;
        }
        // Wait for onResume and the unlock check, just like a camera preview.
        pendingTest = view.setPackage(target);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void showPicker(Media kind, String message) {
        choosing = kind;
        explanation = message;
        List<Gallery> galleries = Gallery.discover(getPackageManager(), getPackageName());
        galleries.removeIf(gallery -> !gallery.supports(kind));
        final int offset = isLauncher() ? 1 : 0;
        String selected = kind.choice(preferences());
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Choose a " + kind.singular + " app")
                .setNegativeButton("Cancel", (dialog, which) -> cancelPicker())
                .setOnCancelListener(dialog -> cancelPicker());
        if (galleries.isEmpty()) message = "Install or enable a " + kind.singular + " viewer to continue.";
        if (message != null) {
            TextView heading = new TextView(this);
            heading.setText(message);
            heading.setPadding(dp(24), dp(12), dp(24), dp(12));
            builder.setView(heading);
        }
        builder.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return galleries.size() + offset; }
            @Override public Gallery getItem(int position) { return position < offset ? null : galleries.get(position - offset); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                Gallery gallery = getItem(position);
                LinearLayout row = new LinearLayout(HostPhotoPagerActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(24), dp(12), dp(24), dp(12));
                ImageView icon = new ImageView(HostPhotoPagerActivity.this);
                if (gallery == null) icon.setImageResource(android.R.drawable.ic_menu_help);
                else icon.setImageDrawable(gallery.app.loadIcon(getPackageManager()));
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                row.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
                TextView label = new TextView(HostPhotoPagerActivity.this);
                boolean current = gallery == null ? Media.ASK.equals(selected) : gallery.app.packageName.equals(selected);
                label.setText((gallery == null ? "Ask every time" : gallery.label()) + (current ? "\nCurrent choice" : ""));
                label.setTextSize(16);
                label.setTextColor(getColor(R.color.primary));
                label.setPadding(dp(16), 0, 0, 0);
                row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                return row;
            }
        }, (dialog, which) -> {
            picker = null;
            String choice = which < offset ? Media.ASK : galleries.get(which - offset).app.packageName;
            if (isLauncher() || !Media.ASK.equals(selected)) {
                if (!kind.save(preferences(), choice)) {
                    showPicker(kind, "Could not save your choice. Please try again.");
                    return;
                }
            }
            choosing = null;
            explanation = null;
            if (!isLauncher()) pendingPackage = choice;
            proceed();
        });
        picker = builder.show();
    }

    private void cancelPicker() {
        choosing = null;
        picker = null;
        explanation = null;
        if (!isLauncher()) finish();
    }

    private Uri mediaUri(Intent incoming) {
        Uri uri = incoming.getData();
        if (uri == null && Intent.ACTION_SEND.equals(incoming.getAction())) {
            Object stream = incoming.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) uri = (Uri) stream;
        }
        return uri != null && "content".equals(uri.getScheme()) ? uri : null;
    }

    private String mediaType(Intent incoming, Uri uri) {
        String type = incoming.getType();
        if (type == null && uri != null) {
            try { type = getContentResolver().getType(uri); }
            catch (RuntimeException ignored) { /* Missing or inaccessible provider: use home. */ }
        }
        return "application/vnd.google.panorama360+jpg".equals(type) ? "image/jpeg" : type;
    }

    private Intent mediaIntent(Intent incoming) {
        Uri uri = mediaUri(incoming);
        if (uri == null) return null;
        String type = mediaType(incoming, uri);
        if (type == null || !(type.startsWith("image/") || type.startsWith("video/"))) return null;
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, type);
        view.setClipData(ClipData.newRawUri("Camera media", uri));
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return view;
    }

    private boolean openMedia(Intent view, boolean testing) {
        List<ResolveInfo> handlers = getPackageManager().queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY);
        for (ResolveInfo handler : handlers) {
            if (!Gallery.available(handler.activityInfo) || !view.getPackage().equals(handler.activityInfo.packageName)) continue;
            Intent explicit = new Intent(view).setClassName(view.getPackage(), handler.activityInfo.name);
            if (launch(explicit, testing)) return true;
        }
        return false;
    }

    private void redirect(Media kind, String packageName, Intent view) {
        if (view != null && openMedia(view.setPackage(packageName), false)) return;
        Intent home = getPackageManager().getLaunchIntentForPackage(packageName);
        if (home != null && launch(home, false)) return;
        pendingPackage = null;
        showPicker(kind, "Your chosen app couldn’t open this preview. Choose another app to continue.");
    }

    private boolean launch(Intent intent, boolean testing) {
        try {
            startActivity(intent);
            if (!testing) {
                dispatched = true;
                finish();
            }
            return true;
        } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException e) {
            // Do not log photo URIs or camera extras.
            Log.w(TAG, "Gallery launch unavailable: " + e.getClass().getSimpleName());
            return false;
        }
    }
}
