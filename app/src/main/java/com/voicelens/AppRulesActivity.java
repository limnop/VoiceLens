package com.voicelens;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class AppRulesActivity extends Activity {
    private record InstalledApp(String name, String packageName) {}

    private final List<InstalledApp> apps = new ArrayList<>();
    private AppRules rules;
    private EditText search;
    private TextView empty;
    private Button permission;
    private ArrayAdapter<InstalledApp> rows;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        rules = new AppRules(this);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = BubbleSettings.dp(this, 16);
        content.setPadding(padding, padding, padding, padding);
        if (Build.VERSION.SDK_INT >= 30) {
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(padding + safe.left, padding + safe.top,
                        padding + safe.right, padding + safe.bottom);
                return insets;
            });
        } else {
            content.setFitsSystemWindows(true);
        }

        Button back = new Button(this);
        back.setText("返回设置");
        back.setOnClickListener(view -> finish());
        content.addView(back);
        TextView heading = new TextView(this);
        heading.setText("按应用设置朗读");
        heading.setTextSize(24);
        heading.setAccessibilityHeading(true);
        content.addView(heading);
        TextView explanation = new TextView(this);
        explanation.setText("未设置的应用默认双击。配置规则后，如无法识别前台应用，悬浮球会暂停触发朗读。");
        content.addView(explanation);
        permission = new Button(this);
        permission.setOnClickListener(view -> startActivity(
                new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        content.addView(permission);

        search = new EditText(this);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setHint("搜索应用名称或包名");
        content.addView(search);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                filterApps();
            }
            @Override public void afterTextChanged(Editable text) {}
        });

        ListView list = new ListView(this);
        rows = new ArrayAdapter<>(this, android.R.layout.simple_list_item_2,
                android.R.id.text1, new ArrayList<>()) {
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                View row = super.getView(position, recycled, parent);
                InstalledApp app = getItem(position);
                ((TextView) row.findViewById(android.R.id.text1)).setText(app.name());
                ((TextView) row.findViewById(android.R.id.text2)).setText(
                        app.packageName() + " · " + rules.mode(app.packageName()).label);
                return row;
            }
        };
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, position, id) -> chooseMode(rows.getItem(position)));
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        empty = new TextView(this);
        empty.setText("没有匹配的应用");
        content.addView(empty);
        list.setEmptyView(empty);
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        setContentView(content);
    }

    @Override protected void onResume() {
        super.onResume();
        permission.setText(ForegroundAppService.isConnected() ? "管理前台应用识别" : "启用前台应用识别");
        loadApps();
        filterApps();
    }

    private void loadApps() {
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String, InstalledApp> byPackage = new HashMap<>();
        for (ResolveInfo entry : getPackageManager().queryIntentActivities(launcher, 0)) {
            String packageName = entry.activityInfo.packageName;
            CharSequence label = entry.activityInfo.applicationInfo.loadLabel(getPackageManager());
            byPackage.putIfAbsent(packageName, new InstalledApp(label.toString(), packageName));
        }
        // Keep saved rules editable even when an app has no launcher entry or has been removed.
        for (String packageName : rules.preferences().getAll().keySet()) {
            byPackage.putIfAbsent(packageName, new InstalledApp(packageName, packageName));
        }
        apps.clear();
        apps.addAll(byPackage.values());
        Collator labels = Collator.getInstance();
        apps.sort((left, right) -> {
            int order = labels.compare(left.name(), right.name());
            return order == 0 ? left.packageName().compareTo(right.packageName()) : order;
        });
    }

    private void filterApps() {
        String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        rows.setNotifyOnChange(false);
        rows.clear();
        for (InstalledApp app : apps) {
            if (app.name().toLowerCase(Locale.ROOT).contains(query)
                    || app.packageName().toLowerCase(Locale.ROOT).contains(query)) {
                rows.add(app);
            }
        }
        rows.notifyDataSetChanged();
    }

    private void chooseMode(InstalledApp app) {
        AppRules.Mode[] modes = AppRules.Mode.values();
        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) labels[i] = modes[i].label;

        new AlertDialog.Builder(this)
                .setTitle(app.name())
                .setSingleChoiceItems(labels, rules.mode(app.packageName()).ordinal(), (dialog, index) -> {
                    rules.setMode(app.packageName(), modes[index]);
                    loadApps();
                    filterApps();
                    dialog.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
