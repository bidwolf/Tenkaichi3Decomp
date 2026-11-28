package com.rinhaonline.bt3;

import android.content.res.AssetManager;
import android.os.Bundle;
import android.util.Log;

import org.libsdl.app.SDLActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/* SDL's activity for the game. Before SDL starts the game's thread, the files the game keeps next to its program
   (its lists, fonts, translations: the APK's assets under "files") are copied to the app's files folder on the shared
   storage (Android/data/com.rinhaonline.bt3/files), once per installed version. The game data from the player's own
   disc goes into that same folder, as "gamedata" (port/android/app_main.c says so when it is missing). */
public class RinhaActivity extends SDLActivity {
    private static final String TAG = "bt3";

    @Override
    protected String[] getLibraries() {
        return new String[] {"SDL3", "main"};
    }

    /* The game's arguments: the test switches of a launch from adb ("env" of the intent, NAME=VALUE parted by ';';
       port/android/app_main.c sets those named BT3_...). */
    @Override
    protected String[] getArguments() {
        String env = getIntent() != null ? getIntent().getStringExtra("env") : null;
        return env == null || env.isEmpty() ? new String[0] : env.split(";");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        try {
            File dir = getExternalFilesDir(null);
            if (dir != null) {
                long version = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
                File stamp = new File(dir, ".files-of");
                String have = stamp.exists() ? new String(java.nio.file.Files.readAllBytes(stamp.toPath())) : "";
                if (!have.equals(Long.toString(version))) {
                    copy(getAssets(), "files", dir);
                    try (OutputStream o = new FileOutputStream(stamp)) {
                        o.write(Long.toString(version).getBytes());
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "the game's files could not be copied", e);
        }
        super.onCreate(savedInstanceState);
    }

    /* HTTPS for the game (port/src/gs/android_http.h calls this from the game's threads): a GET of `url`, or a POST of
       `body` as JSON. `headers`: lines "Name: value". The answer's bytes (also of an error status), null for none;
       status[0] gets the HTTP status. */
    public static byte[] http(String url, byte[] body, String[] headers, int[] status) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Tenkaichi3Decomp");
            if (headers != null) {
                for (String h : headers) {
                    int colon = h.indexOf(':');
                    if (colon > 0) {
                        c.setRequestProperty(h.substring(0, colon).trim(), h.substring(colon + 1).trim());
                    }
                }
            }
            if (body != null) {
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body);
                }
            }
            int code = c.getResponseCode();
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                byte[] buf = new byte[65536];
                int n;
                while (in != null && (n = in.read(buf)) > 0 && all.size() < (96 << 20)) {
                    all.write(buf, 0, n);
                }
            }
            status[0] = code;
            return all.toByteArray();
        } catch (Throwable e) {
            Log.w(TAG, "http " + url + ": " + e);
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    private static void copy(AssetManager assets, String from, File to) throws java.io.IOException {
        String[] names = assets.list(from);
        if (names == null || names.length == 0) { /* a file */
            try (InputStream in = assets.open(from); OutputStream out = new FileOutputStream(to)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            return;
        }
        to.mkdirs();
        for (String name : names) {
            copy(assets, from + "/" + name, new File(to, name));
        }
    }
}
