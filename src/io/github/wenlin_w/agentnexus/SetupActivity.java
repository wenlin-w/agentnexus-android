package io.github.wenlin_w.agentnexus;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** First start (or 更换服务器): asks for the AgentNexus server address. */
public class SetupActivity extends Activity {
    private EditText input;
    private TextView status;
    private Button go;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        CrashLog.install(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(28);
        box.setPadding(pad, pad, pad, pad);
        box.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("AgentNexus");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTextColor(0xff1d1d27);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        box.addView(title);

        TextView hint = new TextView(this);
        hint.setText("输入你的 AgentNexus 主服务地址，例如 nexus.example.com。之后用登录令牌登录即可。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hint.setTextColor(0xff6b6b7b);
        hint.setPadding(0, dp(8), 0, dp(20));
        box.addView(hint);

        input = new EditText(this);
        input.setHint("https://nexus.example.com");
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setText(Nexus.server(this));
        input.setOnEditorActionListener((v, id, ev) -> { connect(); return true; });
        box.addView(input, new LinearLayout.LayoutParams(-1, -2));

        status = new TextView(this);
        status.setTextColor(0xffc0392b);
        status.setPadding(0, dp(8), 0, dp(8));
        box.addView(status);

        go = new Button(this);
        go.setText("连接");
        go.setTextColor(Color.WHITE);
        go.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xff5b5bd6);
        bg.setCornerRadius(dp(10));
        go.setBackground(bg);
        go.setOnClickListener(v -> connect());
        box.addView(go, new LinearLayout.LayoutParams(-1, dp(48)));
        Insets.wrap(this, box);
    }

    private void connect() {
        final String origin = Nexus.normalize(input.getText().toString());
        if (origin.isEmpty()) { status.setText("地址格式不对"); return; }
        go.setEnabled(false);
        status.setTextColor(0xff6b6b7b);
        status.setText("正在检查 " + origin + " …");
        new Thread(() -> {
            String err = probe(origin);
            runOnUiThread(() -> {
                go.setEnabled(true);
                if (err != null) {
                    status.setTextColor(0xffc0392b);
                    status.setText(err);
                    return;
                }
                boolean changed = !origin.equals(Nexus.server(this));
                Nexus.setServer(this, origin);
                startActivity(new Intent(this, MainActivity.class).putExtra("reload", changed)
                        .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                NotifyService.kick(this);
                finish();
            });
        }, "nexus-probe").start();
    }

    /** null if origin looks like an AgentNexus server (GET /v1/me answers 200 or 401). */
    private String probe(String origin) {
        try {
            java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(origin + "/v1/me").openConnection();
            h.setConnectTimeout(10000);
            h.setReadTimeout(10000);
            h.setRequestProperty("User-Agent", Nexus.userAgent());
            int code = h.getResponseCode();
            h.disconnect();
            return code == 200 || code == 401 ? null : "这个地址不像 AgentNexus（HTTP " + code + "）";
        } catch (Exception e) {
            return "连不上：" + e.getMessage();
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
