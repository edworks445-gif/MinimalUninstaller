package com.minimal.uninstaller;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Minimal batch uninstaller.
 * Tick several apps, tap the button, and the uninstall prompt for each one
 * opens automatically, one after another. Android requires one "OK" tap per app.
 */
public class MainActivity extends Activity {

    private static final int REQ_UNINSTALL = 42;

    static class AppItem {
        String label;
        String pkg;
        Drawable icon;
    }

    private final List<AppItem> allApps = new ArrayList<>();
    private final List<AppItem> shown = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();

    // Queue state for the auto-advance loop
    private final List<String> queue = new ArrayList<>();
    private int queueIndex = 0;
    private int removedCount = 0;
    private boolean running = false;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private TextView title;
    private EditText search;
    private Button selectAllBtn;
    private Button goBtn;
    private AppAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (android.os.Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        setContentView(buildUi());
        loadApps();
    }

    // ---------- UI ----------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));

        // Header row: title + select all
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        title = new TextView(this);
        title.setTextColor(Color.BLACK);
        title.setTextSize(22);
        title.setText("Uninstaller");
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        selectAllBtn = flatButton("All");
        selectAllBtn.setOnClickListener(v -> toggleSelectAll());
        header.addView(selectAllBtn);
        root.addView(header);

        // Search box
        search = new EditText(this);
        search.setHint("Search apps");
        search.setHintTextColor(Color.GRAY);
        search.setTextColor(Color.BLACK);
        search.setSingleLine(true);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(); }
            public void afterTextChanged(Editable s) {}
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.topMargin = dp(8);
        root.addView(search, sp);

        // App list
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setBackgroundColor(Color.WHITE);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, pos, id) -> {
            if (running) return;
            AppItem it = shown.get(pos);
            if (selected.contains(it.pkg)) selected.remove(it.pkg); else selected.add(it.pkg);
            adapter.notifyDataSetChanged();
            updateButtons();
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Big action button
        goBtn = new Button(this);
        goBtn.setAllCaps(false);
        goBtn.setTextSize(18);
        goBtn.setTextColor(Color.WHITE);
        goBtn.setBackgroundColor(Color.BLACK);
        goBtn.setOnClickListener(v -> {
            if (running) stopQueue(); else startQueue();
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        gp.topMargin = dp(8);
        root.addView(goBtn, gp);

        updateButtons();
        return root;
    }

    private Button flatButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.BLACK);
        b.setBackgroundColor(Color.TRANSPARENT);
        return b;
    }

    private void updateButtons() {
        if (running) {
            goBtn.setText("Stop  (" + (queueIndex + 1) + " of " + queue.size() + ")");
            goBtn.setEnabled(true);
        } else if (selected.isEmpty()) {
            goBtn.setText("Tick apps to uninstall");
            goBtn.setEnabled(false);
        } else {
            goBtn.setText("Uninstall " + selected.size() + " app" + (selected.size() == 1 ? "" : "s"));
            goBtn.setEnabled(true);
        }
        goBtn.setAlpha(goBtn.isEnabled() ? 1f : 0.4f);
        boolean allShownSelected = !shown.isEmpty();
        for (AppItem a : shown) if (!selected.contains(a.pkg)) { allShownSelected = false; break; }
        selectAllBtn.setText(allShownSelected ? "None" : "All");
        title.setText("Uninstaller  ·  " + allApps.size());
    }

    private void toggleSelectAll() {
        if (running) return;
        boolean allShownSelected = !shown.isEmpty();
        for (AppItem a : shown) if (!selected.contains(a.pkg)) { allShownSelected = false; break; }
        for (AppItem a : shown) {
            if (allShownSelected) selected.remove(a.pkg); else selected.add(a.pkg);
        }
        adapter.notifyDataSetChanged();
        updateButtons();
    }

    // ---------- Data ----------

    private void loadApps() {
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> infos = pm.getInstalledApplications(0);
            final List<AppItem> result = new ArrayList<>();
            for (ApplicationInfo ai : infos) {
                boolean system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean updatedSystem = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                if (system && !updatedSystem) continue;          // skip built-in apps
                if (ai.packageName.equals(getPackageName())) continue; // skip ourselves
                AppItem it = new AppItem();
                it.pkg = ai.packageName;
                it.label = String.valueOf(pm.getApplicationLabel(ai));
                try { it.icon = pm.getApplicationIcon(ai); } catch (Exception ignored) {}
                result.add(it);
            }
            Collections.sort(result, new Comparator<AppItem>() {
                public int compare(AppItem a, AppItem b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
            handler.post(() -> {
                allApps.clear();
                allApps.addAll(result);
                // drop selections for apps that are gone
                Set<String> still = new LinkedHashSet<>();
                for (AppItem a : allApps) if (selected.contains(a.pkg)) still.add(a.pkg);
                selected.clear();
                selected.addAll(still);
                applyFilter();
            });
        }).start();
    }

    private void applyFilter() {
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (AppItem a : allApps) {
            if (q.isEmpty() || a.label.toLowerCase(Locale.ROOT).contains(q)
                    || a.pkg.toLowerCase(Locale.ROOT).contains(q)) {
                shown.add(a);
            }
        }
        adapter.notifyDataSetChanged();
        updateButtons();
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // ---------- Auto-advance uninstall loop ----------

    private void startQueue() {
        if (selected.isEmpty()) return;
        queue.clear();
        queue.addAll(selected);
        queueIndex = 0;
        removedCount = 0;
        running = true;
        updateButtons();
        launchCurrent();
    }

    private void stopQueue() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        finishQueue();
    }

    private void launchCurrent() {
        if (!running) return;
        // skip anything already gone
        while (queueIndex < queue.size() && !isInstalled(queue.get(queueIndex))) {
            queueIndex++;
        }
        if (queueIndex >= queue.size()) {
            finishQueue();
            return;
        }
        updateButtons();
        String pkg = queue.get(queueIndex);
        @SuppressWarnings("deprecation")
        Intent i = new Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:" + pkg));
        i.putExtra(Intent.EXTRA_RETURN_RESULT, true);
        try {
            startActivityForResult(i, REQ_UNINSTALL);
        } catch (Exception e) {
            // fallback for odd devices
            try {
                startActivityForResult(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)), REQ_UNINSTALL);
            } catch (Exception e2) {
                queueIndex++;
                handler.postDelayed(this::launchCurrent, 250);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_UNINSTALL || !running) return;
        String pkg = queue.get(queueIndex);
        if (!isInstalled(pkg)) {
            removedCount++;
            selected.remove(pkg);
        }
        queueIndex++;
        // short pause so the next prompt opens cleanly
        handler.postDelayed(this::launchCurrent, 350);
    }

    private void finishQueue() {
        int total = queue.size();
        running = false;
        // recount actual removals
        removedCount = 0;
        for (String p : queue) {
            if (!isInstalled(p)) { removedCount++; selected.remove(p); }
        }
        Toast.makeText(this, "Removed " + removedCount + " of " + total, Toast.LENGTH_LONG).show();
        queue.clear();
        queueIndex = 0;
        updateButtons();
        loadApps();
    }

    // ---------- List adapter ----------

    private class AppAdapter extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Object getItem(int p) { return shown.get(p); }
        public long getItemId(int p) { return p; }

        public View getView(int pos, View convert, ViewGroup parent) {
            LinearLayout row;
            ImageView icon;
            TextView label;
            CheckBox box;
            if (convert == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(10), 0, dp(10));

                icon = new ImageView(MainActivity.this);
                row.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(36)));

                label = new TextView(MainActivity.this);
                label.setTextColor(Color.BLACK);
                label.setTextSize(17);
                label.setSingleLine(true);
                label.setPadding(dp(14), 0, dp(8), 0);
                row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                box = new CheckBox(MainActivity.this);
                box.setClickable(false);
                box.setFocusable(false);
                row.addView(box);

                row.setTag(new View[]{icon, label, box});
            } else {
                row = (LinearLayout) convert;
                View[] v = (View[]) row.getTag();
                icon = (ImageView) v[0];
                label = (TextView) v[1];
                box = (CheckBox) v[2];
            }
            AppItem it = shown.get(pos);
            icon.setImageDrawable(it.icon);
            label.setText(it.label);
            box.setChecked(selected.contains(it.pkg));
            return row;
        }
    }
}
