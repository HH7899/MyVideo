package com.myvideo;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;

/**
 * 本地播放器（已下载的文件）：SurfaceView + MediaPlayer。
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

    private MediaPlayer mp;
    private Uri uri;
    private String name = "";
    private boolean prepared = false;
    private boolean wantPlay = true;
    private boolean dragging = false;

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

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        surface = new SurfaceView(this);
        root.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        surface.getHolder().addCallback(this);

        ViewGroup.LayoutParams full = new FrameLayout.LayoutParams(-1, -1);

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
                if (fromUser && prepared) {
                    int dur = mp.getDuration();
                    if (dur > 0) {
                        mp.seekTo(dur * progress / 1000);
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
        if (mp == null || !prepared) {
            return;
        }
        if (mp.isPlaying()) {
            mp.pause();
            wantPlay = false;
            btnPlay.setImageResource(R.drawable.ic_play);
        } else {
            mp.start();
            wantPlay = true;
            btnPlay.setImageResource(R.drawable.ic_pause);
        }
        h.removeCallbacks(hideTask);
        h.postDelayed(hideTask, 2500);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        startPlay(holder);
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

    private void startPlay(SurfaceHolder holder) {
        if (mp != null) {
            return;
        }
        try {
            File f = resolveFile();
            Log.i("MV", "startPlay uri=" + uri + " resolved=" + (f == null ? "null" : f.getAbsolutePath())
                    + (f == null ? "" : (" exists=" + f.exists() + " len=" + f.length())));
            if (f != null && (!f.exists() || f.length() <= 0)) {
                Util.toast(this, "文件已不存在或为空");
                h.postDelayed(new Runnable() {
                    @Override
                    public void run() { finish(); }
                }, 600);
                return;
            }
            mp = new MediaPlayer();
            mp.setDisplay(holder);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer player) {
                    int dur = player.getDuration();
                    prepared = true;
                    double resume = Store.resumeAt(LocalPlayerActivity.this, uri.toString());
                    if (dur > 0 && resume > 3 && resume < dur / 1000.0 - 5) {
                        player.seekTo((int) (resume * 1000));
                    }
                    tvDur.setText(Util.fmtTime(dur / 1000.0));
                    if (wantPlay) {
                        player.start();
                        btnPlay.setImageResource(R.drawable.ic_pause);
                    }
                    h.post(tick);
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer player) {
                    btnPlay.setImageResource(R.drawable.ic_play);
                    wantPlay = false;
                    Store.putHistory(LocalPlayerActivity.this, name, uri.toString(),
                            player.getDuration() / 1000.0, player.getDuration() / 1000.0);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer player, int what, int extra) {
                    Log.e("MV", "player onError what=" + what + " extra=" + extra);
                    Util.toast(LocalPlayerActivity.this, "这个文件播放不了（可能是加密分片）");
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() { finish(); }
                    }, 600);
                    return true;
                }
            });
            mp.setDataSource(this, uri);
            mp.prepareAsync();
        } catch (Exception e) {
            Log.e("MV", "setDataSource/prepare failed", e);
            Util.toast(this, "打开失败：" + e.getMessage());
            release();
            h.postDelayed(new Runnable() {
                @Override
                public void run() { finish(); }
            }, 600);
        }
    }

    private void refreshProgress() {
        if (mp == null || !prepared) {
            return;
        }
        try {
            int pos = mp.getCurrentPosition();
            int dur = mp.getDuration();
            if (dur > 0) {
                if (!dragging) {
                    seek.setProgress(pos * 1000 / dur);
                }
                tvPos.setText(Util.fmtTime(pos / 1000.0));
                tvDur.setText(Util.fmtTime(dur / 1000.0));
            }
            if (mp.isPlaying()) {
                btnPlay.setImageResource(R.drawable.ic_pause);
            }
        } catch (Exception ignored) {
        }
    }

    private void release() {
        try {
            if (mp != null && prepared) {
                Store.putHistory(this, name, uri.toString(),
                        mp.getCurrentPosition() / 1000.0, mp.getDuration() / 1000.0);
            }
        } catch (Exception ignored) {
        }
        try {
            if (mp != null) {
                mp.reset();
                mp.release();
            }
        } catch (Exception ignored) {
        }
        mp = null;
        prepared = false;
        h.removeCallbacks(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            if (mp != null && mp.isPlaying()) {
                mp.pause();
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
