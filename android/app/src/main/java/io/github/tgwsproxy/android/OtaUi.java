package io.github.tgwsproxy.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;

import java.util.function.Consumer;

final class OtaUi {
    private static final int INSTALL_PERMISSION = 2;
    private static final int INSTALLER = 3;

    private final Activity activity;
    private final OtaUpdater updater;
    private final Consumer<Boolean> onCheckAvailabilityChanged;
    private final Runnable listener = this::render;
    private Dialog dialog;
    private OtaUpdater.State shown;
    private ProgressBar progress;
    private TextView bytes;

    OtaUi(Activity activity, Consumer<Boolean> onCheckAvailabilityChanged) {
        this.activity = activity;
        this.onCheckAvailabilityChanged = onCheckAvailabilityChanged;
        updater = OtaUpdater.get(activity);
    }

    void check() {
        updater.check();
    }

    boolean canCheck() {
        return updater.state() == OtaUpdater.State.IDLE;
    }

    void checkFromSettings() {
        Context context = activity.getApplicationContext();
        updater.check(result -> {
            if (result == OtaUpdater.CheckResult.UP_TO_DATE) {
                Toast.makeText(context, R.string.update_current, Toast.LENGTH_SHORT).show();
            } else if (result == OtaUpdater.CheckResult.FAILED) {
                Toast.makeText(context, R.string.update_check_failed, Toast.LENGTH_LONG).show();
            }
        });
    }

    void refreshTheme() {
        if (dialog != null) {
            closeDialog();
            render();
        }
    }

    void attach() {
        updater.observe(listener);
    }

    void detach() {
        updater.forget(listener);
        closeDialog();
    }

    void onActivityResult(int requestCode) {
        if (requestCode == INSTALL_PERMISSION && updater.state() == OtaUpdater.State.PERMISSION) {
            if (activity.getPackageManager().canRequestPackageInstalls()) {
                updater.download();
            } else {
                updater.reset();
            }
        } else if (requestCode == INSTALLER) {
            updater.installationEnded();
        }
    }

    private void render() {
        OtaUpdater.State state = updater.state();
        onCheckAvailabilityChanged.accept(state == OtaUpdater.State.IDLE);
        if (shown != state) {
            closeDialog();
            switch (state) {
                case OFFER -> show(new AlertDialog.Builder(activity)
                        .setTitle(R.string.update_available)
                        .setMessage(activity.getString(R.string.update_offer, updater.release().title()))
                        .setNegativeButton(R.string.update_no, (d, which) -> updater.reset())
                        .setPositiveButton(R.string.update_yes, (d, which) -> accept())
                        .setOnCancelListener(d -> updater.reset())
                        .create(), state);
                case DOWNLOADING -> showProgress(state);
                case READY -> {
                    openInstaller();
                    return;
                }
                case FAILED -> show(new AlertDialog.Builder(activity)
                        .setTitle(R.string.update_failed)
                        .setMessage(R.string.update_failed_detail)
                        .setPositiveButton(android.R.string.ok, (d, which) -> updater.reset())
                        .setOnCancelListener(d -> updater.reset())
                        .create(), state);
                default -> { }
            }
        }
        if (state == OtaUpdater.State.DOWNLOADING) {
            long downloaded = updater.bytes();
            long total = updater.release().size();
            int percent = (int) (downloaded * 100.0 / total);
            progress.setProgress(percent, true);
            bytes.setText(activity.getString(R.string.update_bytes,
                    Formatter.formatFileSize(activity, downloaded),
                    Formatter.formatFileSize(activity, total), percent));
        }
    }

    private void showProgress(OtaUpdater.State state) {
        Dialog download = new Dialog(activity);
        download.setContentView(R.layout.update_download);
        ViewCompat.setAccessibilityHeading(download.findViewById(R.id.update_title), true);
        download.setCanceledOnTouchOutside(false);
        download.setOnCancelListener(d -> updater.reset());
        download.findViewById(R.id.cancel_update).setOnClickListener(v -> updater.reset());
        progress = download.findViewById(R.id.update_progress);
        bytes = download.findViewById(R.id.update_bytes);
        show(download, state);
        download.getWindow().setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private void accept() {
        if (activity.getPackageManager().canRequestPackageInstalls()) {
            updater.download();
            return;
        }
        updater.requestPermission();
        try {
            activity.startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", activity.getPackageName(), null)), INSTALL_PERMISSION);
        } catch (ActivityNotFoundException | SecurityException error) {
            updater.installationFailed();
        }
    }

    private void openInstaller() {
        updater.installing();
        try {
            Uri apk = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updates",
                    OtaUpdater.downloadedApk(activity));
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setDataAndType(apk, OtaUpdater.APK_MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true);
            activity.startActivityForResult(install, INSTALLER);
        } catch (ActivityNotFoundException | IllegalArgumentException | SecurityException error) {
            updater.installationFailed();
        }
    }

    private void show(Dialog dialog, OtaUpdater.State state) {
        this.dialog = dialog;
        shown = state;
        dialog.show();
    }

    private void closeDialog() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        shown = null;
    }
}
