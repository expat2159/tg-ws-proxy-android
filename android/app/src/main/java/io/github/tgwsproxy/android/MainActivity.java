package io.github.tgwsproxy.android;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

public final class MainActivity extends Activity {
    private static final int NOTIFICATION_PERMISSION = 1;
    private Button toggle;
    private Button openTelegram;
    private Button copyLink;
    private TextView status;
    private OtaUi ota;

    private final Runnable stateListener = this::render;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);
        ota = new OtaUi(this);
        View screen = findViewById(R.id.screen);
        ViewCompat.setOnApplyWindowInsetsListener(screen, (view, insets) -> {
            Insets padding = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom);
            return insets;
        });
        toggle = findViewById(R.id.toggle);
        openTelegram = findViewById(R.id.open_telegram);
        copyLink = findViewById(R.id.copy_link);
        status = findViewById(R.id.status);
        // Draw changing status text in its own layer on Android 8.1.
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O_MR1) {
            status.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        toggle.setOnClickListener(view -> toggleProxy());
        openTelegram.setOnClickListener(view -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, proxyLink()));
            } catch (ActivityNotFoundException exception) {
                Toast.makeText(this, R.string.telegram_missing, Toast.LENGTH_LONG).show();
            }
        });
        copyLink.setOnClickListener(view -> {
            ClipData clip = ClipData.newPlainText(getString(R.string.link_label), proxyLink().toString());
            if (Build.VERSION.SDK_INT >= 33) {
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(extras);
            }
            getSystemService(ClipboardManager.class).setPrimaryClip(clip);
            if (Build.VERSION.SDK_INT < 33) {
                Toast.makeText(this, R.string.link_copied, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        ProxyService.addStateListener(stateListener);
        render();
        ota.check();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ota.attach();
    }

    @Override
    protected void onPause() {
        ota.detach();
        super.onPause();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        ota.onActivityResult(requestCode);
    }

    @Override
    protected void onStop() {
        ProxyService.removeStateListener(stateListener);
        super.onStop();
    }

    private void toggleProxy() {
        ProxyService.State state = ProxyService.state();
        if (state == ProxyService.State.RUNNING || state == ProxyService.State.STARTING) {
            startService(ProxyService.stopIntent(this));
        } else if (state == ProxyService.State.STOPPED || state == ProxyService.State.FAILED) {
            startForegroundService(new Intent(this, ProxyService.class));
            var preferences = getPreferences(MODE_PRIVATE);
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED
                    && !preferences.getBoolean("askedForNotifications", false)) {
                preferences.edit().putBoolean("askedForNotifications", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        NOTIFICATION_PERMISSION);
            }
        }
    }

    private Uri proxyLink() {
        return new Uri.Builder().scheme("tg").authority("proxy")
                .appendQueryParameter("server", ProxyService.ADDRESS)
                .appendQueryParameter("port", Integer.toString(ProxyService.PORT))
                .appendQueryParameter("secret", "dd" + ProxyService.secret(this))
                .build();
    }

    private void render() {
        ProxyService.State state = ProxyService.state();
        boolean running = state == ProxyService.State.RUNNING;
        boolean stopping = state == ProxyService.State.STOPPING;
        CharSequence label = getText(state.label);
        if (!TextUtils.equals(status.getText(), label)) {
            status.setText(label);
        }
        boolean starting = state == ProxyService.State.STARTING;
        toggle.setText(running || starting || stopping ? R.string.stop : R.string.start);
        toggle.setEnabled(!stopping);
        openTelegram.setEnabled(running);
        copyLink.setEnabled(running);
    }
}
