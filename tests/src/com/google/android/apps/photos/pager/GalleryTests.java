package com.google.android.apps.photos.pager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.ListView;
import com.google.android.apps.photos.R;
import java.lang.reflect.Field;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** On-device framework tests. All outbound viewer and file picker launches are intercepted. */
public final class GalleryTests extends Instrumentation {
    private static final String FIXTURE = "org.pixelgalleryredirect.tests";
    private final AtomicReference<HostPhotoPagerActivity> active = new AtomicReference<>();
    private final List<Intent> launches = new ArrayList<>();
    private SharedPreferences prefs;
    private Intent documentRequest;
    private Intent documentResult;
    private boolean rejectMedia;
    private boolean rejectAll;
    private int checks;

    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    private void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        checks++;
    }

    private void await(BooleanSupplier condition, String message) {
        long deadline = SystemClock.elapsedRealtime() + 10000;
        do {
            waitForIdleSync();
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError(message);
    }

    private AlertDialog picker(HostPhotoPagerActivity activity) {
        try {
            Field field = HostPhotoPagerActivity.class.getDeclaredField("picker");
            field.setAccessible(true);
            return (AlertDialog) field.get(activity);
        } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }

    private Intent request(String type) {
        return new Intent("android.provider.action.REVIEW")
                .setDataAndType(Uri.parse("content://org.pixelgalleryredirect.tests/example"), type)
                .putExtra("camera-private-extra", "must not forward")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    private HostPhotoPagerActivity open(Intent intent) {
        launches.clear();
        active.set(null);
        getTargetContext().startActivity(new Intent(intent)
                .setClassName(getTargetContext(), HostPhotoPagerActivity.class.getName())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(() -> active.get() != null, "Activity did not resume");
        return active.get();
    }

    private HostPhotoPagerActivity settings() {
        return open(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER));
    }

    private void close(HostPhotoPagerActivity activity) {
        runOnMainSync(activity::finish);
        await(activity::isDestroyed, "Settings did not close");
    }

    private void cancel(HostPhotoPagerActivity activity) {
        runOnMainSync(() -> picker(activity).cancel());
        await(() -> picker(activity) == null, "Picker did not dismiss");
    }

    private HostPhotoPagerActivity recreate(HostPhotoPagerActivity activity) {
        runOnMainSync(activity::recreate);
        await(() -> active.get() != activity, "Activity did not recreate");
        return active.get();
    }

    private View action(HostPhotoPagerActivity activity, Media kind, int id) {
        return activity.findViewById(kind.panel).findViewById(id);
    }

    private void click(HostPhotoPagerActivity activity, Media kind, int id) {
        runOnMainSync(() -> action(activity, kind, id).performClick());
        waitForIdleSync();
    }

    private void select(HostPhotoPagerActivity activity, Media kind, String choice) {
        ListView list = picker(activity).getListView();
        int position = -1;
        for (int i = 0; i < list.getCount(); i++) {
            Gallery gallery = (Gallery) list.getItemAtPosition(i);
            if (gallery == null) {
                check(activity.isLauncher(), "Ask option belongs only in settings");
                if (Media.ASK.equals(choice)) position = i;
            } else {
                check(gallery.supports(kind), "Incompatible app in picker");
                if (gallery.app.packageName.equals(choice)) position = i;
            }
        }
        final int row = position;
        check(row >= 0, "Choice available");
        runOnMainSync(() -> list.performItemClick(null, row, row));
        waitForIdleSync();
    }

    private void checkViewer(Intent original, String suffix) {
        check(launches.size() == 1, "Exactly one media launch");
        Intent sent = launches.get(0);
        check(sent.getComponent().getClassName().endsWith(suffix), "Resolve activity per type");
        check(sent.getData().equals(original.getData()), "Preserve URI");
        check(sent.getType().equals(original.getType().startsWith("application/") ? "image/jpeg" : original.getType()), "Preserve/normalize MIME");
        check(sent.getFlags() == Intent.FLAG_GRANT_READ_URI_PERMISSION, "Only read grant forwarded");
        check(sent.getClipData().getItemCount() == 1 && sent.getClipData().getItemAt(0).getUri().equals(sent.getData()), "One ClipData read grant");
        check(sent.getExtras() == null, "No incoming extras");
    }

    private void testDiscovery() {
        Context context = getTargetContext();
        int count = 0;
        Set<String> packages = new HashSet<>();
        Collator collator = Collator.getInstance();
        String last = null;
        for (Gallery entry : Gallery.discover(context.getPackageManager(), context.getPackageName())) {
            check(packages.add(entry.app.packageName), "Unique package");
            check(!entry.app.packageName.equals(context.getPackageName()), "Exclude redirect");
            check(last == null || collator.compare(last, entry.name) <= 0, "Sorted app names");
            last = entry.name;
            if (entry.app.packageName.equals(FIXTURE)) {
                count++;
                check(entry.images && entry.videos, "Merge separate photo/video activities");
            }
        }
        check(count == 1, "One fixture row");
        ApplicationInfo app = new ApplicationInfo();
        app.packageName = "org.fossify.gallery";
        check(Gallery.displayName(app, "Gallery").equals("Fossify Gallery"), "Identify Fossify");
        app.packageName = "com.android.gallery3d";
        app.flags = ApplicationInfo.FLAG_SYSTEM;
        check(Gallery.displayName(app, "Gallery").equals("System Gallery"), "Identify system app");
        app.packageName = "other.example";
        check(Gallery.displayName(app, "Other").equals("Other"), "Keep other app names");
        for (int night : new int[]{Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES}) {
            Configuration config = new Configuration();
            config.uiMode = night;
            Context themed = context.createConfigurationContext(config);
            check(themed.getResources().getBoolean(R.bool.light_bars) == (night == Configuration.UI_MODE_NIGHT_NO), "Day/night palette");
        }
    }

    private void testChoices() {
        check(Media.PHOTO.choice(prefs) == null && Media.VIDEO.choice(prefs) == null, "No implicit defaults");
        HostPhotoPagerActivity first = settings();
        check(action(first, Media.PHOTO, R.id.test).getVisibility() == View.GONE, "No test without a viewer");
        click(first, Media.PHOTO, R.id.choose);
        cancel(first);
        check(!first.isFinishing() && Media.PHOTO.choice(prefs) == null, "Cancel leaves settings unchanged");
        close(first);

        HostPhotoPagerActivity camera = open(request("image/jpeg"));
        check(picker(camera) != null && launches.isEmpty(), "First camera use asks");
        cancel(camera);
        check(camera.isFinishing() && Media.PHOTO.choice(prefs) == null, "Camera cancel preserves unset choice");
        HostPhotoPagerActivity rotating = open(request("video/mp4"));
        HostPhotoPagerActivity rotated = recreate(rotating);
        check(picker(rotated).isShowing(), "Picker survives recreation");
        select(rotated, Media.VIDEO, FIXTURE);
        checkViewer(request("video/mp4"), ".Video");
        check(FIXTURE.equals(Media.VIDEO.choice(prefs)) && Media.PHOTO.choice(prefs) == null, "First choice affects only videos");

        prefs.edit().clear().putBoolean("ask_every_time", true).commit();
        check(Media.ASK.equals(Media.PHOTO.choice(prefs)) && Media.ASK.equals(Media.VIDEO.choice(prefs)), "Inherit v1.1 ask mode");
        prefs.edit().clear().putString("package", FIXTURE).commit();
        check(FIXTURE.equals(Media.PHOTO.choice(prefs)) && FIXTURE.equals(Media.VIDEO.choice(prefs)), "Inherit v1.1 fixed choice");
        HostPhotoPagerActivity edit = settings();
        click(edit, Media.VIDEO, R.id.choose);
        HostPhotoPagerActivity restored = recreate(edit);
        select(restored, Media.VIDEO, Media.ASK);
        check(Media.ASK.equals(Media.VIDEO.choice(prefs)) && FIXTURE.equals(Media.PHOTO.choice(prefs)), "Separate video ask preference");
        check(launches.isEmpty(), "Settings changes never launch an app");
        check(action(restored, Media.VIDEO, R.id.test).getVisibility() == View.GONE, "Ask mode has no fixed test target");
        close(restored);

        open(request("image/jpeg"));
        checkViewer(request("image/jpeg"), ".Photo");
        for (int i = 0; i < 2; i++) {
            HostPhotoPagerActivity once = open(request("video/mp4"));
            check(picker(once) != null && launches.isEmpty(), "Ask on every video");
            select(once, Media.VIDEO, FIXTURE);
            checkViewer(request("video/mp4"), ".Video");
            check(Media.ASK.equals(Media.VIDEO.choice(prefs)), "One-time choice retained ask mode");
        }
        HostPhotoPagerActivity ask = open(request("video/mp4"));
        cancel(ask);
        check(Media.ASK.equals(Media.VIDEO.choice(prefs)), "Cancel preserves ask mode");
        HostPhotoPagerActivity fixed = settings();
        click(fixed, Media.VIDEO, R.id.choose);
        select(fixed, Media.VIDEO, FIXTURE);
        click(fixed, Media.PHOTO, R.id.choose);
        select(fixed, Media.PHOTO, Media.ASK);
        check(Media.ASK.equals(Media.PHOTO.choice(prefs)) && FIXTURE.equals(Media.VIDEO.choice(prefs)), "Independent photo ask preference");
        close(fixed);
        open(request("video/mp4"));
        checkViewer(request("video/mp4"), ".Video");
        Media.PHOTO.save(prefs, FIXTURE);
    }

    private void testButtons() {
        HostPhotoPagerActivity screen = settings();
        for (Media kind : Media.values()) {
            launches.clear();
            documentRequest = null;
            documentResult = request(kind == Media.PHOTO ? "image/jpeg" : "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            click(screen, kind, R.id.test);
            await(() -> !launches.isEmpty(), "Test result not dispatched");
            check(documentRequest.hasCategory(Intent.CATEGORY_OPENABLE)
                    && documentRequest.getType().equals(kind.prefix + "*"), "Test picker scoped by type");
            checkViewer(documentResult, kind == Media.PHOTO ? ".Photo" : ".Video");
            check(!screen.isFinishing() && FIXTURE.equals(kind.choice(prefs)), "Test preserves settings");
        }
        launches.clear();
        documentResult = null;
        click(screen, Media.PHOTO, R.id.test);
        check(launches.isEmpty(), "Cancelled test sends nothing");
        documentResult = request("video/mp4");
        click(screen, Media.PHOTO, R.id.test);
        check(launches.isEmpty(), "Reject mismatched test item");
        documentResult = new Intent().setDataAndType(Uri.parse("file:///invalid"), "image/jpeg");
        click(screen, Media.PHOTO, R.id.test);
        check(launches.isEmpty(), "Reject non-content test URI");
        documentResult = request("image/jpeg");
        rejectMedia = true;
        click(screen, Media.PHOTO, R.id.test);
        check(launches.size() == 1 && !screen.isFinishing(), "Failed test stays in settings without launching home");
        rejectMedia = false;
        close(screen);
    }

    private void testRouting() {
        for (String type : new String[]{"image/jpeg", "video/mp4", "application/vnd.google.panorama360+jpg"}) {
            open(request(type));
            checkViewer(request(type), type.startsWith("video") ? ".Video" : ".Photo");
        }
        Uri stream = Uri.parse("content://org.pixelgalleryredirect.tests/sent");
        open(new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, stream));
        check(launches.get(0).getData().equals(stream), "SEND stream forwarded");
        for (Intent invalid : new Intent[]{new Intent("android.provider.action.REVIEW"),
                new Intent().setDataAndType(Uri.parse("file:///invalid"), "image/jpeg"), request("text/plain"),
                new Intent().setData(Uri.parse("content://missing.provider/example"))}) {
            open(invalid);
            check(launches.size() == 1 && Intent.ACTION_MAIN.equals(launches.get(0).getAction()), "Invalid media falls back home");
        }
        rejectMedia = true;
        open(request("image/jpeg"));
        check(launches.size() == 2 && Intent.ACTION_MAIN.equals(launches.get(1).getAction()), "Rejected VIEW falls back home");
        rejectAll = true;
        HostPhotoPagerActivity rejected = open(request("image/jpeg"));
        check(!rejected.isFinishing() && picker(rejected) != null, "Both rejected returns to picker");
        cancel(rejected);
        rejectAll = false;
        rejectMedia = false;
        Media.PHOTO.save(prefs, "missing.gallery.package");
        HostPhotoPagerActivity missing = open(request("image/jpeg"));
        check(picker(missing) != null && launches.isEmpty(), "Missing saved package returns to picker");
        cancel(missing);
        check("missing.gallery.package".equals(Media.PHOTO.choice(prefs)), "Failure cancel retains preference");
    }

    @Override public void onStart() {
        prefs = getTargetContext().getSharedPreferences("gallery", 0);
        Map<String, ?> previous = prefs.getAll();
        Application app = (Application) getTargetContext().getApplicationContext();
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            public void onActivityResumed(Activity a) { if (a instanceof HostPhotoPagerActivity) active.set((HostPhotoPagerActivity) a); }
            public void onActivityCreated(Activity a, Bundle b) {}
            public void onActivityStarted(Activity a) {}
            public void onActivityPaused(Activity a) {}
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            public void onActivityDestroyed(Activity a) {}
        });
        addMonitor(new ActivityMonitor() {
            @Override public ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) {
                    documentRequest = intent;
                    return new ActivityResult(documentResult == null ? Activity.RESULT_CANCELED : Activity.RESULT_OK, documentResult);
                }
                if (intent.getComponent() != null && FIXTURE.equals(intent.getComponent().getPackageName())) {
                    launches.add(new Intent(intent));
                    if (rejectAll || (rejectMedia && Intent.ACTION_VIEW.equals(intent.getAction()))) throw new SecurityException("Test rejection");
                    return new ActivityResult(Activity.RESULT_OK, null);
                }
                return null;
            }
        });
        Bundle result = new Bundle();
        int status = Activity.RESULT_OK;
        try {
            check(!getTargetContext().getSystemService(KeyguardManager.class).isKeyguardLocked(), "Unlock test device first");
            prefs.edit().clear().commit();
            testDiscovery();
            testChoices();
            testButtons();
            testRouting();
            result.putString("stream", "PASS: " + checks + " assertions\n");
        } catch (Throwable failure) {
            result.putString("stream", "FAIL after " + checks + " assertions: " + android.util.Log.getStackTraceString(failure));
            status = Activity.RESULT_CANCELED;
        } finally {
            SharedPreferences.Editor restore = prefs.edit().clear();
            for (Map.Entry<String, ?> entry : previous.entrySet()) {
                if (entry.getValue() instanceof Boolean) restore.putBoolean(entry.getKey(), (Boolean) entry.getValue());
                else restore.putString(entry.getKey(), (String) entry.getValue());
            }
            restore.commit();
        }
        finish(status, result);
    }
}
