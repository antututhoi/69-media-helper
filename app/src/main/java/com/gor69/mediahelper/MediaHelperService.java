package com.gor69.mediahelper;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Receives files from the other 69 apps, converts them with FFmpeg, and sends them back. */
public class MediaHelperService extends Service {
    /** 69 mod: the helper's settings with the app's options laid over them. */
    private static SharedPreferences appOptions(SharedPreferences base, Bundle in) {
        int box = in.getInt(HelperContract.KEY_MAX_BOX, 0);
        int height = in.getInt(HelperContract.KEY_VIDEO_HEIGHT, 480);
        int webpQ = in.getInt(HelperContract.KEY_WEBP_QUALITY, 0);
        OverlayPrefs o = new OverlayPrefs(base);
        if (webpQ > 0) o.put(Mod69Prefs.WEBP_QUALITY, String.valueOf(webpQ));
        return o
                .put(Mod69Prefs.APP_OPTIONS, true)
                .put(Mod69Prefs.DOWNLOAD_QUALITY, box > 0 ? "low" : "high")
                .put(Mod69Prefs.LOW_IMAGE_MODE, "box")
                .put(Mod69Prefs.LOW_IMAGE_SIZE, String.valueOf(box > 0 ? box : 1280))
                .put(Mod69Prefs.IMAGE_TO_WEBP, in.getBoolean(HelperContract.KEY_TO_WEBP, false))
                .put(Mod69Prefs.GIF_TO_MP4, in.getBoolean(HelperContract.KEY_GIF_TO_VIDEO, false))
                .put("mod69_small_video_codec", "av1")
                .put(Mod69Prefs.VIDEO_AV1, in.getBoolean(HelperContract.KEY_VIDEO_AV1, false))
                .put(Mod69Prefs.LOW_VIDEO_HEIGHT, String.valueOf(height > 0 ? height : 480))
                .put(Mod69Prefs.EMBED_VIDEO_COVER, in.getBoolean(HelperContract.KEY_COVER, true));
    }

    private static final String TAG = "69MediaHelper";
    private HandlerThread thread;
    private Messenger messenger;

