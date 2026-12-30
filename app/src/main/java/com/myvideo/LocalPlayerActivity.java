package com.myvideo;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.io.File;

/**
 * 本地播放器（已下载的文件）：SurfaceView + media3 ExoPlayer。
 * 点画面显隐控制条，进度会自动记到播放记录里。
 */
public class LocalPlayerActivity extends Activity implements SurfaceHolder.Callback {

    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_NAME = "name";

    private SurfaceView surface;
    private View controls;
    private TextView tvTitle;
    private TextView tvPos;
    private TextView tvDur;
    private SeekBar seek;
    private ImageView btnPlay;

    private ExoPlayer player;
    private Uri uri;
    private String name = "";
    private String historyKey = "";
    private boolean prepared = false;
    private boolean wantPlay = true;
    private boolean dragging = false;
    private boolean finished = false;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable hideTask = new Runnable() {
        @Override
        public void run() {
            controls.setVisibility(View.GONE);
        }
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refreshProgress();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        String u = getIntent().getStringExtra(EXTRA_URI);
        if (u == null || u.length() == 0) {
            finish();
            return;
        }
        uri = Uri.parse(u);
        name = getIntent().getStringExtra(EXTRA_NAME);
        if (name == null) {
            name = "";
        }
        File resolved = resolveFile();
        historyKey = resolved != null ? resolved.getAbsolutePath() : uri.toString();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        surface.getHolder().addCallback(this);

        // 顶部标题条
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(0x99000000);
        top.setPadding(Util.dp(this, 8), Util.dp(this, 8), Util.dp(this, 12), Util.dp(this, 8));

        ImageView back = new ImageView(this);
        back.setImageResource(R.drawable.ic_back);
        back.setColorFilter(Color.WHITE);
        back.setPadding(Util.dp(this, 10), Util.dp(this, 10), Util.dp(this, 10), Util.dp(this, 10));
        top.addView(back, new LinearLayout.LayoutParams(Util.dp(this, 40), Util.dp(this, 40)));
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        tvTitle = new TextView(this);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(14);
        tvTitle.setSingleLine(true);
        tvTitle.setText(name);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f);
        top.addView(tvTitle, tlp);

