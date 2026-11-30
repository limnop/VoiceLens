package com.voicelens;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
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
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class AppRulesActivity extends Activity {
    private static final String[] GESTURES = {"单击", "双击", "三击"};

    private record InstalledApp(String name, String packageName) {}

    private final List<InstalledApp> apps = new ArrayList<>();
    private AppRules rules;
    private EditText search;
    private TextView empty;
    private Button permission;
    private ShizukuBridge shizuku;
    private final Runnable shizukuChanged = this::refreshPermission;
    private ArrayAdapter<InstalledApp> rows;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        rules = new AppRules(this);
        shizuku = ShizukuBridge.get(this);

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
        heading.setText("应用操作集");
        heading.setTextSize(24);
        heading.setAccessibilityHeading(true);
        content.addView(heading);
        TextView explanation = new TextView(this);
        explanation.setText("为每个应用分别设置悬浮球的单击、双击和三击。未设置时，双击朗读剪贴板。");
        content.addView(explanation);
        permission = new Button(this);
        permission.setAllCaps(false);
        permission.setOnClickListener(view -> shizuku.connect(this));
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
                TextView details = row.findViewById(android.R.id.text2);
                details.setSingleLine(false);
                details.setMaxLines(4);
                details.setText(summary(app.packageName()));
                return row;
            }
        };
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, position, id) -> editOperations(rows.getItem(position)));
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        empty = new TextView(this);
        empty.setText("没有匹配的应用");
        content.addView(empty);
        list.setEmptyView(empty);
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        setContentView(content);
    }

    @Override protected void onStart() {
        super.onStart();
        shizuku.addListener(shizukuChanged);
    }

    @Override protected void onStop() {
        shizuku.removeListener(shizukuChanged);
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        shizuku.refresh();
        loadApps();
        filterApps();
    }

    private void refreshPermission() {
        ShizukuBridge.State state = shizuku.state();
        permission.setText(switch (state) {
            case STOPPED -> "打开 Shizuku";
            case UPDATE_REQUIRED -> "更新 Shizuku";
            case NEED_PERMISSION -> "授权 Shizuku";
            case CONNECTING -> "连接 Shizuku";
            case READY -> "前台识别已连接 Shizuku";
        });
        permission.setEnabled(state != ShizukuBridge.State.READY);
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
        for (String packageName : rules.configuredPackages()) {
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

    private String summary(String packageName) {
        AppRules.Operations operations = rules.operations(packageName);
        StringBuilder summary = new StringBuilder(packageName);
        for (int i = 0; i < GESTURES.length; i++) {
            AppRules.Action action = operations.action(i + 1);
            if (action != AppRules.Action.NONE) {
                summary.append('\n').append(GESTURES[i]).append(" · ").append(action.label);
            }
        }
        if (operations.equals(AppRules.Operations.DISABLED)) summary.append("\n无绑定操作");
        return summary.toString();
    }

    private void editOperations(InstalledApp app) {
        AppRules.Operations saved = rules.operations(app.packageName());
        boolean chat = ConversationSource.supports(app.packageName());
        List<AppRules.Action> actions = new ArrayList<>();
        for (AppRules.Action action : AppRules.Action.values()) {
            if (chat || action == AppRules.Action.NONE || action == AppRules.Action.CLIPBOARD
                    || action == AppRules.Action.STOP) actions.add(action);
        }
        List<String> labels = new ArrayList<>();
        for (AppRules.Action action : actions) labels.add(action.label);
        ArrayAdapter<String> choices = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = BubbleSettings.dp(this, 24);
        form.setPadding(padding, BubbleSettings.dp(this, 8), padding, 0);
        Spinner[] inputs = new Spinner[GESTURES.length];
        for (int i = 0; i < GESTURES.length; i++) {
            TextView label = new TextView(this);
            label.setText(GESTURES[i]);
            Spinner input = new Spinner(this, Spinner.MODE_DROPDOWN);
            input.setId(View.generateViewId());
            label.setLabelFor(input.getId());
            input.setAdapter(choices);
            input.setSelection(Math.max(0, actions.indexOf(saved.action(i + 1))));
            input.setMinimumHeight(BubbleSettings.dp(this, 48));
            form.addView(label);
            form.addView(input, new LinearLayout.LayoutParams(-1, -2));
            inputs[i] = input;
        }
        if (chat) {
            Button preset = new Button(this);
            preset.setAllCaps(false);
            preset.setText("套用 ChatGPT 方案");
            preset.setOnClickListener(view -> {
                for (int i = 0; i < inputs.length; i++) {
                    inputs[i].setSelection(actions.indexOf(AppRules.Operations.CHATGPT.action(i + 1)));
                }
            });
            form.addView(preset);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        new AlertDialog.Builder(this)
                .setTitle(app.name() + " · 操作集")
                .setView(scroll)
                .setNeutralButton("恢复默认", (dialog, which) -> save(app, AppRules.Operations.DEFAULT))
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> save(app, new AppRules.Operations(
                        actions.get(inputs[0].getSelectedItemPosition()),
                        actions.get(inputs[1].getSelectedItemPosition()),
                        actions.get(inputs[2].getSelectedItemPosition()))))
                .show();
    }

    private void save(InstalledApp app, AppRules.Operations operations) {
        rules.setOperations(app.packageName(), operations);
        loadApps();
        filterApps();
    }
}