    @Override
    public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("69-media-helper");
        thread.start();
        messenger = new Messenger(new Handler(thread.getLooper(), this::handle));
        MediaProcessor.cleanOld(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public void onDestroy() {
        thread.quitSafely();
        super.onDestroy();
    }

    private boolean handle(Message msg) {
        Messenger reply = msg.replyTo;
        if (msg.what == HelperContract.MSG_PING) {
            Message pong = Message.obtain(null, HelperContract.MSG_PONG);
            Bundle b = new Bundle();
            b.putInt(HelperContract.KEY_VERSION, HelperContract.VERSION);
            b.putBoolean(HelperContract.KEY_OK, FFmpeg.isAvailable());
            b.putBoolean(HelperContract.KEY_FFMPEG, FFmpeg.isAvailable());
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            b.putBoolean(HelperContract.KEY_LOW_QUALITY, Mod69Prefs.isLowQuality(prefs));
            b.putInt(HelperContract.KEY_LOW_VIDEO_HEIGHT, Mod69Prefs.lowVideoHeight(prefs));
            b.putBoolean(HelperContract.KEY_GIF_TO_MP4, prefs.getBoolean(Mod69Prefs.GIF_TO_MP4, false));
            pong.setData(b);
            send(reply, pong);
            return true;
        }
        if (msg.what == HelperContract.MSG_CUT) {
            handleCut(msg.getData(), reply);
            return true;
        }
        if (msg.what != HelperContract.MSG_PROCESS) return false;

        Bundle in = msg.getData();
        Bundle out = new Bundle();
        out.putBoolean(HelperContract.KEY_OK, false);
        File temp = null;
        File result = null;
        try {
            Uri inUri = in.getParcelable(HelperContract.KEY_IN);
            Uri outUri = in.getParcelable(HelperContract.KEY_OUT);
            int type = in.getInt(HelperContract.KEY_TYPE, MediaProcessor.TYPE_IMAGE);
            String ext = in.getString(HelperContract.KEY_EXT);
            String quality = in.getString(HelperContract.KEY_QUALITY);
            String videoTarget = in.getString(HelperContract.KEY_VIDEO_TARGET);
            if (inUri == null || outUri == null) throw new IOException("missing file");

            temp = MediaProcessor.newTempFile(this, "in");
            try (InputStream is = getContentResolver().openInputStream(inUri);
                 OutputStream os = new FileOutputStream(temp)) {
                if (is == null) throw new IOException("cannot read input");
                copy(is, os);
            }
            long originalSize = temp.length();

            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            // 69 mod: the app's own options for this file (helper settings stay as they are for other apps)
            if (in.getBoolean(HelperContract.KEY_APP_OPTIONS, false)) {
                prefs = appOptions(prefs, in);
                quality = null;
                videoTarget = in.getBoolean(HelperContract.KEY_VIDEO_AV1, false) ? "av1" : "keep";
            }
            MediaProcessor.Result r = in.getBoolean(HelperContract.KEY_ORIGINAL, false)
                    ? MediaProcessor.keepAsIs(temp, type, ext)
                    : MediaProcessor.process(this, prefs, temp, type, ext, quality, videoTarget);
            result = r.file;
            boolean changed = !result.equals(temp) || result.length() != originalSize;

            if (changed) {
                try (InputStream is = new FileInputStream(result);
                     OutputStream os = getContentResolver().openOutputStream(outUri, "wt")) {
                    if (os == null) throw new IOException("cannot write output");
                    copy(is, os);
                }
            }
            out.putBoolean(HelperContract.KEY_OK, true);
            out.putBoolean(HelperContract.KEY_CHANGED, changed);
            out.putInt(HelperContract.KEY_TYPE, r.mediaType);
            out.putString(HelperContract.KEY_EXT, r.extension);
            out.putString(HelperContract.KEY_MIME, r.mimeType);
            out.putString(HelperContract.KEY_SUFFIX, r.suffix);
            out.putLong(HelperContract.KEY_ORIGINAL_SIZE, originalSize);
            out.putLong(HelperContract.KEY_FINAL_SIZE, result.length());
            int[] wh = MediaProcessor.dimensions(result, r.mediaType);
            if (wh != null) {
                out.putInt(HelperContract.KEY_WIDTH, wh[0]);
                out.putInt(HelperContract.KEY_HEIGHT, wh[1]);
            }
            String info = String.join("\n", r.notes);
            out.putString(HelperContract.KEY_INFO, info);
            out.putBoolean(HelperContract.KEY_FFMPEG, FFmpeg.isAvailable());
            Stats.increment(this);
            Stats.addJob(this, r.extension.toUpperCase() + " " + MediaProcessor.size(result.length())
                    + (wh == null ? "" : " " + wh[0] + "x" + wh[1]) + " | " + info.replace("\n", "; "));
        } catch (Throwable t) {
            Log.w(TAG, "processing failed", t);
            out.putString(HelperContract.KEY_ERROR, String.valueOf(t.getMessage()));
            Stats.addJob(this, "FAILED: " + t.getClass().getSimpleName() + " " + t.getMessage());
        } finally {
            if (temp != null) //noinspection ResultOfMethodCallIgnored
                temp.delete();
            if (result != null) //noinspection ResultOfMethodCallIgnored
                result.delete();
        }
        Message m = Message.obtain(null, HelperContract.MSG_RESULT);
        m.setData(out);
        send(reply, m);
        return true;
    }

    /** 69-Next Player: cut a part (fast copy or exact re-encode) or save the sound as MP3. */
    private void handleCut(Bundle in, Messenger reply) {
        Bundle out = new Bundle();
        out.putBoolean(HelperContract.KEY_OK, false);
        File copied = null;
        File result = null;
        try {
            if (!FFmpeg.isAvailable()) throw new IOException("FFmpeg not available in the helper");
            Uri inUri = in.getParcelable(HelperContract.KEY_IN);
            Uri outUri = in.getParcelable(HelperContract.KEY_OUT);
            if (inUri == null || outUri == null) throw new IOException("missing file");
            long start = Math.max(0, in.getLong(HelperContract.KEY_START_MS, 0));
            long end = in.getLong(HelperContract.KEY_END_MS, -1);
            String mode = in.getString(HelperContract.KEY_MODE, "copy");
            String ext = in.getString(HelperContract.KEY_OUT_EXT, "mp4");

            String input = FFmpeg.safRead(this, inUri);
            if (input == null) {
                copied = MediaProcessor.newTempFile(this, "cutin");
                try (InputStream is = getContentResolver().openInputStream(inUri);
                     OutputStream os = new FileOutputStream(copied)) {
                    if (is == null) throw new IOException("cannot read input");
                    copy(is, os);
                }
                input = copied.getAbsolutePath();
            }
            result = new File(getCacheDir(), "cut_" + System.currentTimeMillis() + "." + ext);

            java.util.List<String> a = new java.util.ArrayList<>();
            a.add("-y");
            a.add("-ss"); a.add(String.format(java.util.Locale.US, "%.3f", start / 1000.0));
            a.add("-i"); a.add(input);
            if (end > start) {
                a.add("-t"); a.add(String.format(java.util.Locale.US, "%.3f", (end - start) / 1000.0));
            }
            switch (mode) {
                case "mp3":
                    a.add("-vn"); a.add("-map"); a.add("0:a:0");
                    a.add("-c:a"); a.add("libmp3lame"); a.add("-q:a"); a.add("2");
                    break;
                case "exact":
                    a.add("-map"); a.add("0:v:0?"); a.add("-map"); a.add("0:a?");
                    a.add("-c:v"); a.add("libx264"); a.add("-preset"); a.add("veryfast"); a.add("-crf"); a.add("20");
                    a.add("-pix_fmt"); a.add("yuv420p");
                    a.add("-c:a"); a.add("aac"); a.add("-b:a"); a.add("192k");
                    a.add("-movflags"); a.add("+faststart");
                    break;
                default:
                    a.add("-map"); a.add("0:v?"); a.add("-map"); a.add("0:a?");
                    if (ext.equals("mkv")) { a.add("-map"); a.add("0:s?"); }
                    a.add("-c"); a.add("copy");
                    a.add("-avoid_negative_ts"); a.add("make_zero");
                    break;
            }
            a.add(result.getAbsolutePath());
            boolean ok = FFmpeg.run(a.toArray(new String[0]));
            if (!ok && mode.equals("mp3")) {
                // some builds have no LAME: fall back to AAC in an .m4a-compatible stream
                throw new IOException("MP3 encoder failed");
            }
            if (!ok || !result.exists() || result.length() == 0) throw new IOException("FFmpeg failed");
            try (InputStream is = new FileInputStream(result);
                 OutputStream os = getContentResolver().openOutputStream(outUri, "wt")) {
                if (os == null) throw new IOException("cannot write output");
                copy(is, os);
            }
            out.putBoolean(HelperContract.KEY_OK, true);
            out.putLong(HelperContract.KEY_FINAL_SIZE, result.length());
            Stats.increment(this);
            Stats.addJob(this, "Next Player " + mode + " " + MediaProcessor.size(result.length()));
        } catch (Throwable t) {
            Log.w(TAG, "cut failed", t);
            out.putString(HelperContract.KEY_ERROR, String.valueOf(t.getMessage()));
            Stats.addJob(this, "FAILED cut: " + t.getMessage());
        } finally {
            if (copied != null) //noinspection ResultOfMethodCallIgnored
                copied.delete();
            if (result != null) //noinspection ResultOfMethodCallIgnored
                result.delete();
        }
        Message m = Message.obtain(null, HelperContract.MSG_CUT_RESULT);
        m.setData(out);
        send(reply, m);
    }

    private static void send(Messenger to, Message m) {
        if (to == null) return;
        try {
            to.send(m);
        } catch (RemoteException e) {
            Log.w(TAG, "app went away before the answer", e);
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
    }
}
