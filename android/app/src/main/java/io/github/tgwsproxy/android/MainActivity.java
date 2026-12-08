package io.github.tgwsproxy.android;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.Insets;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

public final class MainActivity extends Activity {
    private static final int NOTIFICATION_PERMISSION = 1;
    private static final String THEME_PREFERENCE = "theme";
    private static final String SETTINGS_SCROLL = "settingsScroll";
    private ThemeMode themeMode;
    private boolean dark;
    private ScrollView screen;
    private Button toggle;
    private Button openTelegram;
    private Button copyLink;
    private TextView status;
    private OtaUi ota;
    private SettingsDialog settings;

    private final Runnable stateListener = this::render;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        themeMode = ThemeMode.fromPreference(getPreferences(MODE_PRIVATE)
                .getString(THEME_PREFERENCE, ThemeMode.AUTO.name()));
        dark = themeMode.isDark(isSystemDark(getResources().getConfiguration()));
        setTheme(appearanceStyle());
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ota = new OtaUi(this, enabled -> {
            if (settings != null) {
                settings.setCheckEnabled(enabled);
            }
        });
        bindHome(0, View.NO_ID);
        if (savedInstanceState != null && savedInstanceState.containsKey(SETTINGS_SCROLL)) {
            openSettings(savedInstanceState.getInt(SETTINGS_SCROLL));
        }
    }

    private void bindHome(int scrollPosition, int focusId) {
        ContextThemeWrapper context = new ContextThemeWrapper(this, appearanceStyle());
        TypedValue canvas = new TypedValue();
        context.getTheme().resolveAttribute(R.attr.appCanvas, canvas, true);
        getWindow().setBackgroundDrawable(new ColorDrawable(canvas.data));
        screen = (ScrollView) LayoutInflater.from(context).inflate(
                R.layout.activity_main, findViewById(android.R.id.content), false);
        setContentView(screen);
        ViewCompat.setAccessibilityHeading(findViewById(R.id.home_title), true);
        var bars = WindowCompat.getInsetsController(getWindow(), screen);
        bars.setAppearanceLightStatusBars(!dark);
        bars.setAppearanceLightNavigationBars(!dark);
        ViewCompat.setOnApplyWindowInsetsListener(screen, (view, insets) -> {
            Insets padding = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(padding.left, padding.top, padding.right, padding.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(screen);
        toggle = findViewById(R.id.toggle);
        openTelegram = findViewById(R.id.open_telegram);
        copyLink = findViewById(R.id.copy_link);
        status = findViewById(R.id.status);
        // Draw changing status text in its own layer on Android 8.1.
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O_MR1) {
            status.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        findViewById(R.id.open_settings).setOnClickListener(view -> openSettings(0));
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
        render();
        if (focusId != View.NO_ID) {
            View replacement = screen.findViewById(focusId);
            if (replacement != null) {
                replacement.requestFocus();
            }
        }
        if (scrollPosition != 0) {
            ScrollView home = screen;
            OneShotPreDrawListener.add(home, () -> home.scrollTo(0, scrollPosition));
        }
    }

    private void openSettings(int scrollPosition) {
        if (settings == null) {
            settings = new SettingsDialog(this, ota, this::selectTheme);
            settings.setOnDismissListener(dialog -> settings = null);
            settings.open(appearanceStyle(), themeMode, scrollPosition);
        }
    }

    private void selectTheme(ThemeMode selection) {
        if (themeMode != selection) {
            themeMode = selection;
            getPreferences(MODE_PRIVATE).edit().putString(THEME_PREFERENCE, selection.name()).apply();
            applyAppearance(getResources().getConfiguration());
        }
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        applyAppearance(configuration);
    }

    private void applyAppearance(Configuration configuration) {
        boolean nextDark = themeMode.isDark(isSystemDark(configuration));
        if (dark == nextDark) {
            return;
        }
        dark = nextDark;
        setTheme(appearanceStyle());
        View focused = screen.findFocus();
        bindHome(screen.getScrollY(), focused == null ? View.NO_ID : focused.getId());
        if (settings != null) {
            settings.refreshTheme(appearanceStyle(), themeMode);
        }
        ota.refreshTheme();
    }

    private static boolean isSystemDark(Configuration configuration) {
        return (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private int appearanceStyle() {
        return dark ? R.style.AppTheme : R.style.AppThemeLight;
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (settings != null && settings.isShowing()) {
            state.putInt(SETTINGS_SCROLL, settings.scrollPosition());
        }
    }

    @Override
    protected void onDestroy() {
        if (settings != null) {
            settings.dismiss();
        }
        super.onDestroy();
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
        ota.onActivityResult(requestCode, resultCode);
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
