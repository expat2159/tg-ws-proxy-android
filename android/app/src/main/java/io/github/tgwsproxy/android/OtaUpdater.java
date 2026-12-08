package io.github.tgwsproxy.android;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.pm.PackageInfoCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

/** Holds the active update while the activity is recreated or in the background. */
final class OtaUpdater {
    static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String ASSET_NAME = "TgWsProxy-Android.apk";
    private static final String REPOSITORY = BuildConfig.UPDATE_REPOSITORY;
    private static final URI LATEST = URI.create(
            "https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
    private static final Pattern TAG = Pattern.compile("android-v([1-9][0-9]{0,9})");
    private static final Pattern SHA256 = Pattern.compile("sha256:[0-9a-f]{64}");
    private static final String LOG = "TgWsProxyUpdate";
    private static OtaUpdater instance;

    enum State { IDLE, CHECKING, OFFER, PERMISSION, DOWNLOADING, READY, INSTALLING, FAILED }

    enum CheckResult { UP_TO_DATE, AVAILABLE, FAILED }

    enum Failure { DOWNLOAD, VERIFICATION, INSTALLER }

    record Release(long version, String title, URI download, long size, String digest) {}

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> job;
    private Runnable listener;
    private State state = State.IDLE;
    private Failure failure;
    private Release release;
    private boolean verifiedApkReady;
    private long bytes;
    private int generation;

    static OtaUpdater get(Context context) {
        if (instance == null) {
            instance = new OtaUpdater(context.getApplicationContext());
        }
        return instance;
    }

    private OtaUpdater(Context app) {
        this.app = app;
    }

    State state() { return state; }
    Failure failure() { return failure; }
    Release release() { return release; }
    long bytes() { return bytes; }

    void observe(Runnable listener) {
        this.listener = listener;
        listener.run();
    }

    void forget(Runnable listener) {
        if (this.listener == listener) {
            this.listener = null;
        }
    }

    private void state(State next) {
        state = next;
        if (listener != null) {
            listener.run();
        }
    }

    void check() {
        check(null);
    }

    void check(Consumer<CheckResult> completed) {
        if (state != State.IDLE) {
            return;
        }
        state(State.CHECKING);
        int operation = ++generation;
        job = worker.submit(() -> {
            Release available = null;
            CheckResult outcome;
            try {
                available = loadRelease();
                outcome = available == null ? CheckResult.UP_TO_DATE : CheckResult.AVAILABLE;
            } catch (Exception error) {
                Log.w(LOG, "Could not check for an update", error);
                outcome = CheckResult.FAILED;
            }
            Release result = available;
            CheckResult checkResult = outcome;
            deliver(operation, () -> {
                release = result;
                state(result == null ? State.IDLE : State.OFFER);
                if (completed != null) {
                    completed.accept(checkResult);
                }
            });
        });
    }

    void requestPermission() {
        if (state == State.OFFER) {
            state(State.PERMISSION);
        }
    }

    void download() {
        if (state != State.OFFER && state != State.PERMISSION) {
            return;
        }
        Release selected = release;
        verifiedApkReady = false;
        bytes = 0;
        state(State.DOWNLOADING);
        int operation = ++generation;
        job = worker.submit(() -> {
            try {
                downloadApk(selected, operation);
                deliver(operation, () -> {
                    verifiedApkReady = true;
                    state(State.READY);
                });
            } catch (VerificationException error) {
                Log.w(LOG, "Could not verify the downloaded update", error);
                deliver(operation, () -> fail(Failure.VERIFICATION));
            } catch (Exception error) {
                if (!Thread.currentThread().isInterrupted()) {
                    Log.w(LOG, "Could not download or save the update", error);
                    deliver(operation, () -> fail(Failure.DOWNLOAD));
                }
            }
        });
    }

    void reset() {
        if (state == State.DOWNLOADING) {
            generation++;
            job.cancel(true);
            worker.submit(() -> removeDownloadedApk(app));
        }
        release = null;
        verifiedApkReady = false;
        failure = null;
        state(State.IDLE);
    }

    void retry() {
        if (state != State.FAILED) {
            return;
        }
        boolean hasVerifiedApk = failure == Failure.INSTALLER && verifiedApkReady
                && downloadedApk(app).isFile();
        failure = null;
        state(hasVerifiedApk ? State.READY : State.OFFER);
    }

    void installing() {
        state(State.INSTALLING);
    }

    void installationEnded() {
        if (state == State.INSTALLING) {
            // Some installers return before opening the URI. Keep it until package replacement.
            reset();
        }
    }

    void installationFailed() {
        fail(Failure.INSTALLER);
    }

    private void fail(Failure reason) {
        failure = reason;
        state(State.FAILED);
    }

    private void deliver(int operation, Runnable action) {
        main.post(() -> {
            if (operation == generation) {
                action.run();
            }
        });
    }

    private static Release loadRelease() throws Exception {
        HttpsURLConnection connection = connect(LATEST, true);
        try {
            int status = connection.getResponseCode();
            if (status == 404) {
                return null;
            }
            requireOk(status);
            JSONObject json;
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (body.size() + count > 512 * 1024) {
                        throw new IOException("GitHub release metadata is too large");
                    }
                    body.write(buffer, 0, count);
                }
                json = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
            String tag = json.getString("tag_name");
            var match = TAG.matcher(tag);
            if (!match.matches() || json.optBoolean("draft") || json.optBoolean("prerelease")) {
                return null;
            }
            long version = Long.parseLong(match.group(1));
            if (version <= BuildConfig.VERSION_CODE) {
                return null;
            }
            URI expected = URI.create("https://github.com/" + REPOSITORY
                    + "/releases/download/" + tag + "/" + ASSET_NAME);
            JSONArray assets = json.getJSONArray("assets");
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.getJSONObject(i);
                long size = asset.optLong("size");
                String digest = asset.optString("digest");
                if (ASSET_NAME.equals(asset.optString("name"))
                        && "uploaded".equals(asset.optString("state"))
                        && expected.toString().equals(asset.optString("browser_download_url"))
                        && size > 0 && SHA256.matcher(digest).matches()) {
                    return new Release(version, json.optString("name", tag), expected, size,
                            digest.substring("sha256:".length()));
                }
            }
            return null;
        } finally {
            connection.disconnect();
        }
    }

    private void downloadApk(Release selected, int operation) throws Exception {
        File apk = downloadedApk(app);
        File directory = apk.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Cannot create the update directory");
        }
        File partial = new File(directory, "update.partial.apk");
        HttpsURLConnection connection = openAsset(selected.download());
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try {
            long received = 0;
            int lastPercent = -1;
            try (InputStream input = connection.getInputStream();
                    FileOutputStream output = new FileOutputStream(partial)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new IOException("Update canceled");
                    }
                    received += count;
                    if (received > selected.size()) {
                        throw new VerificationException("APK exceeds its release size");
                    }
                    output.write(buffer, 0, count);
                    hash.update(buffer, 0, count);
                    int percent = (int) (100.0 * received / selected.size());
                    if (percent > lastPercent) {
                        long downloaded = received;
                        lastPercent = percent;
                        deliver(operation, () -> {
                            bytes = downloaded;
                            state(State.DOWNLOADING);
                        });
                    }
                }
            }
            if (received != selected.size() || !selected.digest().equals(hex(hash.digest()))) {
                throw new VerificationException("APK does not match the release checksum and size");
            }
            try {
                verifyPackage(partial, selected.version());
            } catch (PackageManager.NameNotFoundException | RuntimeException error) {
                throw new VerificationException("Android could not inspect the APK", error);
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("Update canceled");
            }
            Files.move(partial.toPath(), apk.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            connection.disconnect();
            partial.delete();
        }
    }

    @SuppressWarnings("deprecation") // Some package managers still return only legacy signatures.
    private void verifyPackage(File candidate, long version)
            throws PackageManager.NameNotFoundException, VerificationException {
        PackageManager manager = app.getPackageManager();
        int flags = PackageManager.GET_SIGNATURES;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            flags |= PackageManager.GET_SIGNING_CERTIFICATES;
        }
        PackageInfo downloaded = manager.getPackageArchiveInfo(candidate.getPath(), flags);
        PackageInfo installed = manager.getPackageInfo(app.getPackageName(), flags);
        if (downloaded == null || !app.getPackageName().equals(downloaded.packageName)
                || PackageInfoCompat.getLongVersionCode(downloaded) != version
                || version <= PackageInfoCompat.getLongVersionCode(installed)
                || !sameSigners(downloaded, installed)) {
            throw new VerificationException("APK has an unexpected package, version, or signing certificate");
        }
    }

    private static boolean sameSigners(PackageInfo downloaded, PackageInfo installed) {
        Signature[] candidate = currentSigners(downloaded);
        Signature[] existing = currentSigners(installed);
        return candidate != null && candidate.length > 0 && existing != null
                && new HashSet<>(Arrays.asList(candidate))
                        .equals(new HashSet<>(Arrays.asList(existing)));
    }

    @SuppressWarnings("deprecation") // Fallback for package managers that omit signingInfo.
    private static Signature[] currentSigners(PackageInfo info) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && info.signingInfo != null) {
            return info.signingInfo.getApkContentsSigners();
        }
        return info.signatures;
    }

    private static HttpsURLConnection openAsset(URI source) throws IOException {
        for (int redirects = 0; redirects < 5; redirects++) {
            String host = source.getHost();
            if (!"https".equals(source.getScheme()) || source.getUserInfo() != null
                    || (source.getPort() != -1 && source.getPort() != 443)
                    || !("github.com".equals(host) || "release-assets.githubusercontent.com".equals(host)
                    || "objects.githubusercontent.com".equals(host))) {
                throw new IOException("Unexpected GitHub download host");
            }
            HttpsURLConnection connection = connect(source, false);
            boolean opened = false;
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String destination = connection.getHeaderField("Location");
                    if (destination == null) {
                        throw new IOException("Missing GitHub download redirect");
                    }
                    source = source.resolve(destination);
                } else {
                    requireOk(status);
                    opened = true;
                    return connection;
                }
            } finally {
                if (!opened) {
                    connection.disconnect();
                }
            }
        }
        throw new IOException("Too many GitHub download redirects");
    }

    private static HttpsURLConnection connect(URI uri, boolean json) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(20_000);
        connection.setRequestProperty("User-Agent", "TG-WS-Proxy-Android/" + BuildConfig.VERSION_NAME);
        if (json) {
            connection.setRequestProperty("Accept", "application/vnd.github+json");
        }
        return connection;
    }

    private static void requireOk(int status) throws IOException {
        if (status != 200) {
            throw new IOException("GitHub returned HTTP " + status);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value & 0xFF) >>> 4, 16));
            text.append(Character.forDigit(value & 0xF, 16));
        }
        return text.toString();
    }

    static File downloadedApk(Context context) {
        return new File(context.getCacheDir(), "updates/update.apk");
    }

    static void removeDownloadedApk(Context context) {
        downloadedApk(context).delete();
    }

    private static final class VerificationException extends IOException {
        VerificationException(String message) {
            super(message);
        }

        VerificationException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
