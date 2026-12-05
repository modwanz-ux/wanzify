package com.wanz.wanzify.api;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import com.wanz.wanzify.model.Track;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class WanzifyApi {

    private static final String PREF_NAME = "wanzify_prefs";
    private static final String KEY_TOKEN = "jwt_token";
    private static final String KEY_USER = "username";
    private static final String KEY_BASE_URL = "base_url";
    private static final String DEFAULT_URL = "http://127.0.0.1:8080";

    private final Context appContext;
    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(String message);
    }

    public interface DownloadCallback {
        void onProgress(long downloaded, long total, int percent);
        void onComplete(File file);
        void onError(String message);
    }

    public WanzifyApi(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public String getBaseUrl() {
        String url = prefs.getString(KEY_BASE_URL, DEFAULT_URL);
        if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    public void setBaseUrl(String url) {
        if (url == null || url.trim().isEmpty()) return;
        url = url.trim();
        if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        prefs.edit().putString(KEY_BASE_URL, url).apply();
    }

    public String getToken() {
        return prefs.getString(KEY_TOKEN, "");
    }

    public String getUsername() {
        return prefs.getString(KEY_USER, "");
    }

    public void logout() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_USER).apply();
    }

    public String getStreamUrl(String trackId) {
        return getBaseUrl() + "/api/tracks/" + trackId + "/stream";
    }

    public String getCoverUrl(String trackId) {
        return getBaseUrl() + "/api/tracks/" + trackId + "/cover";
    }

    public void login(String username, String password, Callback<String> cb) {
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(getBaseUrl() + "/api/auth/login");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setDoOutput(true);

                JSONObject body = new JSONObject();
                body.put("username", username);
                body.put("password", password);

                OutputStream os = conn.getOutputStream();
                os.write(body.toString().getBytes("UTF-8"));
                os.close();

                int code = conn.getResponseCode();
                String resp = readStream(code >= 200 && code < 300
                        ? conn.getInputStream() : conn.getErrorStream());
                JSONObject json = new JSONObject(resp);

                if (code == 200 && json.has("token")) {
                    String token = json.getString("token");
                    prefs.edit()
                            .putString(KEY_TOKEN, token)
                            .putString(KEY_USER, username)
                            .apply();
                    mainHandler.post(() -> cb.onSuccess(token));
                } else {
                    String err = json.optString("error", "Login gagal (HTTP " + code + ")");
                    mainHandler.post(() -> cb.onError(err));
                }
            } catch (Exception e) {
                mainHandler.post(() -> cb.onError(e.getMessage() != null ? e.getMessage() : "Koneksi gagal"));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    public void getTracks(String query, Callback<List<Track>> cb) {
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String endpoint = getBaseUrl() + "/api/tracks";
                if (query != null && !query.trim().isEmpty()) {
                    endpoint += "?q=" + URLEncoder.encode(query.trim(), "UTF-8");
                }

                URL url = new URL(endpoint);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);

                int code = conn.getResponseCode();
                String resp = readStream(code >= 200 && code < 300
                        ? conn.getInputStream() : conn.getErrorStream());

                if (code == 200) {
                    JSONArray arr = new JSONArray(resp);
                    List<Track> list = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        Track t = new Track();
                        t.id = o.optString("id");
                        t.title = o.optString("title");
                        t.artist = o.optString("artist");
                        t.album = o.optString("album");
                        t.durationSec = o.optInt("duration_sec");
                        t.fileSize = o.optLong("file_size");
                        t.mimeType = o.optString("mime_type");
                        list.add(t);
                    }
                    mainHandler.post(() -> cb.onSuccess(list));
                } else {
                    mainHandler.post(() -> cb.onError("HTTP " + code));
                }
            } catch (Exception e) {
                mainHandler.post(() -> cb.onError(e.getMessage() != null ? e.getMessage() : "Gagal terhubung ke server"));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    public void downloadTrack(Track track, DownloadCallback cb) {
        executor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(getStreamUrl(track.id));
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);

                int code = conn.getResponseCode();
                if (code != 200) {
                    mainHandler.post(() -> cb.onError("HTTP " + code));
                    return;
                }

                long total = conn.getContentLengthLong();
                if (total <= 0) total = track.fileSize;

                File dir = appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
                if (dir != null && !dir.exists()) dir.mkdirs();

                String safeName = (track.artist + " - " + track.title)
                        .replaceAll("[\\/:*?"<>|]", "_") + ".mp3";
                File outFile = new File(dir, safeName);

                InputStream is = conn.getInputStream();
                FileOutputStream fos = new FileOutputStream(outFile);

                byte[] buffer = new byte[8192];
                long received = 0;
                int len;
                long finalTotal = total;

                while ((len = is.read(buffer)) != -1) {
                    fos.write(buffer, 0, len);
                    received += len;
                    long currentReceived = received;
                    int pct = finalTotal > 0 ? (int) Math.min(100, (currentReceived * 100) / finalTotal) : 0;
                    mainHandler.post(() -> cb.onProgress(currentReceived, finalTotal, pct));
                }

                fos.flush();
                fos.close();
                is.close();

                mainHandler.post(() -> cb.onComplete(outFile));
            } catch (Exception e) {
                mainHandler.post(() -> cb.onError(e.getMessage() != null ? e.getMessage() : "Download gagal"));
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private String readStream(InputStream is) throws Exception {
        if (is == null) return "{}";
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        return sb.toString();
    }
}
