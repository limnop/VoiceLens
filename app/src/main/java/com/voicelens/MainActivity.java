package com.voicelens;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Locale;

import static com.voicelens.BubbleSettings.*;

public final class MainActivity extends Activity {
    private static final int OVERLAY_PERMISSION = 10;
    private static final int INK = 0xFFE8F0EE;
    private static final int MUTED = 0xFFABC0BB;
    private static final int ACCENT = 0xFFA2DEC9;
    private static final int PANEL = 0xFF202B2E;
    private SharedPreferences settings;
    private View preview;
    private Button colorPicker;
    private QwenSettings qwenSettings;
    private Button qwenButton;
    private BalancePanel balancePanel;
    private RuntimePanel runtimePanel;
    private SeekBar positionX;
    private SeekBar positionY;
    private final SharedPreferences.OnSharedPreferenceChangeListener positionChanged = (prefs, key) -> {
        if (X.equals(key) || Y.equals(key)) refreshPosition();
    };

    private static final String[] VOICE_NAMES = {
            "Cherry", "Serena", "Ethan", "Chelsie", "Momo", "Vivian", "Moon", "Kai",
            "Nofish", "Bella", "Jennifer", "Ryan", "Katerina", "Aiden"
    };
    private static final String[] VOICE_LABELS = {
            "芊悦 · Cherry", "苏瑶 · Serena", "晨煦 · Ethan", "千雪 · Chelsie", "茉兔 · Momo",
            "十三 · Vivian", "月白 · Moon", "凯 · Kai", "不吃鱼 · Nofish", "萌宝 · Bella",
            "詹妮弗 · Jennifer", "甜茶 · Ryan", "卡捷琳娜 · Katerina", "艾登 · Aiden"
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        settings = preferences(this);
        qwenSettings = new QwenSettings(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        } else {
            scroll.setFitsSystemWindows(true);
        }

        LinearLayout content = column();
        content.setPadding(dp(24), dp(24), dp(24), dp(30));
        scroll.addView(content);
        setContentView(scroll);

        TextView title = text("VoiceLens", 34, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        content.addView(title);
        TextView instructions = text("连接 Shizuku 后，在 ChatGPT 中点击悬浮球，即可朗读或监听回复。", 15, MUTED);
        addWithGap(content, instructions, 6);

        LinearLayout actions = new LinearLayout(this);
        Button start = button("开启悬浮球", true);
        start.setOnClickListener(view -> enableBubble());
        Button stop = button("关闭", false);
        stop.setOnClickListener(view -> {
            stopService(new Intent(this, BubbleService.class));
            Toast.makeText(this, "悬浮球已关闭", Toast.LENGTH_SHORT).show();
        });
        actions.addView(start, new LinearLayout.LayoutParams(0, dp(48), 2));
        LinearLayout.LayoutParams stopParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        stopParams.leftMargin = dp(10);
        actions.addView(stop, stopParams);
        addWithGap(content, actions, 20);

        LinearLayout qwen = panel(content, "Qwen 朗读");
        addWithGap(qwen, text("朗读的 ChatGPT 回复会发送到阿里云百炼。", 13, MUTED), 6);
        qwenButton = button("", false);
        refreshQwenButton();
        qwenButton.setOnClickListener(view -> configureQwen());
        addWithGap(qwen, qwenButton, 8);
        Button voiceSettings = button("音色与语音参数", false);
        voiceSettings.setOnClickListener(view -> configureVoice());
        addWithGap(qwen, voiceSettings, 6);

        LinearLayout headphonePanel = panel(content, "耳机保护");
        SharedPreferences runtime = RuntimePreferences.get(this);
        Switch headphonesOnly = new Switch(this);
        headphonesOnly.setText("防社死模式");
        headphonesOnly.setChecked(runtime.getBoolean(RuntimePreferences.HEADPHONES_ONLY, false));
        addWithGap(headphonePanel, headphonesOnly, 6);
        headphonesOnly.setOnCheckedChangeListener((button, enabled) -> {
            runtime.edit().putBoolean(RuntimePreferences.HEADPHONES_ONLY, enabled).apply();
            if (enabled && Build.VERSION.SDK_INT >= 31 && checkSelfPermission(
                    Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 42);
            }
        });
        addWithGap(headphonePanel, text("开启后仅通过已识别的耳机朗读。识别传统蓝牙耳机需授权附近设备。"
                + "耳机断开时会停止朗读和监听。", 13, MUTED), 4);

        balancePanel = new BalancePanel(this, panel(content, "阿里云现金余额"));

        Button operations = button("ChatGPT 操作集", false);
        operations.setOnClickListener(view -> configureChatGptOperations());
        addWithGap(content, operations, 14);
        runtimePanel = new RuntimePanel(this, panel(content, "后台与 Shizuku"));

        LinearLayout appearance = panel(content, "悬浮球外观");
        LinearLayout previewRow = new LinearLayout(this);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);
        preview = new View(this);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout previewFrame = new LinearLayout(this);
        previewFrame.setGravity(Gravity.CENTER);
        previewFrame.setBackground(rounded(0xFF141B1E, 12));
        previewFrame.addView(preview, new LinearLayout.LayoutParams(dp(44), dp(44)));
        previewRow.addView(previewFrame, new LinearLayout.LayoutParams(dp(92), dp(92)));
        colorPicker = button("", false);
        colorPicker.setOnClickListener(view -> chooseColor());
        LinearLayout.LayoutParams colorParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        colorParams.leftMargin = dp(12);
        previewRow.addView(colorPicker, colorParams);
        addWithGap(appearance, previewRow, 12);
        refreshPreview();
        slider(appearance, "大小", SIZE, DEFAULT_SIZE, 24, 80, " dp");
        slider(appearance, "不透明度", OPACITY, DEFAULT_OPACITY, 10, 100, "%");

        LinearLayout position = panel(content, "固定位置");
        addWithGap(position, text("也可以长按悬浮球，震动后拖到想要的位置。", 13, MUTED), 6);
        positionX = slider(position, "横向", X, DEFAULT_X, 0, 100, "%");
        positionY = slider(position, "纵向", Y, DEFAULT_Y, 0, 100, "%");
    }

