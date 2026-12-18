package cn.tvbox.living;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

@android.annotation.SuppressLint("UnsafeOptInUsageError")
public final class PlaybackActivity extends Activity implements Player.Listener {
    private static final int MINT = 0xff63e9be;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExoPlayer player;
    private SurfaceView surface;
    private LinearLayout panel;
    private TextView heading, label, status, time, keys;
    private ProgressBar progress;
    private JSONArray playlist;
    private String videoKey, title, lineName, episode;
    private int index, source, sources = 1;
    private boolean live, ready, failed, hls, autoplay = true;
    private long hideAt, saveAt;

    // One foreground player. Keep long channel lists out of the Binder transaction.
    private static File queueFile(Context context) {
        return new File(context.getCacheDir(), "playing-line.json");
    }

    public static void start(Activity from, String title, String videoKey,
                             Catalog.Line line, int index, boolean live) {
        JSONArray queue = new JSONArray();
        for (Catalog.Episode e : line.episodes) queue.put(new JSONArray().put(e.name).put(e.url));
        try (FileOutputStream out = new FileOutputStream(queueFile(from))) {
            out.write(queue.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Toast.makeText(from, "播放列表保存失败，请检查电视存储空间", Toast.LENGTH_LONG).show();
            return;
        }
        from.startActivity(new Intent(from, PlaybackActivity.class)
                .putExtra("title", title).putExtra("key", videoKey).putExtra("line", line.name)
                .putExtra("index", index).putExtra("live", live));
    }

    private static SharedPreferences history(Context context) {
        return context.getSharedPreferences("playback", MODE_PRIVATE);
    }

    public static String lastEpisode(Context context, String videoKey) {
        return history(context).getString("last/" + videoKey, "");
    }

    public static long position(Context context, String videoKey, String episodeName) {
        return history(context).getLong("at/" + videoKey + "/" + episodeName, 0);
    }

    private void save() {
        if (!ready || live || player == null) return;
        long pos = player.getPlaybackState() == Player.STATE_ENDED ? 0 : player.getCurrentPosition();
        SharedPreferences.Editor edit = history(this).edit().putString("last/" + videoKey, episode);
        String key = "at/" + videoKey + "/" + episode;
        if (pos > 0) edit.putLong(key, pos);
        else edit.remove(key);
        edit.apply();
        saveAt = SystemClock.uptimeMillis() + 15000;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        title = intent.getStringExtra("title");
        videoKey = intent.getStringExtra("key");
        lineName = intent.getStringExtra("line");
        live = intent.getBooleanExtra("live", false);
        index = state == null ? intent.getIntExtra("index", 0) : state.getInt("index");
        source = state == null ? 0 : state.getInt("source", 0);
        autoplay = state == null || state.getBoolean("autoplay", true);
        try {
            byte[] raw = new android.util.AtomicFile(queueFile(this)).readFully();
            playlist = new JSONArray(new String(raw, StandardCharsets.UTF_8));
            playlist.getJSONArray(index);
        } catch (IOException | JSONException error) {
            Toast.makeText(this, "播放列表已失效，请重新选择", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xff000000);
        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER));
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(48), dp(48), dp(48), dp(26));
        panel.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x000a101d, 0xcb0a101d, 0xff0a101d}));
        root.addView(panel, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));
        label = text(15, MINT);
        heading = text(26, 0xffffffff);
        panel.addView(label);
        panel.addView(heading);
        if (!live) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            progress.setMax(10000);
            progress.setProgressTintList(ColorStateList.valueOf(MINT));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x55ffffff));
            row.addView(progress, new LinearLayout.LayoutParams(0, dp(6), 1));
            time = text(15, 0xffffffff);
            time.setPadding(dp(16), 0, 0, 0);
            row.addView(time);
            panel.addView(row);
        }
        keys = text(15, 0xffc7d1e1);
        keys.setPadding(0, dp(10), 0, 0);
        panel.addView(keys);
        status = text(19, 0xffffffff);
        status.setPadding(dp(20), dp(11), dp(20), dp(11));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0xe60a101d);
        pill.setCornerRadius(dp(12));
        status.setBackground(pill);
        root.addView(status, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER));
        setContentView(root);
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private TextView text(int sp, int color) {
        TextView view = new TextView(this);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
    }

    @Override protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory().setUserAgent(Catalog.UA)
                .setAllowCrossProtocolRedirects(true).setConnectTimeoutMs(9000).setReadTimeoutMs(15000);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(http))
                .setAudioAttributes(AudioAttributes.DEFAULT, true).setHandleAudioBecomingNoisy(true).build();
        player.setVideoSurfaceView(surface);
        player.addListener(this);
        load(false);
        main.post(tick);
    }

    @Override protected void onPause() {
        if (player != null) {
            save();
            autoplay = player.getPlayWhenReady();
            main.removeCallbacksAndMessages(null);
            player.removeListener(this);
            player.release();
            player = null;
        }
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("index", index);
        out.putInt("source", source);
        out.putBoolean("autoplay", player == null ? autoplay : player.getPlayWhenReady());
        super.onSaveInstanceState(out);
    }

    private void load(boolean forceHls) {
        ready = failed = false;
        JSONArray item = playlist.optJSONArray(index);
        episode = item.optString(0);
        String url = item.optString(1);
        // Live channels may carry several sources joined with '#'; on-demand URLs are used as-is.
        String[] urls = live ? url.split("#") : new String[]{url};
        sources = urls.length;
        if (source >= sources || source < 0) source = 0;
        url = urls[source];
        heading.setText(live || title.equals(episode) ? episode : title + "   ·   " + episode);
        label.setText((live ? "直播   /   " : "") + lineName + "     " + (index + 1) + " / " + playlist.length()
                + (sources > 1 ? "     源 " + (source + 1) + " / " + sources : ""));
        hls = forceHls || url.toLowerCase(Locale.ROOT).contains(".m3u8");
        MediaItem.Builder media = new MediaItem.Builder().setUri(url);
        if (hls) media.setMimeType(MimeTypes.APPLICATION_M3U8);
        long start = live ? 0 : position(this, videoKey, episode);
        if (start > 0) player.setMediaItem(media.build(), start);
        else player.setMediaItem(media.build());
        player.prepare();
        player.setPlayWhenReady(autoplay);
        showPanel();
    }

    @Override public void onVideoSizeChanged(VideoSize size) {
        View root = (View) surface.getParent();
        int w = root.getWidth(), h = root.getHeight();
        if (size.height == 0 || size.width == 0 || w == 0 || h == 0) return;
        float ratio = size.width * size.pixelWidthHeightRatio / size.height;
        surface.setLayoutParams(new FrameLayout.LayoutParams(Math.min(w, Math.round(h * ratio)),
                Math.min(h, Math.round(w / ratio)), Gravity.CENTER));
    }

    @Override public void onPlaybackStateChanged(int state) {
        if (state == Player.STATE_READY && !ready) {
            ready = true;
            save();
            showPanel();
        } else if (state == Player.STATE_ENDED && !live) {
            save();
            if (index + 1 < playlist.length()) change(1);
            else showPanel();
        }
    }

    @Override public void onPlayerError(PlaybackException error) {
        // Some CMS links redirect to a playlist without a file extension.
        if (!hls && !ready && (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                || error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)) {
            load(true);
            return;
        }
        // A dead live source: try the channel's next one before giving up.
        if (live && source + 1 < sources) {
            source++;
            load(false);
            return;
        }
        save();
        failed = true;
        status.setText(switch (error.errorCode) {
            case PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接失败，请检查网络或切换线路";
            case PlaybackException.ERROR_CODE_DECODING_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "电视无法解码，请返回换线路";
            default -> live ? "频道暂时不可用，请重试或切台" : "本线路暂时不可用，请重试或返回换线路";
        });
        showPanel();
    }

    private void change(int delta) {
        int n = playlist.length(), next = index + delta;
        if (live) next = (next + n) % n;
        if (next < 0 || next >= n || next == index) return;
        save();
        index = next;
        source = 0;
        autoplay = true;
        load(false);
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (player == null) return super.onKeyDown(key, event);
        boolean first = event.getRepeatCount() == 0;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (!first) return true;
                if (failed || player.getPlaybackState() == Player.STATE_ENDED) {
                    autoplay = true;
                    load(false);
                } else if (key == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                        (key != KeyEvent.KEYCODE_MEDIA_PLAY && player.getPlayWhenReady())) {
                    player.pause();
                    save();
                } else player.play();
            }
            case KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (live && sources > 1) {
                    if (first) {
                        boolean back = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MEDIA_REWIND;
                        source = (source + (back ? sources - 1 : 1)) % sources;
                        autoplay = true;
                        load(false);
                    }
                } else if (!live && !failed && player.isCurrentMediaItemSeekable()) {
                    boolean back = key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MEDIA_REWIND;
                    long target = player.getCurrentPosition() + (back ? -15000 : 15000);
                    if (player.getDuration() > 0) target = Math.min(target, player.getDuration());
                    player.seekTo(Math.max(0, target));
                }
            }
            case KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_UP -> {
                if (first) change(-1);
            }
            case KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (first) change(1);
            }
            default -> { return super.onKeyDown(key, event); }
        }
        showPanel();
        return true;
    }

    private void showPanel() {
        hideAt = SystemClock.uptimeMillis() + 4500;
        refresh();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (SystemClock.uptimeMillis() >= saveAt && player.isPlaying()) save();
            refresh();
            main.postDelayed(this, 500);
        }
    };

    private void refresh() {
        boolean playing = player.isPlaying();
        boolean ended = player.getPlaybackState() == Player.STATE_ENDED;
        boolean visible = !playing || SystemClock.uptimeMillis() < hideAt;
        panel.setVisibility(visible ? View.VISIBLE : View.GONE);
        surface.setKeepScreenOn(player.getPlayWhenReady() && !failed && !ended);
        status.setVisibility(playing ? View.GONE : View.VISIBLE);
        if (!visible) return;
        String action = failed ? "重试" : ended ? "重播" : player.getPlayWhenReady() ? "暂停" : "继续";
        if (!failed) status.setText(ended ? "播放完毕" : player.getPlayWhenReady() ? "正在缓冲…" : "已暂停");
        keys.setText("确定  " + action + (live ? (sources > 1 ? "      ← →  换源" : "") : "      ← →  快退 / 快进 15 秒")
                + (playlist.length() < 2 ? "" : live ? "      ↑ ↓  切台" : "      ↑ ↓  上一集 / 下一集")
                + "      返回  退出播放");
        if (!live) {
            long pos = player.getCurrentPosition(), duration = player.getDuration();
            progress.setProgress(duration > 0 ? (int) (10000L * pos / duration) : 0);
            time.setText(clock(pos) + "  /  " + (duration > 0 ? clock(duration) : "--:--"));
        }
    }

    private static String clock(long ms) {
        long s = ms / 1000;
        return (s >= 3600 ? s / 3600 + ":" : "") + String.format(Locale.ROOT, "%02d:%02d", s / 60 % 60, s % 60);
    }
}
