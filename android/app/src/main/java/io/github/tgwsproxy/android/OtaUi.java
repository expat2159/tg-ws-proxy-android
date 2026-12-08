package io.github.tgwsproxy.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.Log;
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
    private TextView progressTitle;
    private TextView bytes;
    private boolean useViewInstaller;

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

    void onActivityResult(int requestCode, int resultCode) {
        if (requestCode == INSTALL_PERMISSION && updater.state() == OtaUpdater.State.PERMISSION) {
            if (activity.getPackageManager().canRequestPackageInstalls()) {
                updater.download();
            } else {
                updater.reset();
            }
        } else if (requestCode == INSTALLER && updater.state() == OtaUpdater.State.INSTALLING) {
            if (resultCode == Activity.RESULT_FIRST_USER) {
                useViewInstaller = true;
                updater.installationFailed();
            } else {
                updater.installationEnded();
            }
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
                case FAILED -> showFailure(state);
                default -> { }
            }
        }
        if (state == OtaUpdater.State.DOWNLOADING) {
            long downloaded = updater.bytes();
            long total = updater.release().size();
            int percent = (int) (downloaded * 100.0 / total);
            progress.setProgress(percent, true);
            if (downloaded == total) {
                progressTitle.setText(R.string.update_verifying);
            }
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
        progressTitle = download.findViewById(R.id.update_title);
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
            var file = OtaUpdater.downloadedApk(activity);
            if (!file.isFile()) {
                throw new IllegalArgumentException("The verified APK is no longer in the cache");
            }
            Uri apk = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updates",
                    file);
            if (!useViewInstaller) {
                try {
                    startInstaller(Intent.ACTION_INSTALL_PACKAGE, apk);
                    return;
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    useViewInstaller = true;
                }
            }
            startInstaller(Intent.ACTION_VIEW, apk);
        } catch (ActivityNotFoundException | IllegalArgumentException | SecurityException error) {
            Log.w("TgWsProxyUpdate", "Could not open the system package installer", error);
            updater.installationFailed();
        }
    }

    private void startInstaller(String action, Uri apk) {
        Intent install = new Intent(action)
                .setDataAndType(apk, OtaUpdater.APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        install.setClipData(ClipData.newRawUri("APK", apk));
        if (Intent.ACTION_INSTALL_PACKAGE.equals(action)) {
            install.putExtra(Intent.EXTRA_RETURN_RESULT, true);
        }
        activity.startActivityForResult(install, INSTALLER);
    }

    private void showFailure(OtaUpdater.State state) {
        int detail = switch (updater.failure()) {
            case DOWNLOAD -> R.string.update_failed_detail;
            case VERIFICATION -> R.string.update_verification_failed;
            case INSTALLER -> R.string.update_installer_failed;
        };
        show(new AlertDialog.Builder(activity)
                .setTitle(R.string.update_failed)
                .setMessage(detail)
                .setNeutralButton(R.string.update_open_release, (d, which) -> openRelease())
                .setNegativeButton(android.R.string.cancel, (d, which) -> updater.reset())
                .setPositiveButton(R.string.update_retry, (d, which) -> updater.retry())
                .setOnCancelListener(d -> updater.reset())
                .create(), state);
    }

    private void openRelease() {
        long version = updater.release().version();
        try {
            Uri page = Uri.parse("https://github.com/" + BuildConfig.UPDATE_REPOSITORY
                    + "/releases/tag/android-v" + version);
            activity.startActivity(new Intent(Intent.ACTION_VIEW, page));
        } catch (ActivityNotFoundException error) {
            Toast.makeText(activity, R.string.update_open_release_failed, Toast.LENGTH_SHORT).show();
        } finally {
            updater.reset();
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
