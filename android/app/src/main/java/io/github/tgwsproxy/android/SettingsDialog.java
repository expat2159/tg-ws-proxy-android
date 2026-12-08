package io.github.tgwsproxy.android;

import android.app.Activity;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;

import java.util.function.Consumer;

final class SettingsDialog extends Dialog {
    private static final String DEVELOPER = "endlessfacepalmss";
    private final Activity activity;
    private final OtaUi ota;
    private final Consumer<ThemeMode> onThemeSelected;
    private ScrollView scroll;
    private Button checkUpdates;

    SettingsDialog(Activity activity, OtaUi ota, Consumer<ThemeMode> onThemeSelected) {
        super(activity);
        this.activity = activity;
        this.ota = ota;
        this.onThemeSelected = onThemeSelected;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setTitle(R.string.settings);
        setCanceledOnTouchOutside(true);
    }

    void open(int theme, ThemeMode mode, int scrollPosition) {
        setAppearance(theme, mode, scrollPosition);
        show();
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.64f);
        int maxWidth = activity.getResources().getDimensionPixelSize(R.dimen.settings_max_width);
        int availableWidth = activity.getResources().getDisplayMetrics().widthPixels;
        window.setLayout(Math.min(maxWidth, availableWidth), WindowManager.LayoutParams.WRAP_CONTENT);
    }

    void refreshTheme(int theme, ThemeMode mode) {
        setAppearance(theme, mode, scrollPosition());
    }

    int scrollPosition() {
        return scroll.getScrollY();
    }

    void setCheckEnabled(boolean enabled) {
        checkUpdates.setEnabled(enabled);
    }

    private void setAppearance(int theme, ThemeMode mode, int scrollPosition) {
        View focused = getCurrentFocus();
        int focusId = focused == null ? View.NO_ID : focused.getId();
        ContextThemeWrapper context = new ContextThemeWrapper(activity, theme);
        scroll = (ScrollView) LayoutInflater.from(context).inflate(
                R.layout.dialog_settings, findViewById(android.R.id.content), false);
        setContentView(scroll);
        ViewCompat.setAccessibilityHeading(scroll.findViewById(R.id.settings_title), true);
        ViewCompat.setAccessibilityHeading(scroll.findViewById(R.id.theme_title), true);
        RadioGroup choices = scroll.findViewById(R.id.theme_choices);
        choices.check(switch (mode) {
            case AUTO -> R.id.theme_auto;
            case DARK -> R.id.theme_dark;
            case LIGHT -> R.id.theme_light;
        });
        choices.setOnCheckedChangeListener((group, checkedId) -> {
            if (checkedId == R.id.theme_auto) {
                onThemeSelected.accept(ThemeMode.AUTO);
            } else if (checkedId == R.id.theme_dark) {
                onThemeSelected.accept(ThemeMode.DARK);
            } else if (checkedId == R.id.theme_light) {
                onThemeSelected.accept(ThemeMode.LIGHT);
            }
        });
        TextView version = scroll.findViewById(R.id.settings_version);
        version.setText(activity.getString(R.string.settings_version, BuildConfig.VERSION_NAME));
        checkUpdates = scroll.findViewById(R.id.check_updates);
        setCheckEnabled(ota.canCheck());
        checkUpdates.setOnClickListener(view -> ota.checkFromSettings());
        scroll.findViewById(R.id.developer_telegram).setOnClickListener(view -> openDeveloper());
        scroll.findViewById(R.id.close_settings).setOnClickListener(view -> dismiss());

        ScrollView settings = scroll;
        if (focusId != View.NO_ID) {
            View replacement = settings.findViewById(focusId);
            if (replacement != null) {
                replacement.requestFocus();
            }
        }
        if (scrollPosition != 0) {
            OneShotPreDrawListener.add(settings, () -> settings.scrollTo(0, scrollPosition));
        }
    }

    private void openDeveloper() {
        Uri telegram = new Uri.Builder().scheme("tg").authority("resolve")
                .appendQueryParameter("domain", DEVELOPER).build();
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, telegram));
        } catch (ActivityNotFoundException missingTelegram) {
            Uri web = Uri.parse("https://t.me/" + DEVELOPER);
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, web));
            } catch (ActivityNotFoundException missingBrowser) {
                Toast.makeText(activity, R.string.developer_link_failed, Toast.LENGTH_SHORT).show();
            }
        }
    }
}