        // 底部控制条
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackgroundColor(0xB3000000);
        bottom.setPadding(Util.dp(this, 14), Util.dp(this, 8), Util.dp(this, 14), Util.dp(this, 14));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        btnPlay = new ImageView(this);
        btnPlay.setImageResource(R.drawable.ic_pause);
        btnPlay.setColorFilter(Color.WHITE);
        btnPlay.setPadding(Util.dp(this, 8), Util.dp(this, 8), Util.dp(this, 8), Util.dp(this, 8));
        row.addView(btnPlay, new LinearLayout.LayoutParams(Util.dp(this, 40), Util.dp(this, 40)));
        btnPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlay();
            }
        });

        tvPos = new TextView(this);
        tvPos.setTextColor(Color.WHITE);
        tvPos.setTextSize(11);
        tvPos.setText("00:00");
        row.addView(tvPos);

        seek = new SeekBar(this);
        seek.setMax(1000);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 1f);
        slp.leftMargin = Util.dp(this, 8);
        slp.rightMargin = Util.dp(this, 8);
        row.addView(seek, slp);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && prepared && player != null) {
                    long dur = player.getDuration();
                    if (dur > 0) {
                        player.seekTo(dur * progress / 1000);
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
            }
        });

        tvDur = new TextView(this);
        tvDur.setTextColor(0xCCFFFFFF);
        tvDur.setTextSize(11);
        tvDur.setText("00:00");
        row.addView(tvDur);

        bottom.addView(row, new LinearLayout.LayoutParams(-1, -2));

        controls = new FrameLayout(this);
        root.addView(controls, new FrameLayout.LayoutParams(-1, -1));
        ((FrameLayout) controls).addView(top, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams b2 = new FrameLayout.LayoutParams(-1, -2);
        b2.gravity = Gravity.BOTTOM;
        ((FrameLayout) controls).addView(bottom, b2);

        setContentView(root);

        // 点画面切换控制条显隐
        surface.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleControls();
            }
        });

        h.postDelayed(hideTask, 3500);
    }

    private void toggleControls() {
        if (controls.getVisibility() == View.VISIBLE) {
            controls.setVisibility(View.GONE);
        } else {
            controls.setVisibility(View.VISIBLE);
            h.removeCallbacks(hideTask);
            h.postDelayed(hideTask, 3500);
        }
    }

    private void togglePlay() {
        if (player == null || !prepared) {
            return;
        }
        if (player.isPlaying()) {
            player.pause();
            wantPlay = false;
            btnPlay.setImageResource(R.drawable.ic_play);
        } else {
            player.play();
            wantPlay = true;
            btnPlay.setImageResource(R.drawable.ic_pause);
        }
        h.removeCallbacks(hideTask);
        h.postDelayed(hideTask, 2500);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        startPlay();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        release();
    }

    private File resolveFile() {
        try {
            if ("file".equals(uri.getScheme())) {
                return new File(uri.getPath());
            }
            if ("content".equals(uri.getScheme())) {
                String name = uri.getLastPathSegment();
                if (name == null) {
                    return null;
                }
                return new File(DlFiles.dir(this), Uri.decode(name));
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void startPlay() {
        if (player != null) {
            return;
        }
        try {
            File f = resolveFile();
            if (f != null && (!f.exists() || f.length() <= 0)) {
                Util.toast(this, "文件已不存在或为空");
                h.postDelayed(new Runnable() {
                    @Override
                    public void run() { finish(); }
                }, 600);
                return;
            }

            player = new ExoPlayer.Builder(this).build();
            player.setVideoSurfaceView(surface);
            player.setMediaItem(MediaItem.fromUri(uri));

            player.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY && !prepared) {
                        prepared = true;
                        long dur = player.getDuration();
                        double resume = Store.resumeAt(LocalPlayerActivity.this, historyKey);
                        if (dur > 0 && resume > 3 && resume < dur / 1000.0 - 5) {
                            player.seekTo((long) (resume * 1000));
                        }
                        tvDur.setText(Util.fmtTime(dur / 1000.0));
                        if (wantPlay) {
                            player.play();
                            btnPlay.setImageResource(R.drawable.ic_pause);
                        }
                        h.post(tick);
                    } else if (state == Player.STATE_ENDED) {
                        finished = true;
                        btnPlay.setImageResource(R.drawable.ic_play);
                        wantPlay = false;
                        long dur = player.getDuration();
                        Store.putHistory(LocalPlayerActivity.this, name, historyKey,
                                dur / 1000.0, dur / 1000.0);
                    }
                }

                @Override
                public void onPlayerError(PlaybackException error) {
                    Util.toast(LocalPlayerActivity.this, "该视频格式不支持或文件已损坏，无法播放");
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() { finish(); }
                    }, 600);
                }
            });

            player.prepare();
        } catch (Exception e) {
            Util.toast(this, "打开失败：" + e.getMessage());
            release();
            h.postDelayed(new Runnable() {
                @Override
                public void run() { finish(); }
            }, 600);
        }
    }

    private void refreshProgress() {
        if (player == null || !prepared) {
            return;
        }
        try {
            long pos = player.getCurrentPosition();
            long dur = player.getDuration();
            if (dur > 0) {
                if (!dragging) {
                    seek.setProgress((int) (pos * 1000 / dur));
                }
                tvPos.setText(Util.fmtTime(pos / 1000.0));
                tvDur.setText(Util.fmtTime(dur / 1000.0));
            }
            if (player.isPlaying()) {
                btnPlay.setImageResource(R.drawable.ic_pause);
            }
        } catch (Exception ignored) {
        }
    }

    private void release() {
        try {
            if (player != null && prepared && !finished) {
                Store.putHistory(this, name, historyKey,
                        player.getCurrentPosition() / 1000.0, player.getDuration() / 1000.0);
            }
        } catch (Exception ignored) {
        }
        try {
            if (player != null) {
                player.release();
            }
        } catch (Exception ignored) {
        }
        player = null;
        prepared = false;
        h.removeCallbacks(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (player != null && player.isPlaying()) {
                player.pause();
                wantPlay = false;
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        h.removeCallbacksAndMessages(null);
        release();
        super.onDestroy();
    }
}