    @Override protected void onStart() {
        super.onStart();
        refreshPosition();
        balancePanel.start();
        runtimePanel.start();
        settings.registerOnSharedPreferenceChangeListener(positionChanged);
    }

    @Override protected void onStop() {
        settings.unregisterOnSharedPreferenceChangeListener(positionChanged);
        balancePanel.stop();
        runtimePanel.stop();
        super.onStop();
    }

    private void refreshPosition() {
        positionX.setProgress(settings.getInt(X, DEFAULT_X));
        positionY.setProgress(settings.getInt(Y, DEFAULT_Y));
    }

    private void configureChatGptOperations() {
        ChatGptOperations operations = new ChatGptOperations(this);
        ChatGptOperations.Bindings current = operations.bindings();
        ChatGptOperations.Action[] actions = ChatGptOperations.Action.values();
        String[] labels = Arrays.stream(actions).map(action -> action.label).toArray(String[]::new);
        ArrayAdapter<String> choices = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);

        LinearLayout form = column();
        form.setPadding(dp(24), dp(8), dp(24), 0);
        String[] gestures = {"单击", "双击", "三击"};
        Spinner[] inputs = new Spinner[gestures.length];
        for (int i = 0; i < gestures.length; i++) {
            TextView label = text(gestures[i], 14, MUTED);
            Spinner input = new Spinner(this, Spinner.MODE_DROPDOWN);
            input.setId(View.generateViewId());
            label.setLabelFor(input.getId());
            input.setAdapter(choices);
            input.setSelection(current.action(i + 1).ordinal());
            input.setMinimumHeight(dp(48));
            addWithGap(form, label, 8);
            form.addView(input, new LinearLayout.LayoutParams(-1, -2));
            inputs[i] = input;
        }

        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        new AlertDialog.Builder(this)
                .setTitle("ChatGPT 操作集")
                .setView(scroll)
                .setNeutralButton("恢复默认", (dialog, which) -> operations.save(ChatGptOperations.Bindings.DEFAULT))
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> operations.save(new ChatGptOperations.Bindings(
                        actions[inputs[0].getSelectedItemPosition()],
                        actions[inputs[1].getSelectedItemPosition()],
                        actions[inputs[2].getSelectedItemPosition()])))
                .show();
    }

    private void configureVoice() {
        LinearLayout body = column();
        body.setPadding(dp(24), dp(4), dp(24), dp(8));
        addWithGap(body, text("音色", 15, INK), 0);
        Button voicePicker = button(voiceLabel(), false);
        voicePicker.setOnClickListener(view -> {
            int selected = Arrays.asList(VOICE_NAMES).indexOf(qwenSettings.voice().name());
            new AlertDialog.Builder(this).setTitle("选择音色")
                    .setSingleChoiceItems(VOICE_LABELS, selected, (dialog, which) -> {
                        qwenSettings.setVoice(VOICE_NAMES[which]);
                        voicePicker.setText(voiceLabel());
                        dialog.dismiss();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
        addWithGap(body, voicePicker, 4);
        SharedPreferences voice = qwenSettings.preferences();
        slider(body, voice, "语速", QwenSettings.RATE, QwenSettings.DEFAULT_RATE,
                QwenSettings.MIN_RATE, QwenSettings.MAX_RATE, "%");
        slider(body, voice, "音高", QwenSettings.PITCH, QwenSettings.DEFAULT_PITCH,
                QwenSettings.MIN_RATE, QwenSettings.MAX_RATE, "%");
        slider(body, voice, "音量", QwenSettings.VOLUME, QwenSettings.DEFAULT_VOLUME, 0, 100, "%");
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        new AlertDialog.Builder(this).setTitle("音色与语音参数")
                .setView(scroll)
                .setPositiveButton("完成", null)
                .show();
    }

    private String voiceLabel() {
        String name = qwenSettings.voice().name();
        int index = Arrays.asList(VOICE_NAMES).indexOf(name);
        return index >= 0 ? VOICE_LABELS[index] : name;
    }

    private void refreshQwenButton() {
        qwenButton.setText(qwenSettings.hasKey() ? "管理 API Key" : "设置 API Key");
    }

    private void configureQwen() {
        LinearLayout body = column();
        body.setPadding(dp(24), dp(4), dp(24), 0);
        body.addView(text("API Host", 14, INK));
        EditText host = new EditText(this);
        host.setSingleLine(true);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setText(qwenSettings.host());
        body.addView(host);
        addWithGap(body, text("工作空间密钥请填写百炼控制台的 API Host。", 13, MUTED), 4);
        EditText key = new EditText(this);
        key.setSingleLine(true);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        key.setSaveEnabled(false);
        key.setHint(qwenSettings.hasKey() ? "留空保留已保存的 API Key" : "输入 API Key");
        addWithGap(body, key, 12);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("Qwen 朗读设置")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null);
        if (qwenSettings.hasKey()) {
            builder.setNeutralButton("移除密钥", (dialog, which) -> {
                qwenSettings.clearKey();
                refreshQwenButton();
            });
        }
        AlertDialog dialog = builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String apiHost;
                    try {
                        apiHost = QwenSettings.normalizeHost(host.getText().toString());
                    } catch (IllegalArgumentException error) {
                        host.setError("请输入百炼 API Host，例如 dashscope.aliyuncs.com");
                        return;
                    }
                    String apiKey = key.getText().toString().trim();
                    if (!(apiKey.isEmpty() && qwenSettings.hasKey()) && !QwenSettings.isValidKey(apiKey)) {
                        key.setError("请输入有效的 API Key");
                        return;
                    }
                    try {
                        qwenSettings.save(apiHost, apiKey);
                    } catch (GeneralSecurityException | IOException | RuntimeException error) {
                        key.setError("无法加密保存 API Key");
                        return;
                    }
                    key.getText().clear();
                    refreshQwenButton();
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void enableBubble() {
        if (Settings.canDrawOverlays(this)) {
            startForegroundService(new Intent(this, BubbleService.class));
        } else {
            Intent permission = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(permission, OVERLAY_PERMISSION);
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == OVERLAY_PERMISSION && Settings.canDrawOverlays(this)) enableBubble();
    }

    private SeekBar slider(LinearLayout parent, String name, String key, int fallback,
                           int min, int max, String unit) {
        return slider(parent, settings, name, key, fallback, min, max, unit);
    }

    private SeekBar slider(LinearLayout parent, SharedPreferences preferences, String name, String key,
                           int fallback, int min, int max, String unit) {
        TextView label = text("", 15, INK);
        int current = preferences.getInt(key, fallback);
        label.setText(name + " · " + current + unit);
        addWithGap(parent, label, 12);

        SeekBar control = new SeekBar(this);
        control.setId(View.generateViewId());
        label.setLabelFor(control.getId());
        control.setMax(max - min);
        control.setProgress(current - min);
        parent.addView(control, new LinearLayout.LayoutParams(-1, dp(38)));
        control.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int value = progress + min;
                label.setText(name + " · " + value + unit);
                if (fromUser) {
                    SharedPreferences.Editor editor = preferences.edit().putInt(key, value);
                    if (X.equals(key)) editor.remove(PRECISE_X);
                    if (Y.equals(key)) editor.remove(PRECISE_Y);
                    editor.apply();
                    if (SIZE.equals(key) || OPACITY.equals(key)) refreshPreview();
                }
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        return control;
    }

    private void refreshPreview() {
        int color = settings.getInt(COLOR, DEFAULT_COLOR);
        preview.setBackground(circle(color));
        preview.setAlpha(settings.getInt(OPACITY, DEFAULT_OPACITY) / 100f);
        int size = dp(settings.getInt(SIZE, DEFAULT_SIZE));
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) preview.getLayoutParams();
        params.width = size;
        params.height = size;
        preview.setLayoutParams(params);
        colorPicker.setText("颜色 " + hex(color));
    }

    private void chooseColor() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
        input.setHint("#RRGGBB");
        input.setText(hex(settings.getInt(COLOR, DEFAULT_COLOR)));
        input.selectAll();
        LinearLayout body = column();
        body.setPadding(dp(24), 0, dp(24), 0);
        body.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("悬浮球颜色")
                .setView(body)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String value = input.getText().toString().trim();
                    if (!value.matches("#?[0-9a-fA-F]{6}")) {
                        input.setError("请输入六位十六进制颜色值");
                        return;
                    }
                    int color = Color.parseColor(value.startsWith("#") ? value : "#" + value);
                    settings.edit().putInt(COLOR, color).apply();
                    refreshPreview();
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private String hex(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
    }

    private LinearLayout panel(LinearLayout parent, String name) {
        LinearLayout panel = column();
        panel.setBackground(rounded(PANEL, 18));
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView heading = text(name, 17, ACCENT);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        panel.addView(heading);
        addWithGap(parent, panel, 14);
        return panel;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextColor(primary ? 0xFF12362D : INK);
        button.setAllCaps(false);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33000000),
                rounded(primary ? ACCENT : 0xFF344448, 12), null));
        return button;
    }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private void addWithGap(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private int dp(int value) {
        return BubbleSettings.dp(this, value);
    }
}
