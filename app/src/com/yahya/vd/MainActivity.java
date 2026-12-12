package com.yahya.vd;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.database.Cursor;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;

import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36";
    private static final String LATEST_API = "https://api.github.com/repos/y21uu2/video-saver/releases/latest";
    private static final String[] VJSON = {
            "https://cdn.jsdelivr.net/gh/y21uu2/video-saver@main/version.json",
            "https://raw.githubusercontent.com/y21uu2/video-saver/main/version.json",
            "https://github.com/y21uu2/video-saver/raw/main/version.json"
    };
    private static final String RELEASES_API = "https://api.github.com/repos/y21uu2/video-saver/releases?per_page=10";

    private EditText input;
    private Button go;
    private TextView status, upd;
    private ProgressBar bar;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean busy;
    private static boolean inited;
    private static volatile boolean ytdlReady;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        input = findViewById(R.id.input);
        go = findViewById(R.id.go);
        status = findViewById(R.id.status);
        bar = findViewById(R.id.bar);
        upd = findViewById(R.id.upd);

        go.setOnClickListener(v -> onGo());
        go.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(80).start();
            } else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                    || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
            }
            return false;
        });
        upd.setOnClickListener(v -> checkUpdate(true));
        findViewById(R.id.lib).setOnClickListener(v -> openLibrary());
        findViewById(R.id.ytupd).setOnClickListener(v -> updateYtdl());
        findViewById(R.id.compress).setOnClickListener(v -> pickForCompress());
        findViewById(R.id.more).setOnClickListener(v -> showMore());

        ui.postDelayed(() -> checkUpdate(false), 1500);

        Intent it = getIntent();
        if (it != null && Intent.ACTION_SEND.equals(it.getAction())) {
            String t = it.getStringExtra(Intent.EXTRA_TEXT);
            if (t != null && !t.isEmpty()) input.setText(t.trim());
        }
    }

    // ---------- entry ----------

    private void onGo() {
        String url = input.getText().toString().trim();
        if (!url.startsWith("http")) {
            say(getString(R.string.bad_link), true);
            return;
        }
        if (busy) {
            Toast.makeText(this, R.string.busy, Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 7);
            return;
        }
        if (isTikTok(url)) tiktok(url);
        else if (isYouTube(url) || url.contains("youtu.be")) youtube(url);
        else if (isDirectFile(url)) directFile(url);
        else anySite(url);
    }

    private static boolean isTikTok(String u) {
        return u.contains("tiktok.com") || u.contains("vt.tiktok") || u.contains("vm.tiktok");
    }

    private static boolean isDirectFile(String u) {
        String l = u.toLowerCase(Locale.US);
        if (l.contains(".m3u8") || l.contains(".mpd")) return false; // HLS/DASH -> yt-dlp
        return l.endsWith(".mp4") || l.endsWith(".mkv") || l.endsWith(".webm")
                || l.endsWith(".mov") || l.endsWith(".m4v") || l.endsWith(".mp3")
                || l.endsWith(".m4a") || l.endsWith(".aac") || l.endsWith(".ogg")
                || l.endsWith(".opus") || l.endsWith(".wav");
    }

    private static boolean isYouTube(String u) {
        return u.contains("youtube.com") || u.contains("youtu.be") || u.contains("youtube-nocookie.com");
    }

    private void unsupported(String url) {
        String host = "";
        try {
            host = new URL(url).getHost();
        } catch (Exception ignored) {
        }
        say("الموقع ده لسه مش مدعوم: " + host + "\nالمدعوم دلوقتي: يوتيوب وتيك توك.", true);
    }

    // ---------- tiktok ----------

    private void tiktok(final String url) {
        setBusy(true);
        say("بجيب الفيديو من تيك توك…", false);
        new Thread(() -> {
            try {
                String json = http("https://www.tikwm.com/api/?url=" + URLEncoder.encode(url, "UTF-8"), null);
                JSONObject o = new JSONObject(json);
                if (o.optInt("code", -1) != 0) {
                    throw new IOException("تيك توك رفض الطلب: " + o.optString("msg", "بدون سبب"));
                }
                JSONObject d = o.optJSONObject("data");
                if (d == null) throw new IOException("رد تيك توك فاضي.");
                String hd = d.optString("hdplay", "");
                String sd = d.optString("play", "");
                String title = d.optString("title", "tiktok");
                if (title.trim().isEmpty()) title = "tiktok";
                List<Choice> cs = new ArrayList<>();
                if (hd.startsWith("http")) cs.add(choice("أفضل جودة", hd));
                if (sd.startsWith("http")) cs.add(choice("عادي", sd));
                if (cs.isEmpty()) throw new IOException("مفيش رابط تحميل في الرد.");
                final String t2 = title;
                ui.post(() -> {
                    setBusy(false);
                    say("الفيديو: " + t2 + "\nاختار الجودة.", false);
                    pickQuality(t2, cs);
                });
            } catch (Throwable t) {
                fail(t);
            }
        }).start();
    }

    private Choice choice(String label, String url) {
        Choice c = new Choice();
        c.label = label;
        c.ext = "mp4";
        c.mime = "video/mp4";
        c.url = url;
        return c;
    }

    // ---------- youtube ----------

    private void youtube(final String url) {
        setBusy(true);
        say(getString(R.string.working), false);
        new Thread(() -> {
            try {
                if (!inited) {
                    NewPipe.init(new HttpDl());
                    inited = true;
                }
                long t0 = System.currentTimeMillis();
                StreamInfo info = StreamInfo.getInfo(url);
                long ms = System.currentTimeMillis() - t0;
                final List<Choice> cs = choices(info);
                if (cs.isEmpty()) throw new IOException("مفيش جودة متاحة للفيديو ده.");
                final String title = info.getName() == null ? "video" : info.getName();
                ui.post(() -> {
                    setBusy(false);
                    say("الفيديو: " + title + "\nالاستخراج خد " + ms + " مللي. اختار الجودة.", false);
                    pickQuality(title, cs);
                });
            } catch (Throwable t) {
                fail(t);
            }
        }).start();
    }

    private static final class Choice {
        String label, ext, mime, url;
        boolean audio;
    }

    private List<Choice> choices(StreamInfo info) {
        List<Choice> out = new ArrayList<>();
        VideoStream best = null;
        for (VideoStream v : info.getVideoStreams()) {
            if (v.getUrl() == null) continue;
            if (best == null || v.getHeight() > best.getHeight()) best = v;
        }
        if (best != null) {
            Choice c = choice("أفضل جودة (" + best.getResolution() + ")", best.getUrl());
            out.add(c);
        }
        for (VideoStream v : info.getVideoStreams()) {
            if (v.getUrl() == null || v == best) continue;
            out.add(choice(v.getResolution(), v.getUrl()));
        }
        AudioStream ab = null;
        for (AudioStream a : info.getAudioStreams()) {
            if (a.getUrl() == null) continue;
            if (ab == null || a.getAverageBitrate() > ab.getAverageBitrate()) ab = a;
        }
        if (ab != null) {
            Choice c = choice("صوت فقط (" + ab.getAverageBitrate() + "k)", ab.getUrl());
            c.ext = "m4a";
            c.mime = "audio/mp4";
            c.audio = true;
            out.add(c);
        }
        return out;
    }

    // ---------- download ----------

    private void pickQuality(final String title, final List<Choice> choices) {
        String[] labels = new String[choices.size()];
        for (int i = 0; i < choices.size(); i++) labels[i] = choices.get(i).label;
        new AlertDialog.Builder(this)
                .setTitle("اختار الجودة")
                .setItems(labels, (d, which) -> download(title, choices.get(which)))
                .setNegativeButton("إلغاء", null)
                .show();
    }

    private void download(final String title, final Choice c) {
        setBusy(true);
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        say("بنزّل… 0%", false);
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String name = safe(title) + "." + c.ext;
                conn = (HttpURLConnection) new URL(c.url).openConnection();
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Referer", "https://www.tiktok.com/");
                conn.connect();
                int code = conn.getResponseCode();
                if (code >= 400) throw new IOException("السيرفر رفض التحميل (HTTP " + code + ")");
                long total = conn.getContentLengthLong();
                InputStream in = conn.getInputStream();
                OutputStream out;
                Uri target = null;
                File file = null;
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, c.mime);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, c.audio ? "Music/VideoSaver" : "Movies/VideoSaver");
                    v.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    Uri coll = c.audio ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                            : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                    ContentResolver cr = getContentResolver();
                    target = cr.insert(coll, v);
                    if (target == null) throw new IOException("مش قادر أعمل ملف في الاستوديو");
                    out = cr.openOutputStream(target);
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            c.audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES), "VideoSaver");
                    if (!dir.exists() && !dir.mkdirs()) throw new IOException("مش قادر أعمل فولدر في الاستوديو");
                    file = new File(dir, name);
                    out = new FileOutputStream(file);
                }
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                long lastUi = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastUi > 250) {
                        lastUi = now;
                        final int pct = total > 0 ? (int) (done * 100 / total) : -1;
                        final long d = done, tt = total;
                        ui.post(() -> {
                            if (pct >= 0) bar.setProgress(pct);
                            say("بنزّل… " + (pct >= 0 ? pct + "% " : "") + mb(d) + (tt > 0 ? " من " + mb(tt) : ""), false);
                        });
                    }
                }
                out.flush();
                out.close();
                in.close();
                if (Build.VERSION.SDK_INT >= 29 && target != null) {
                    ContentValues done1 = new ContentValues();
                    done1.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    getContentResolver().update(target, done1, null, null);
                } else if (file != null) {
                    MediaScannerConnection.scanFile(this, new String[]{file.getAbsolutePath()},
                            new String[]{c.mime}, null);
                }
                final long totalBytes = done;
                ui.post(() -> {
                    setBusy(false);
                    bar.setProgress(100);
                    logDownload(name, totalBytes);
                    say("خلص. اتحفظ في الاستوديو: " + name + "\nالحجم: " + mb(totalBytes), false);
                    Toast.makeText(this, "اتحفظ في الاستوديو", Toast.LENGTH_LONG).show();
                });
            } catch (Throwable t) {
                if (conn != null) conn.disconnect();
                fail(t);
            }
        }).start();
    }


    // ---------- any other site (yt-dlp inside the app) ----------

    private void anySite(final String url) {
        setBusy(true);
        say("بجرب الموقع ده بـ yt-dlp…", false);
        new Thread(() -> {
            try {
                if (!ytdlReady) {
                    YoutubeDL.getInstance().init(getApplicationContext());
                    ytdlReady = true;
                }
                File dir = new File(getExternalFilesDir(null), "dl");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("مش قادر أعمل فولدر مؤقت");
                for (File old : dir.listFiles()) {
                    if (old.isFile()) old.delete();
                }
                YoutubeDLRequest req = new YoutubeDLRequest(url);
                req.addOption("--no-playlist");
                String low = url.toLowerCase(Locale.US);
                if (low.contains(".m3u8") || low.contains(".mpd")) {
                    req.addOption("--live-from-start");
                    req.addOption("--hls-prefer-native");
                }
                req.addOption("--no-mtime");
                req.addOption("-f", "bv*[height<=1080]+ba/b[height<=1080]/b");
                req.addOption("-o", dir.getAbsolutePath() + "/%(title).60s.%(ext)s");
                YoutubeDLResponse res = YoutubeDL.getInstance().execute(req, (progress, eta, line) -> {
                    final int pct = progress < 0 ? -1 : (int) (progress * 100);
                    ui.post(() -> {
                        bar.setVisibility(View.VISIBLE);
                        if (pct >= 0) bar.setProgress(pct);
                        say("بنزّل… " + (pct >= 0 ? pct + "%" : "") + (eta > 0 ? " · باقي " + eta + " ث" : ""), false);
                    });
                });
                File newest = null;
                File[] fs = dir.listFiles();
                if (fs != null) {
                    for (File f : fs) {
                        if (!f.isFile() || f.getName().endsWith(".part")) continue;
                        if (newest == null || f.lastModified() > newest.lastModified()) newest = f;
                    }
                }
                if (newest == null) throw new IOException("yt-dlp خلص من غير ما ينزّل ملف.");
                String nm = newest.getName();
                boolean audio = nm.endsWith(".m4a") || nm.endsWith(".mp3") || nm.endsWith(".opus");
                Uri saved = saveLocal(newest, nm, audio ? "audio/mp4" : "video/mp4", audio);
                final String fin = nm;
                final long sz = newest.length();
                newest.delete();
                ui.post(() -> {
                    setBusy(false);
                    bar.setProgress(100);
                    logDownload(fin, sz);
                    say("خلص. اتحفظ في الاستوديو: " + fin + "\nالحجم: " + mb(sz), false);
                });
            } catch (Throwable t) {
                fail(t);
            }
        }).start();
    }

    private Uri saveLocal(File src, String name, String mime, boolean audio) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, audio ? "Music/VideoSaver" : "Movies/VideoSaver");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri coll = audio ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            ContentResolver cr = getContentResolver();
            Uri target = cr.insert(coll, v);
            if (target == null) throw new IOException("مش قادر أعمل ملف في الاستوديو");
            OutputStream out = cr.openOutputStream(target);
            InputStream in = new FileInputStream(src);
            copy(in, out);
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(target, done, null, null);
            return target;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                audio ? Environment.DIRECTORY_MUSIC : Environment.DIRECTORY_MOVIES), "VideoSaver");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("مش قادر أعمل فولدر في الاستوديو");
        File f = new File(dir, name);
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(f);
        copy(in, out);
        MediaScannerConnection.scanFile(this, new String[]{f.getAbsolutePath()}, new String[]{mime}, null);
        return Uri.fromFile(f);
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
        out.close();
        in.close();
    }

    // ---------- direct file link ----------

    private void directFile(final String url) {
        setBusy(true);
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        say("بنزّل الملف مباشرة…", false);
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", UA);
                int code = c.getResponseCode();
                if (code >= 400) throw new IOException("السيرفر رفض (HTTP " + code + ")");
                long total = c.getContentLengthLong();
                String name = url.substring(url.lastIndexOf('/') + 1);
                int q = name.indexOf('?');
                if (q > 0) name = name.substring(0, q);
                if (name.isEmpty() || !name.contains(".")) name = "file_" + System.currentTimeMillis() + ".mp4";
                name = safe(name);
                boolean audio = name.toLowerCase(Locale.US).matches(".*\\.(mp3|m4a|aac|ogg|opus|wav)$");
                File tmp = new File(getCacheDir(), name);
                InputStream in = c.getInputStream();
                FileOutputStream out = new FileOutputStream(tmp);
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                long lastUi = 0;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.currentTimeMillis();
                    if (now - lastUi > 250) {
                        lastUi = now;
                        final int pct = total > 0 ? (int) (done * 100 / total) : -1;
                        final long d = done;
                        ui.post(() -> {
                            if (pct >= 0) bar.setProgress(pct);
                            say("بنزّل… " + (pct >= 0 ? pct + "% " : "") + mb(d), false);
                        });
                    }
                }
                out.close();
                in.close();
                Uri saved = saveLocal(tmp, name, audio ? "audio/mp4" : "video/mp4", audio);
                tmp.delete();
                final long sz = done;
                final String fname = name;
                ui.post(() -> {
                    setBusy(false);
                    bar.setProgress(100);
                    logDownload(fname, sz);
                    say("خلص. اتحفظ في الاستوديو: " + fname + "\nالحجم: " + mb(sz), false);
                });
            } catch (Throwable t) {
                if (c != null) c.disconnect();
                fail(t);
            }
        }).start();
    }

    // ---------- yt-dlp self update ----------

    private void updateYtdl() {
        say("بحدّث مكتبة المواقع…", false);
        new Thread(() -> {
            try {
                YoutubeDL.getInstance().init(getApplicationContext());
                YoutubeDL.UpdateStatus st = YoutubeDL.getInstance().updateYoutubeDL(getApplicationContext());
                final String v = YoutubeDL.getInstance().version(getApplicationContext());
                ui.post(() -> say("المكتبة اتحدّثت: " + st + "\nالإصدار: " + v, false));
            } catch (Throwable t) {
                fail(t);
            }
        }).start();
    }


    // ---------- compression (media3, on-device) ----------

    private void pickForCompress() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("video/*");
            startActivityForResult(i, 91);
        } catch (Throwable t) {
            fail(t);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 91 && res == RESULT_OK && data != null && data.getData() != null) {
            compress(data.getData());
        }
    }

    private void compress(final Uri uri) {
        setBusy(true);
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        say("بضغط… (ممكن ياخد دقايق على الجهاز)", false);
        try {
            final File out = new File(getCacheDir(), "compressed_" + System.currentTimeMillis() + ".mp4");
            DefaultEncoderFactory enc = new DefaultEncoderFactory.Builder(this)
                    .setRequestedVideoEncoderSettings(new VideoEncoderSettings.Builder()
                            .setBitrate(1_200_000)
                            .build())
                    .build();
            final Transformer tr = new Transformer.Builder(this)
                    .setEncoderFactory(enc)
                    .addListener(new Transformer.Listener() {
                        @Override
                        public void onCompleted(Composition composition, ExportResult result) {
                            try {
                                Uri saved = saveLocal(out, "compressed_" + System.currentTimeMillis() + ".mp4",
                                        "video/mp4", false);
                                final long sz = out.length();
                                out.delete();
                                ui.post(() -> {
                                    setBusy(false);
                                    bar.setProgress(100);
                                    say("خلص الضغط. الحجم الجديد: " + mb(sz) + "\nاتحفظ في الاستوديو.", false);
                                });
                            } catch (Throwable t) {
                                fail(t);
                            }
                        }

                        @Override
                        public void onError(Composition composition, ExportResult result, ExportException e) {
                            fail(new IOException("الضغط فشل: " + e.getMessage()));
                        }
                    })
                    .build();
            EditedMediaItem item = new EditedMediaItem.Builder(MediaItem.fromUri(uri)).build();
            tr.start(item, out.getAbsolutePath());
            final Handler h = new Handler(Looper.getMainLooper());
            Runnable poll = new Runnable() {
                @Override
                public void run() {
                    if (!busy) return;
                    try {
                        androidx.media3.transformer.ProgressHolder ph = new androidx.media3.transformer.ProgressHolder();
                        if (tr.getProgress(ph) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            bar.setProgress(ph.progress);
                            say("بضغط… " + ph.progress + "%", false);
                        }
                    } catch (Throwable ignored) {
                    }
                    h.postDelayed(this, 700);
                }
            };
            h.postDelayed(poll, 700);
        } catch (Throwable t) {
            fail(t);
        }
    }

    // ---------- update ----------

    private void checkUpdate(final boolean manual) {
        if (manual) say("بشوف فيه تحديث…", false);
        new Thread(() -> {
            int cur;
            try {
                cur = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
            } catch (Throwable t) {
                return;
            }
            String bestUrl = null, bestSha = null, bestTag = null;
            int best = 0;

            // 1) version.json from the CDNs that work in Egypt
            for (String base : VJSON) {
                try {
                    JSONObject o = new JSONObject(httpOnce(base, null, 5000));
                    int code = o.optInt("code", 0);
                    String url = o.optString("url", "");
                    if (code > best && url.startsWith("http")) {
                        best = code;
                        bestUrl = url;
                        bestSha = o.optString("sha256", "");
                        bestTag = o.optString("name", String.valueOf(code));
                    }
                    if (best > cur) break;
                } catch (Throwable ignored) {
                }
            }

            // 2) GitHub API last
            if (best <= cur) {
                try {
                    String json = http(LATEST_API, null);
                    JSONObject o = new JSONObject(json);
                    String[] hit = apkAsset(o);
                    if (hit != null) {
                        int v = versionOf(o.optString("tag_name", ""));
                        if (v > best) {
                            best = v;
                            bestUrl = hit[0];
                            bestTag = o.optString("tag_name", "");
                            bestSha = null;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            final String u2 = bestUrl, sha2 = bestSha, tag2 = bestTag;
            final int remote = best;
            if (u2 == null || remote <= cur) {
                ui.post(() -> {
                    if (manual) say("أنت على أحدث نسخة (كود " + cur + ").", false);
                    else upd.setText("في تحديث؟");
                });
                return;
            }
            ui.post(() -> {
                upd.setText("تحديث " + tag2);
                new AlertDialog.Builder(this)
                        .setTitle("فيه نسخة جديدة " + tag2)
                        .setMessage("هينزل الملف وبعدين تفتح شاشة التثبيت وتدوس تثبيت.")
                        .setPositiveButton("نزّل", (d, w) -> downloadApk(u2, sha2))
                        .setNegativeButton("بعدين", null)
                        .show();
            });
        }).start();
    }

    /** Returns {browser_download_url, asset_name} for the first .apk asset, or null. */
    private static String[] apkAsset(JSONObject release) {
        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String nm = a.optString("name", "");
            String u = a.optString("browser_download_url", "");
            if (nm.toLowerCase(Locale.US).endsWith(".apk") && u.startsWith("http")) {
                return new String[]{u, nm};
            }
        }
        return null;
    }

    private static int versionOf(String tag) {
        StringBuilder sb = new StringBuilder();
        for (char ch : tag.toCharArray()) {
            if (Character.isDigit(ch)) sb.append(ch);
            else if (sb.length() > 0) break;
        }
        try {
            String s = sb.toString();
            if (s.length() >= 3) return Integer.parseInt(s);
            if (s.length() == 2) return Integer.parseInt(s) * 10;
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private void downloadApk(final String url, final String expectSha) {
        setBusy(true);
        bar.setVisibility(View.VISIBLE);
        say("بنزّل التحديث…", false);
        new Thread(() -> {
            try {
                File f = new File(getCacheDir(), "update.apk");
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", UA);
                c.setInstanceFollowRedirects(true);
                long total = c.getContentLengthLong();
                InputStream in = c.getInputStream();
                FileOutputStream out = new FileOutputStream(f);
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    final int pct = total > 0 ? (int) (done * 100 / total) : -1;
                    if (pct >= 0) ui.post(() -> bar.setProgress(pct));
                }
                out.close();
                in.close();
                if (expectSha != null && !expectSha.isEmpty()) {
                    String got = sha256(f);
                    if (!expectSha.equalsIgnoreCase(got)) {
                        throw new IOException("الملف اللي نزل مش مطابق للبصمة. مش هثبّته. جرّب تاني.");
                    }
                }
                ui.post(() -> {
                    setBusy(false);
                    say("نزل التحديث (" + mb(f.length()) + ") ومطابق للبصمة. افتح التثبيت.", false);
                    install(f);
                });
            } catch (Throwable t) {
                fail(t);
            }
        }).start();
    }

    private void install(File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            say("لازم تسمح للتطبيق إنه يثبّت: فعّل \"تثبيت تطبيقات غير معروفة\" وبعدها دوس تحديث تاني.", true);
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        Uri u = Uri.parse("content://" + ApkProvider.AUTHORITY + "/" + apk.getName());
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(i);
    }


    // ---------- library ----------

    private void openLibrary() {
        new Thread(() -> {
            final List<String> names = new ArrayList<>();
            final List<Uri> uris = new ArrayList<>();
            try {
                collect(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        Build.VERSION.SDK_INT >= 29 ? "Movies/VideoSaver%" : "%Movies/VideoSaver%",
                        names, uris);
            } catch (Throwable ignored) {
            }
            try {
                collect(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        Build.VERSION.SDK_INT >= 29 ? "Music/VideoSaver%" : "%Music/VideoSaver%",
                        names, uris);
            } catch (Throwable ignored) {
            }
            ui.post(() -> {
                if (names.isEmpty()) {
                    say("المكتبة فاضية. أي حاجة تنزّلها بتظهر هنا.", false);
                    return;
                }
                new AlertDialog.Builder(this)
                        .setTitle("المكتبة (" + names.size() + ")")
                        .setItems(names.toArray(new String[0]), (d, w) -> {
                            try {
                                Intent i = new Intent(Intent.ACTION_VIEW);
                                i.setDataAndType(uris.get(w), "video/*");
                                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                startActivity(i);
                            } catch (Throwable t) {
                                Toast.makeText(this, "مش لاقي مشغّل فيديو", Toast.LENGTH_SHORT).show();
                            }
                        })
                        .setNegativeButton("إغلاق", null)
                        .show();
            });
        }).start();
    }

    private void collect(Uri coll, String pathArg, List<String> names, List<Uri> uris) {
        String[] proj = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE};
        String sel = Build.VERSION.SDK_INT >= 29
                ? MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"
                : MediaStore.MediaColumns.DATA + " LIKE ?";
        Cursor c = getContentResolver().query(coll, proj, sel, new String[]{pathArg},
                MediaStore.MediaColumns.DATE_ADDED + " DESC");
        if (c == null) return;
        try {
            while (c.moveToNext() && names.size() < 200) {
                long id = c.getLong(0);
                String nm = c.getString(1);
                long sz = c.getLong(2);
                names.add(nm + "  ·  " + mb(sz));
                uris.add(Uri.withAppendedPath(coll, String.valueOf(id)));
            }
        } finally {
            c.close();
        }
    }


    // ---------- history ----------

    private void logDownload(String name, long bytes) {
        try {
            android.content.SharedPreferences sp = getSharedPreferences("vs", MODE_PRIVATE);
            String prev = sp.getString("history", "");
            String line = System.currentTimeMillis() + "|" + name + "|" + bytes;
            String[] parts = (line + "\n" + prev).split("\n");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length && i < 50; i++) {
                if (!parts[i].trim().isEmpty()) sb.append(parts[i]).append("\n");
            }
            sp.edit().putString("history", sb.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void showHistory() {
        String body;
        try {
            String h = getSharedPreferences("vs", MODE_PRIVATE).getString("history", "");
            if (h.trim().isEmpty()) {
                body = "مفيش تحميلات لسه.";
            } else {
                StringBuilder sb = new StringBuilder();
                for (String line : h.split("\n")) {
                    if (line.trim().isEmpty()) continue;
                    String[] p = line.split("\\|");
                    if (p.length < 3) continue;
                    String when = android.text.format.DateFormat.format("dd/MM HH:mm",
                            Long.parseLong(p[0])).toString();
                    sb.append(when).append(" · ").append(p[1])
                            .append(" · ").append(mb(Long.parseLong(p[2]))).append("\n");
                }
                body = sb.toString();
            }
        } catch (Throwable t) {
            body = "مش قادر أقرأ السجل: " + t.getMessage();
        }
        textDialog("سجل التحميلات", body);
    }

    // ---------- more / what's new / help ----------

    private void showMore() {
        String[] items = {"سجل التحميلات", "إيه الجديد", "مساعدة وأسئلة شائعة", "عن التطبيق"};
        new AlertDialog.Builder(this)
                .setItems(items, (d, w) -> {
                    if (w == 0) showHistory();
                    else if (w == 1) textDialog("إيه الجديد",
                            "v6.0\n"
                                    + "· تحميل من أي موقع تقريبًا (yt-dlp جوه التطبيق)\n"
                                    + "· بث مباشر m3u8/HLS وتسجيله من أوله\n"
                                    + "· لينكات مباشرة لأي ملف فيديو/صوت\n"
                                    + "· ضغط الفيديو على الجهاز\n"
                                    + "· مكتبة + تحديث داخلي + تحديث مكتبة المواقع");
                    else if (w == 2) textDialog("مساعدة",
                            "· الصق لينك الفيديو واضغط حمّل.\n"
                                    + "· لو التطبيق قال «مفيش اتصال» جرّب شبكة تانية.\n"
                                    + "· لو موقع رفض، جرّب «تحديث مكتبة المواقع» الأول.\n"
                                    + "· الملفات بتتحفظ في الاستوديو → Movies/VideoSaver.\n"
                                    + "· مفيش إعلانات ومفيش تتبع، والصلاحيات ٤ بس.");
                    else textDialog("عن التطبيق",
                            "Video Saver\n"
                                    + "مجاني بالكامل، من غير اشتراك ولا حساب.\n"
                                    + "بيستخدم مكتبات مفتوحة المصدر: yt-dlp, NewPipeExtractor, media3, yt-dlp-android.");
                })
                .show();
    }

    private void textDialog(String title, String body) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(body)
                .setPositiveButton("تمام", null)
                .show();
    }

    // ---------- helpers ----------

    private String http(String url, String ua) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                return httpOnce(url, ua, attempt == 0 ? 20000 : 40000);
            } catch (IOException e) {
                last = e;
                if (attempt == 0) {
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        }
        throw last == null ? new IOException("no connection") : last;
    }

    private String httpOnce(String url, String ua, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(readMs);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", ua == null ? UA : ua);
        c.setRequestProperty("Accept", "application/json,text/plain,*/*");
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (is == null) throw new IOException("HTTP " + code);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = is.read(buf)) > 0) b.write(buf, 0, n);
        is.close();
        if (code >= 400) throw new IOException("HTTP " + code + " من السيرفر");
        return new String(b.toByteArray(), "UTF-8");
    }

    private void fail(Throwable t) {
        String msg;
        if (t instanceof SignInConfirmNotBotException) {
            msg = "يوتيوب رفض التحميل من الشبكة دي وطلب تسجيل دخول (Sign in to confirm you're not a bot).\n"
                    + "جرّب واي فاي تاني، ولو نفس الرسالة يبقى يوتيوب قافل الشبكة دي.";
        } else if (t instanceof java.net.UnknownHostException) {
            msg = "مفيش اتصال بالنت أو الموقع مش واصل. اتأكد من الشبكة وجرّب تاني.";
        } else if (t instanceof java.net.SocketTimeoutException) {
            msg = "الموقع خد وقت طويل ومردش. جرّب تاني أو جرّب شبكة تانية.";
        } else if (t instanceof java.net.ConnectException) {
            msg = "مش قادر أوصل للسيرفر. جرّب تاني.";
        } else if (t instanceof IOException) {
            msg = "التحميل وقف: " + t.getMessage();
        } else {
            msg = "حصل خطأ: " + t.getClass().getSimpleName() + " — " + t.getMessage();
        }
        final String m = msg;
        ui.post(() -> {
            setBusy(false);
            say(m, true);
        });
    }

    private void say(String s, boolean warn) {
        status.setText(s);
        status.setTextColor(getResources().getColor(warn ? R.color.warn : R.color.dim));
    }

    private void setBusy(boolean b) {
        busy = b;
        go.setEnabled(!b);
        go.setAlpha(b ? 0.5f : 1f);
    }

    private static String sha256(File f) throws IOException {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            in.close();
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("sha256 مش متاح");
        }
    }

    private static String mb(long bytes) {
        return String.format(Locale.US, "%.1f ميجا", bytes / 1048576.0);
    }

    private static String safe(String s) {
        String r = s.replaceAll("[\\\\/:*?\"<>|]", " ").replaceAll("\\s+", " ").trim();
        if (r.length() > 60) r = r.substring(0, 60).trim();
        return r.isEmpty() ? "video" : r;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] g) {
        super.onRequestPermissionsResult(code, p, g);
        if (code == 7 && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED) onGo();
    }
}
