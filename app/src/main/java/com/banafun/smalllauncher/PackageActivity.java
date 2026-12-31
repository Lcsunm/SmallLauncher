package com.banafun.smalllauncher;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.UserManager;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PackageActivity extends Activity {
    private static final ExecutorService READER = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler();
    private final Runnable timeout = () -> {
        discard();
        error(R.string.timed_out);
    };
    private TextView heading;
    private TextView description;
    private Button cancel;
    private Button confirm;
    private ScrollView scroll;
    private boolean deleting;
    private boolean submitted;
    private File staged;
    private PackageInfo target;
    private PackageInfo installed;
    private int action;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setResult(RESULT_CANCELED);
        setContentView(R.layout.package_dialog);
        heading = findViewById(R.id.heading);
        description = findViewById(R.id.description);
        scroll = findViewById(R.id.description_scroll);
        cancel = findViewById(R.id.cancel);
        confirm = findViewById(R.id.confirm);
        cancel.setOnClickListener(v -> finish());
        cancel.requestFocus();
        if (state != null && state.getBoolean("submitted")) {
            finish();
            return;
        }

        Intent intent = getIntent();
        Uri uri = intent.getData();
        String request = intent.getAction();
        deleting = Intent.ACTION_DELETE.equals(request) || Intent.ACTION_UNINSTALL_PACKAGE.equals(request);
        boolean installing = Intent.ACTION_VIEW.equals(request) || Intent.ACTION_INSTALL_PACKAGE.equals(request);
        if (uri == null || (!deleting && !installing)) {
            finish();
            return;
        }
        heading.setText(deleting ? R.string.uninstall_title : R.string.install_title);
        description.setText(R.string.preparing);
        if (deleting) {
            if (!"package".equals(uri.getScheme())) {
                error(R.string.no_package);
                return;
            }
            String name = uri.getSchemeSpecificPart();
            installed = lookup(name);
            if (installed == null) {
                error(R.string.no_package);
                return;
            }
            if (!removable(this, installed.applicationInfo)) {
                error(R.string.protected_app);
                return;
            }
            if (permitted()) present(installed, null);
        } else if ("file".equals(uri.getScheme()) || "content".equals(uri.getScheme())) {
            if (permitted()) READER.execute(() -> prepare(uri));
        } else {
            error(R.string.invalid_apk);
        }
    }

    static boolean removable(Context context, ApplicationInfo app) {
        if (app == null || context.getPackageName().equals(app.packageName)
                || app.uid < android.os.Process.FIRST_APPLICATION_UID || app.sourceDir == null) {
            return false;
        }
        if (app.sourceDir.startsWith("/system/preloadapp/")) return true;
        return (app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0;
    }

    private PackageInfo lookup(String name) {
        if (name == null || name.isEmpty()) return null;
        try {
            return getPackageManager().getPackageInfo(name, 0);
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        }
    }

    private boolean permitted() {
        String permission = deleting ? Manifest.permission.DELETE_PACKAGES : Manifest.permission.INSTALL_PACKAGES;
        if (checkCallingOrSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            error(deleting ? R.string.missing_delete : R.string.missing_install);
            return false;
        }
        Bundle limits = ((UserManager) getSystemService(USER_SERVICE)).getUserRestrictions();
        if (limits.getBoolean(deleting ? "no_uninstall_apps" : "no_install_apps")
                || (!deleting && limits.getBoolean("no_install_unknown_sources"))) {
            error(R.string.restricted);
            return false;
        }
        if (!deleting && Settings.Global.getInt(getContentResolver(),
                Settings.Global.INSTALL_NON_MARKET_APPS, 0) == 0) {
            error(R.string.unknown_source);
            Intent security = new Intent(Settings.ACTION_SECURITY_SETTINGS);
            if (security.resolveActivity(getPackageManager()) != null) {
                confirm.setText(R.string.security);
                confirm.setVisibility(View.VISIBLE);
                confirm.setEnabled(true);
                confirm.setOnClickListener(v -> {
                    try {
                        startActivity(security);
                    } catch (RuntimeException e) {
                        Toast.makeText(this, R.string.unavailable, Toast.LENGTH_SHORT).show();
                    }
                    finish();
                });
            }
            return false;
        }
        return true;
    }

    // Parse and install one immutable-to-the-sender snapshot, including for content:// grants.
    private void prepare(Uri uri) {
        File snapshot = null;
        try {
            if ("file".equals(uri.getScheme())) {
                String path = new File(uri.getPath()).getCanonicalPath();
                if (!path.startsWith("/storage/") && !path.startsWith("/mnt/")
                        && !path.startsWith("/sdcard/")) throw new IOException();
            }
            File dir = getDir("apk_stage", MODE_PRIVATE);
            File[] old = dir.listFiles();
            if (old != null) {
                for (File f : old) {
                    if (f.lastModified() < System.currentTimeMillis() - 86400000L) f.delete();
                }
            }
            snapshot = File.createTempFile("pending-", ".apk", dir);
            long budget = dir.getUsableSpace() - 4L * 1024 * 1024;
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(snapshot)) {
                if (in == null) throw new IOException();
                byte[] bytes = new byte[32768];
                int read;
                while ((read = in.read(bytes)) != -1) {
                    if (isFinishing() || isDestroyed()) return;
                    budget -= read;
                    if (budget < 0) {
                        main.post(() -> error(R.string.no_space));
                        return;
                    }
                    out.write(bytes, 0, read);
                }
            }
            PackageInfo info = getPackageManager().getPackageArchiveInfo(
                    snapshot.getPath(), PackageManager.GET_PERMISSIONS);
            if (info == null || info.applicationInfo == null) throw new IOException();
            info.applicationInfo.sourceDir = snapshot.getPath();
            info.applicationInfo.publicSourceDir = snapshot.getPath();
            File ready = snapshot;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) {
                    ready.delete();
                    return;
                }
                staged = ready;
                installed = lookup(info.packageName);
                if (installed != null && !removable(this, installed.applicationInfo)) {
                    error(R.string.protected_update);
                    return;
                }
                present(info, ready);
            });
            snapshot = null;
        } catch (IOException | RuntimeException failed) {
            main.post(() -> error(R.string.invalid_apk));
        } finally {
            if (snapshot != null) snapshot.delete();
        }
    }

    private static String singleLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").trim();
    }

    private void present(PackageInfo info, File apk) {
        target = info;
        PackageManager pm = getPackageManager();
        action = deleting ? R.string.uninstall : installed == null ? R.string.install : R.string.update;
        if (!deleting && installed != null) heading.setText(R.string.update_title);
        String name = singleLine(info.applicationInfo.loadLabel(pm).toString());
        String version = info.versionName == null ? String.valueOf(info.versionCode) : singleLine(info.versionName);
        StringBuilder text = new StringBuilder(getString(R.string.confirm_package, name,
                info.packageName, getString(R.string.version_info, version)));
        if (apk == null) {
            text.append('\n').append(getString(R.string.delete_warning));
        } else {
            text.append(" · ").append(Formatter.formatFileSize(this, apk.length()));
            if (info.requestedPermissions != null && info.requestedPermissions.length > 0) {
                text.append("\n\n").append(getString(R.string.permission_list));
                for (String permission : info.requestedPermissions) {
                    String label = permission;
                    try {
                        PermissionInfo p = pm.getPermissionInfo(permission, 0);
                        if ("android".equals(p.packageName)) label = p.loadLabel(pm).toString();
                    } catch (PackageManager.NameNotFoundException ignored) {
                        // Keep the permission name when there is no system label.
                    }
                    text.append("\n• ").append(singleLine(label));
                }
            }
        }
        description.setText(text);
        confirm.setText(action);
        confirm.setVisibility(View.VISIBLE);
        confirm.setOnClickListener(v -> submit());
        cancel.requestFocus();
    }

    private void submit() {
        if (submitted || !hasWindowFocus() || !permitted()) return;
        PackageInfo current = lookup(target.packageName);
        boolean changed = installed == null
                ? current != null
                : current == null || installed.lastUpdateTime != current.lastUpdateTime
                    || installed.applicationInfo.uid != current.applicationInfo.uid
                    || !removable(this, current.applicationInfo);
        if (changed) {
            error(R.string.package_changed);
            return;
        }
        submitted = true;
        cancel.setEnabled(false);
        confirm.setEnabled(false);
        description.setText(R.string.working);
        scroll.scrollTo(0, 0);
        main.postDelayed(timeout, 120000);
        KitKatPackages.Result callback = code -> main.post(() -> completed(code));
        try {
            if (deleting) {
                KitKatPackages.uninstall(getPackageManager(), target.packageName, callback);
            } else {
                // KitKat's container service opens a file URI under a separate UID.
                if (!staged.setReadOnly() || !staged.getParentFile().setExecutable(true, false)
                        || !staged.setReadable(true, false)) {
                    throw new IOException();
                }
                KitKatPackages.install(getPackageManager(), staged, installed != null, getPackageName(), callback);
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException failed) {
            main.removeCallbacks(timeout);
            discard();
            error(R.string.operation_failed);
        }
    }

    private void completed(int code) {
        main.removeCallbacks(timeout);
        discard();
        if (isFinishing() || isDestroyed()) return;
        if (code == 1) {
            setResult(RESULT_OK, new Intent().putExtra("android.intent.extra.INSTALL_RESULT", code));
            Toast.makeText(this, getString(R.string.result_ok, getString(action)), Toast.LENGTH_SHORT).show();
            finish();
        } else {
            setResult(RESULT_FIRST_USER, new Intent().putExtra("android.intent.extra.INSTALL_RESULT", code));
            if (!deleting && code == -4) error(R.string.no_space);
            else if (!deleting && code == -7) error(R.string.signature_conflict);
            else if (!deleting && code == -25) error(R.string.version_too_low);
            else showError(getString(R.string.result_failed, getString(action), code));
        }
    }

    private void error(int message) {
        showError(getString(message));
    }

    private void showError(String message) {
        if (isFinishing() || isDestroyed()) return;
        description.setText(message);
        scroll.scrollTo(0, 0);
        confirm.setVisibility(View.GONE);
        cancel.setEnabled(true);
        cancel.setText(android.R.string.ok);
        cancel.requestFocus();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            int step = Math.max(1, scroll.getHeight() / 2);
            scroll.scrollBy(0, keyCode == KeyEvent.KEYCODE_DPAD_UP ? -step : step);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putBoolean("submitted", submitted);
        super.onSaveInstanceState(outState);
    }

    private void discard() {
        if (staged != null) {
            if (!staged.delete()) staged.setReadable(false, false);
            staged = null;
        }
    }

    @Override
    protected void onDestroy() {
        if (!submitted) discard();
        super.onDestroy();
    }
}
