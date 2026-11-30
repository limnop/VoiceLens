package com.voicelens;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class BalancePanel {
    private static final long MAX_AGE_MS = TimeUnit.MINUTES.toMillis(15);
    private static final long REFRESH_MS = TimeUnit.MINUTES.toMillis(14);
    private static final long RETRY_MS = TimeUnit.MINUTES.toMillis(1);
    private static final String SITE = "site";
    private static final DeviceSecrets CREDENTIAL = new DeviceSecrets(
            "VoiceLens.BalanceAccessKey", "encrypted_access_key", "iv");

    private record Snapshot(CloudBalanceApi.CashBalance balance, long fetchedAt, long elapsedAt) {}

    private final Activity activity;
    private final SharedPreferences preferences;
    private final TextView amount;
    private final TextView status;
    private final Button refreshButton;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient client = new OkHttpClient.Builder()
            .callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .build();
    private final Runnable refreshDue = () -> refresh();
    private final Runnable expireBalance = () -> render();
    private Snapshot snapshot;
    private Call requestInFlight;
    private boolean active;
    private boolean failed;

    BalancePanel(Activity activity, LinearLayout panel) {
        this.activity = activity;
        preferences = activity.getSharedPreferences("cloud_balance", Context.MODE_PRIVATE);

        amount = new TextView(activity);
        amount.setTextSize(25);
        panel.addView(amount);
        status = new TextView(activity);
        status.setTextSize(13);
        panel.addView(status);

        LinearLayout actions = new LinearLayout(activity);
        Button configure = new Button(activity);
        configure.setText("配置余额查询");
        configure.setOnClickListener(view -> configure());
        actions.addView(configure, new LinearLayout.LayoutParams(0, -2, 1));
        refreshButton = new Button(activity);
        refreshButton.setText("刷新");
        refreshButton.setOnClickListener(view -> refresh());
        actions.addView(refreshButton, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(actions);
        render();
    }

    void start() {
        active = true;
        render();
        if (!CREDENTIAL.isSaved(preferences)) return;
        scheduleExpiry();
        if (snapshot == null || ageMs() >= REFRESH_MS) {
            refresh();
        } else {
            schedule(REFRESH_MS - ageMs());
        }
    }

    void stop() {
        active = false;
        main.removeCallbacks(refreshDue);
        main.removeCallbacks(expireBalance);
        cancelRequest();
    }

    private void cancelRequest() {
        if (requestInFlight == null) return;
        Call current = requestInFlight;
        requestInFlight = null;
        current.cancel();
    }

    private long ageMs() {
        return SystemClock.elapsedRealtime() - snapshot.elapsedAt();
    }

    private void refresh() {
        if (!active || requestInFlight != null || !CREDENTIAL.isSaved(preferences)) return;
        main.removeCallbacks(refreshDue);
        try {
            JSONObject credentials = new JSONObject(CREDENTIAL.read(preferences));
            Request request = CloudBalanceApi.request(site(), credentials.getString("id"),
                    credentials.getString("secret"), Instant.now(), UUID.randomUUID().toString());
            requestInFlight = client.newCall(request);
            failed = false;
            render();
            requestInFlight.enqueue(new Callback() {
                @Override public void onFailure(Call call, IOException error) {
                    main.post(() -> finish(call, null));
                }

                @Override public void onResponse(Call call, Response response) {
                    CloudBalanceApi.CashBalance balance = null;
                    try (response) {
                        ResponseBody body = response.body();
                        if (response.isSuccessful() && body != null) {
                            balance = CloudBalanceApi.parse(new JSONObject(body.string()));
                        }
                    } catch (IOException | JSONException | NumberFormatException ignored) {
                        // Invalid or unavailable responses never replace the last verified balance.
                    }
                    CloudBalanceApi.CashBalance result = balance;
                    main.post(() -> finish(call, result));
                }
            });
        } catch (GeneralSecurityException | IOException | JSONException | RuntimeException error) {
            cancelRequest();
            failed = true;
            render();
            schedule(RETRY_MS);
        }
    }

    private void finish(Call completed, CloudBalanceApi.CashBalance balance) {
        if (requestInFlight != completed) return;
        requestInFlight = null;
        failed = balance == null;
        if (balance != null) {
            snapshot = new Snapshot(balance, System.currentTimeMillis(), SystemClock.elapsedRealtime());
        }
        render();
        schedule(failed ? RETRY_MS : REFRESH_MS);
    }

    private void schedule(long nextRefresh) {
        main.removeCallbacks(refreshDue);
        if (!active) return;
        main.postDelayed(refreshDue, nextRefresh);
        scheduleExpiry();
    }

    private void scheduleExpiry() {
        main.removeCallbacks(expireBalance);
        if (snapshot != null && ageMs() < MAX_AGE_MS) {
            main.postDelayed(expireBalance, MAX_AGE_MS - ageMs());
        }
    }

    private void render() {
        boolean configured = CREDENTIAL.isSaved(preferences);
        boolean fresh = snapshot != null && ageMs() < MAX_AGE_MS;
        refreshButton.setEnabled(configured && requestInFlight == null);
        if (fresh) {
            amount.setText(snapshot.balance().amount().toPlainString() + " " + snapshot.balance().currency());
            String time = DateFormat.getTimeFormat(activity).format(new Date(snapshot.fetchedAt()));
            status.setText((failed ? "刷新失败 · " : "") + "查询于 " + time);
        } else {
            amount.setText("—");
            if (!configured) {
                status.setText("配置只读 RAM AccessKey 后查询阿里云账户现金余额。");
            } else if (failed) {
                status.setText("查询失败，请检查余额权限、账号站点和网络。");
            } else if (snapshot != null) {
                status.setText("上一笔余额已超过 15 分钟，正在更新。");
            } else {
                status.setText("正在查询阿里云余额…");
            }
        }
    }

    private CloudBalanceApi.Site site() {
        return CloudBalanceApi.Site.valueOf(preferences.getString(SITE, CloudBalanceApi.Site.CHINA.name()));
    }

    private void configure() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = BubbleSettings.dp(activity, 24);
        body.setPadding(padding, 0, padding, 0);

        Spinner selector = new Spinner(activity);
        CloudBalanceApi.Site[] sites = CloudBalanceApi.Site.values();
        String[] labels = {sites[0].label, sites[1].label};
        ArrayAdapter<String> choices = new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, labels);
        selector.setAdapter(choices);
        selector.setSelection(site().ordinal());
        body.addView(selector);

        EditText id = credentialField("RAM AccessKey ID");
        EditText secret = credentialField("RAM AccessKey Secret");
        body.addView(id);
        body.addView(secret);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle("配置余额查询")
                .setView(body)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null);
        if (CREDENTIAL.isSaved(preferences)) {
            builder.setNeutralButton("移除凭证", (dialog, which) -> {
                SharedPreferences.Editor editor = preferences.edit();
                CREDENTIAL.clear(editor);
                editor.remove(SITE).apply();
                credentialsChanged();
            });
        }
        AlertDialog dialog = builder.create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String keyId = id.getText().toString().trim();
                    String keySecret = secret.getText().toString().trim();
                    if (!keyId.matches("[A-Za-z0-9]{8,128}")) {
                        id.setError("请输入 RAM AccessKey ID");
                        return;
                    }
                    if (keySecret.isEmpty()) {
                        secret.setError("请输入 RAM AccessKey Secret");
                        return;
                    }
                    try {
                        SharedPreferences.Editor editor = preferences.edit()
                                .putString(SITE, sites[selector.getSelectedItemPosition()].name());
                        CREDENTIAL.save(editor, new JSONObject().put("id", keyId)
                                .put("secret", keySecret).toString());
                        editor.apply();
                    } catch (GeneralSecurityException | IOException | JSONException | RuntimeException error) {
                        secret.setError("无法加密保存凭证");
                        return;
                    }
                    id.getText().clear();
                    secret.getText().clear();
                    dialog.dismiss();
                    credentialsChanged();
                }));
        dialog.show();
    }

    private EditText credentialField(String hint) {
        EditText field = new EditText(activity);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setSaveEnabled(false);
        return field;
    }

    private void credentialsChanged() {
        main.removeCallbacks(refreshDue);
        main.removeCallbacks(expireBalance);
        cancelRequest();
        snapshot = null;
        failed = false;
        render();
        refresh();
    }
}
