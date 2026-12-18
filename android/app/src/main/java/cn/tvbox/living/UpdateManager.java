package cn.tvbox.living;

import android.content.Context;
import android.content.pm.PackageInfo;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

final class UpdateManager {
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final long MAX_APK_BYTES = 512L * 1024 * 1024;

    interface Progress { void onProgress(int percent); }

    static final class Release {
        final int versionCode;
        final String versionName;
        final String apkUrl;
        final String sha256;

        Release(JSONObject json) throws IOException {
            versionCode = json.optInt("versionCode", 0);
            versionName = json.optString("versionName", "").trim();
            apkUrl = json.optString("apkUrl", "").trim();
            sha256 = json.optString("sha256", "").trim().toLowerCase(Locale.ROOT);
            if (versionCode < 1 || versionName.isEmpty() || !apkUrl.startsWith("https://")
                    || !sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("更新清单格式无效");
            }
        }
    }

    private UpdateManager() { }

    static Release check(Context context) throws Exception {
        HttpURLConnection connection = open(BuildConfig.UPDATE_MANIFEST_URL);
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND)
                throw new IOException("更新通道尚未发布");
            if (status != HttpURLConnection.HTTP_OK)
                throw new IOException("更新服务返回 HTTP " + status);
            int length = connection.getContentLength();
            if (length > MAX_MANIFEST_BYTES) throw new IOException("更新清单过大");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > MAX_MANIFEST_BYTES)
                        throw new IOException("更新清单过大");
                    bytes.write(buffer, 0, count);
                }
            }
            Release release = new Release(new JSONObject(bytes.toString("UTF-8")));
            PackageInfo current = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return release.versionCode > current.versionCode ? release : null;
        } finally {
            connection.disconnect();
        }
    }

    static File download(Context context, Release release, Progress progress) throws Exception {
        HttpURLConnection connection = open(release.apkUrl);
        File directory = new File(context.getCacheDir(), "updates");
        if (!directory.exists() && !directory.mkdirs()) throw new IOException("无法创建更新目录");
        File partial = new File(directory, "tvbox-update.apk.part");
        File apk = new File(directory, "tvbox-update.apk");
        boolean ready = false;
        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK)
                throw new IOException("APK 下载失败，HTTP " + status);
            int expected = connection.getContentLength();
            if (expected > MAX_APK_BYTES) throw new IOException("APK 文件过大");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long copied = 0;
            int lastProgress = -1;
            try (InputStream input = connection.getInputStream();
                 FileOutputStream output = new FileOutputStream(partial)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    copied += count;
                    if (copied > MAX_APK_BYTES) throw new IOException("APK 文件过大");
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                    if (expected > 0) {
                        int percent = (int) Math.min(100, copied * 100 / expected);
                        if (percent != lastProgress) {
                            lastProgress = percent;
                            progress.onProgress(percent);
                        }
                    }
                }
            }
            String actual = hex(digest.digest());
            if (!actual.equals(release.sha256)) throw new IOException("APK 校验失败，请重试");
            if (apk.exists() && !apk.delete()) throw new IOException("无法替换旧更新文件");
            if (!partial.renameTo(apk)) throw new IOException("无法保存 APK 更新文件");
            ready = true;
            return apk;
        } finally {
            connection.disconnect();
            if (!ready && partial.exists()) partial.delete();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        URL parsed = new URL(url);
        if (!"https".equalsIgnoreCase(parsed.getProtocol()))
            throw new IOException("更新地址必须使用 HTTPS");
        HttpURLConnection connection = (HttpURLConnection) parsed.openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("User-Agent", "TVBoxTV-Updater");
        return connection;
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return out.toString();
    }
}
