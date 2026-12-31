package com.banafun.smalllauncher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import com.banafun.smalllauncher.Catalog.Entry;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class HomeActivity extends Activity {
    private static final String SYSTEM = "system";
    private static final String ACTIVITIES = "activities";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Rows adapter = new Rows();
    private SharedPreferences prefs;
    private Catalog catalog;
    private ListView list;
    private View more;
    private TextView back;
    private List<Entry> apps = Collections.emptyList();
    private String currentPackage;
    private int appPosition;
    private int generation;

    private final BroadcastReceiver clockReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateClock();
        }
    };

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            reload();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.home);
        prefs = getPreferences(MODE_PRIVATE);
        catalog = new Catalog(this);
        more = findViewById(R.id.more);
        more.setOnClickListener(v -> showMenu());
        back = findViewById(R.id.back);
        back.setOnClickListener(v -> showApps());
        list = findViewById(R.id.list);
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> select(position));
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (currentPackage != null || position < 0 || position >= apps.size()) return false;
            showAppMenu(apps.get(position));
            return true;
        });
        list.setOnKeyListener((view, key, event) -> {
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && currentPackage == null
                    && event.getAction() == KeyEvent.ACTION_DOWN) {
                return more.requestFocus();
            }
            return false;
        });

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        listen(packageReceiver, filter);
        reload();
    }

    private void listen(BroadcastReceiver receiver, IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter clock = new IntentFilter(Intent.ACTION_TIME_TICK);
        clock.addAction(Intent.ACTION_TIME_CHANGED);
        clock.addAction(Intent.ACTION_DATE_CHANGED);
        clock.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        listen(clockReceiver, clock);
        updateClock();
    }

    private void updateClock() {
        Date now = new Date();
        TextView time = findViewById(R.id.time);
        TextView date = findViewById(R.id.date);
        time.setText(new SimpleDateFormat("HH:mm", Locale.CHINA).format(now));
        date.setText(new SimpleDateFormat("yyyy年M月d日 EEE", Locale.CHINA).format(now));
    }

    @Override
    protected void onStop() {
        unregisterReceiver(clockReceiver);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packageReceiver);
        generation++;
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (currentPackage != null) showApps();
    }

    @Override
    public void onBackPressed() {
        if (currentPackage != null) {
            showApps();
        } else {
            finish();
        }
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU && currentPackage == null) {
            showMenu();
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    private void showAppMenu(Entry app) {
        new AlertDialog.Builder(this, AlertDialog.THEME_HOLO_DARK)
                .setTitle(app.title)
                .setItems(new String[]{getString(R.string.uninstall), getString(android.R.string.cancel)},
                        (dialog, choice) -> {
                            if (choice != 0) return;
                            if (!PackageActivity.removable(this, app.app)) {
                                Toast.makeText(this, R.string.protected_app, Toast.LENGTH_SHORT).show();
                                return;
                            }
                            Intent intent = new Intent(Intent.ACTION_UNINSTALL_PACKAGE,
                                    Uri.fromParts("package", app.app.packageName, null));
                            if (Build.VERSION.SDK_INT < 21) intent.setClass(this, PackageActivity.class);
                            try {
                                startActivity(intent);
                            } catch (ActivityNotFoundException | SecurityException failed) {
                                Toast.makeText(this, R.string.unavailable, Toast.LENGTH_SHORT).show();
                            }
                        })
                .show();
    }

    private void showMenu() {
        PopupMenu popup = new PopupMenu(this, more);
        Menu menu = popup.getMenu();
        menu.add(0, R.id.system_apps, 0, R.string.show_system)
                .setCheckable(true).setChecked(prefs.getBoolean(SYSTEM, true));
        menu.add(0, R.id.activities, 1, R.string.show_activities)
                .setCheckable(true).setChecked(prefs.getBoolean(ACTIVITIES, false));
        popup.setOnMenuItemClickListener(item -> {
            String key = item.getItemId() == R.id.system_apps ? SYSTEM : ACTIVITIES;
            prefs.edit().putBoolean(key, !item.isChecked()).apply();
            reload();
            return true;
        });
        popup.show();
    }

    private void reload() {
        int request = ++generation;
        boolean system = prefs.getBoolean(SYSTEM, true);
        boolean browse = prefs.getBoolean(ACTIVITIES, false);
        String pkg = currentPackage;
        worker.execute(() -> {
            List<Entry> updated = catalog.apps(system, browse);
            List<Entry> details = pkg == null ? null : catalog.activities(pkg);
            runOnUiThread(() -> {
                if (request != generation) return;
                if (pkg == null) appPosition = Math.max(0, list.getSelectedItemPosition());
                String selected = appPosition < apps.size() ? apps.get(appPosition).app.packageName : null;
                apps = updated;
                for (int i = 0; i < apps.size(); i++) {
                    if (apps.get(i).app.packageName.equals(selected)) {
                        appPosition = i;
                        break;
                    }
                }
                if (details != null && !details.isEmpty()) {
                    display(details, list.getSelectedItemPosition());
                } else {
                    showApps();
                }
            });
        });
    }

    private void showApps() {
        generation++;
        currentPackage = null;
        display(apps, appPosition);
    }

    private void display(List<Entry> rows, int position) {
        boolean detail = currentPackage != null;
        findViewById(R.id.toolbar).setVisibility(detail ? View.GONE : View.VISIBLE);
        back.setVisibility(detail ? View.VISIBLE : View.GONE);
        list.setNextFocusUpId(detail ? R.id.back : R.id.more);
        adapter.rows = rows;
        adapter.notifyDataSetChanged();
        list.setEmptyView(findViewById(R.id.empty));
        if (rows.isEmpty()) {
            more.requestFocus();
        } else {
            list.requestFocus();
            list.setSelection(Math.max(0, Math.min(position, rows.size() - 1)));
        }
    }

    private void select(int position) {
        if (position < 0 || position >= adapter.getCount()) return;
        Entry row = adapter.getItem(position);
        if (row.activity == null) {
            int request = ++generation;
            worker.execute(() -> {
                List<Entry> details = catalog.activities(row.app.packageName);
                runOnUiThread(() -> {
                    if (request != generation) return;
                    if (details.isEmpty()) {
                        reload();
                        return;
                    }
                    appPosition = position;
                    currentPackage = row.app.packageName;
                    back.setText(getString(R.string.back_title, row.title));
                    display(details, 0);
                });
            });
            return;
        }
        if (!row.activity.exported) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent intent = currentPackage == null
                ? Intent.makeMainActivity(row.component())
                : new Intent(Intent.ACTION_MAIN).setComponent(row.component());
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(intent);
        } catch (SecurityException denied) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_SHORT).show();
        } catch (ActivityNotFoundException missing) {
            Toast.makeText(this, R.string.unavailable, Toast.LENGTH_SHORT).show();
            reload();
        }
    }

    private final class Rows extends BaseAdapter {
        List<Entry> rows = Collections.emptyList();

        @Override public int getCount() { return rows.size(); }
        @Override public Entry getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return currentPackage == null ? 0 : 1; }

        @Override
        public View getView(int position, View view, ViewGroup parent) {
            boolean detail = currentPackage != null;
            if (view == null) {
                int layout = detail ? R.layout.activity_row : R.layout.app_row;
                view = getLayoutInflater().inflate(layout, parent, false);
            }
            Entry row = getItem(position);
            TextView title = view.findViewById(R.id.title);
            title.setText(row.title);
            if (detail) {
                TextView path = view.findViewById(R.id.path);
                path.setText(row.activity.name);
                float textAlpha = row.activity.exported && row.activity.enabled ? 1f : 0.55f;
                title.setAlpha(textAlpha);
                path.setAlpha(textAlpha);
            } else {
                ImageView icon = view.findViewById(R.id.icon);
                icon.setImageDrawable(row.app.loadIcon(getPackageManager()));
                TextView count = view.findViewById(R.id.activity_count);
                count.setVisibility(row.activityCount > 0 ? View.VISIBLE : View.GONE);
                if (row.activityCount > 0) {
                    count.setText(getString(R.string.activity_count, row.activityCount));
                }
            }
            return view;
        }
    }
}
