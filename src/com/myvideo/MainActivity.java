package com.myvideo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 主框架：首页（输入网址 + 常用站点） / 我的（记录、下载、设置）
 */
public class MainActivity extends Activity implements JsBridge.Listener {

    private static final int TAB_HOME = 0;
    private static final int TAB_MINE = 1;

    private static final int SUB_NONE = 0;
    private static final int SUB_HISTORY = 1;
    private static final int SUB_DOWNLOADS = 2;
    private static final int SUB_SETTINGS = 3;
    private static final int GRID_COLS = 4;

    private int tab = TAB_HOME;
    private int sub = SUB_NONE;

    private View[] pages;
    private View subWrap;
    private LinearLayout recentBox;
    private EditText etUrl;

    private ListView listHistory;
    private ListView listDl;
    private View emptyHistory;
    private View emptyDl;
    private HistoryAdapter historyAdapter;
    private DlAdapter dlAdapter;

    private final List<Store.Item> history = new ArrayList<Store.Item>();
    private final List<Object> dlRows = new ArrayList<Object>();
    private final List<FileItem> files = new ArrayList<FileItem>();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (sub == SUB_DOWNLOADS && dlAdapter != null) {
                dlAdapter.notifyDataSetChanged();
                handler.postDelayed(this, 700);
            }
        }
    };

    public static class FileItem {
        public String name;
        public long size;
        public Uri uri;
        public String path;
        public long time;
    }

    public static class Section {
        public String title;

        Section(String t) {
            title = t;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        pages = new View[]{findViewById(R.id.pageHome), findViewById(R.id.pageMine)};
        subWrap = findViewById(R.id.subWrap);
        recentBox = findViewById(R.id.recentBox);
        etUrl = findViewById(R.id.etUrl);

        findViewById(R.id.navHome).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sub != SUB_NONE) {
                    closeSub();
                }
                switchTab(TAB_HOME);
            }
        });
        findViewById(R.id.navMine).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (sub != SUB_NONE) {
                    closeSub();
                }
                switchTab(TAB_MINE);
            }
        });

        bindHome();
        bindMine();
        bindHistory();
        bindDownloads();
        bindSettings();
        switchTab(TAB_HOME);

        requestNotiPermission();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null || intent.getData() == null) {
            return;
        }
        String url = intent.getData().toString();
        if (url.startsWith("http")) {
            openWeb(url);
        }
    }

    private void requestNotiPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 10);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshMine();
        reloadHistory();
        if (sub == SUB_DOWNLOADS) {
            reloadDownloads();
        }
        buildRecent();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void switchTab(int which) {
        tab = which;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == which ? View.VISIBLE : View.GONE);
        }
        findViewById(R.id.navHome).setSelected(which == TAB_HOME);
        findViewById(R.id.navMine).setSelected(which == TAB_MINE);
        if (which == TAB_HOME) {
            buildRecent();
        } else {
            refreshMine();
        }
    }

    /* ---------------- 首页 ---------------- */

    private void bindHome() {
        etUrl.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                openFromInput();
                return true;
            }
        });
        findViewById(R.id.btnOpen).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openFromInput();
            }
        });
    }

    private void openFromInput() {
        String url = Util.normalizeUrl(etUrl.getText().toString());
        if (url.length() < 5) {
            Util.toast(this, "先输入网址");
            return;
        }
        hideKeyboard();
        Store.setLastSite(this, etUrl.getText().toString().trim());
        openWeb(url);
    }

    public void openWeb(String url) {
        Intent i = new Intent(this, WebActivity.class);
        i.putExtra(WebActivity.EXTRA_URL, url);
        startActivity(i);
    }

    private void hideKeyboard() {
        try {
            ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(etUrl.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    private void buildRecent() {
        if (recentBox == null) {
            return;
        }
        recentBox.removeAllViews();
        List<Store.Site> sites = Store.sites(this);
        LayoutInflater inflater = LayoutInflater.from(this);
        LinearLayout row = null;
        int col = 0;
        for (final Store.Site site : sites) {
            if (col == 0) {
                row = newGridRow();
                recentBox.addView(row);
            }
            View cell = inflater.inflate(R.layout.item_grid, row, false);
            TextView letter = cell.findViewById(R.id.tvGridLetter);
            TextView name = cell.findViewById(R.id.tvGridName);
            String h = site.host == null ? "" : site.host;
            letter.setText(initialOf(h));
            name.setText(site.title == null || site.title.length() == 0 ? h : site.title);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openWeb("https://" + site.host);
                }
            });
            cell.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    confirmRemoveSite(site);
                    return true;
                }
            });
            row.addView(cell, gridCellParams());
            col = (col + 1) % GRID_COLS;
        }
        if (col == 0) {
            row = newGridRow();
            recentBox.addView(row);
        }
        View add = inflater.inflate(R.layout.item_grid, row, false);
        ((TextView) add.findViewById(R.id.tvGridLetter)).setText("+");
        ((TextView) add.findViewById(R.id.tvGridName)).setText("添加");
        add.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddSiteDialog();
            }
        });
        row.addView(add, gridCellParams());

        if (sites.isEmpty()) {
            TextView tip = new TextView(this);
            tip.setText("输入网址开始浏览，访问过的站点会自动出现在这里");
            tip.setTextSize(12);
            tip.setTextColor(getResources().getColor(R.color.text3));
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
            tp.topMargin = Util.dp(this, 12);
            tip.setGravity(Gravity.CENTER_HORIZONTAL);
            recentBox.addView(tip, tp);
        }
    }

    private LinearLayout newGridRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private LinearLayout.LayoutParams gridCellParams() {
        return new LinearLayout.LayoutParams(0, -2, 1f);
    }

    private String initialOf(String host) {
        if (host == null || host.length() == 0) {
            return "·";
        }
        String h = host.startsWith("www.") ? host.substring(4) : host;
        if (h.length() == 0) {
            return "·";
        }
        return h.substring(0, 1).toUpperCase();
    }

    private void showAddSiteDialog() {
        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setTextSize(14);
        et.setHint("输入网址，如 example.com");
        int pad = Util.dp(this, 16);
        et.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("打开网址")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("打开", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String u = Util.normalizeUrl(et.getText().toString());
                        if (u.length() < 5) {
                            Util.toast(MainActivity.this, "网址不对");
                            return;
                        }
                        openWeb(u);
                    }
                }).show();
    }

    private void confirmRemoveSite(final Store.Site site) {
        new AlertDialog.Builder(this)
                .setTitle("移除站点")
                .setMessage(site.host)
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Store.removeSite(MainActivity.this, site.host);
                        buildRecent();
                    }
                }).show();
    }

    /* ---------------- 我的 ---------------- */

    private void bindMine() {
        findViewById(R.id.rowMineHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSub(SUB_HISTORY);
            }
        });
        findViewById(R.id.rowMineDownloads).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSub(SUB_DOWNLOADS);
            }
        });
        findViewById(R.id.rowMineSettings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSub(SUB_SETTINGS);
            }
        });
        refreshMine();
    }

    private void refreshMine() {
        if (findViewById(R.id.tvMineHistorySub) == null) {
            return;
        }
        List<Store.Item> h = Store.history(this);
        ((TextView) findViewById(R.id.tvMineHistorySub)).setText(h.isEmpty() ? "还没有记录" : ("最近 " + h.size() + " 条"));
        int running = DlManager.runningCount();
        ((TextView) findViewById(R.id.tvMineDlSub)).setText(running > 0 ? ("正在下载 " + running + " 个") : "已下载的视频都在这里");
        String[] themes = {"跟随系统", "浅色", "深色"};
        ((TextView) findViewById(R.id.tvMineSetSub)).setText("下载与外观 · " + themes[Store.getTheme(this)]);
    }

    private void openSub(int which) {
        sub = which;
        subWrap.setVisibility(View.VISIBLE);
        findViewById(R.id.pageHistory).setVisibility(which == SUB_HISTORY ? View.VISIBLE : View.GONE);
        findViewById(R.id.pageDownloads).setVisibility(which == SUB_DOWNLOADS ? View.VISIBLE : View.GONE);
        findViewById(R.id.pageSettings).setVisibility(which == SUB_SETTINGS ? View.VISIBLE : View.GONE);
        if (which == SUB_HISTORY) {
            reloadHistory();
        } else if (which == SUB_DOWNLOADS) {
            reloadDownloads();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        } else {
            syncSettings();
        }
    }

    private void closeSub() {
        sub = SUB_NONE;
        subWrap.setVisibility(View.GONE);
        handler.removeCallbacks(ticker);
        refreshMine();
    }

    @Override
    public void onBackPressed() {
        if (sub != SUB_NONE) {
            closeSub();
            return;
        }
        if (tab != TAB_HOME) {
            switchTab(TAB_HOME);
            return;
        }
        super.onBackPressed();
    }

    /* ---------------- 播放记录 ---------------- */

    private void bindHistory() {
        listHistory = findViewById(R.id.listHistory);
        emptyHistory = findViewById(R.id.emptyHistory);
        historyAdapter = new HistoryAdapter();
        listHistory.setAdapter(historyAdapter);
        findViewById(R.id.btnBackHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSub();
            }
        });
        findViewById(R.id.btnClear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearHistory();
            }
        });
        listHistory.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Store.Item it = history.get(position);
                openWeb(it.url);
            }
        });
    }

    private void reloadHistory() {
        history.clear();
        history.addAll(Store.history(this));
        if (historyAdapter != null) {
            historyAdapter.notifyDataSetChanged();
        }
        if (emptyHistory != null) {
            emptyHistory.setVisibility(history.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    private void confirmClearHistory() {
        new AlertDialog.Builder(this)
                .setTitle("清空播放记录")
                .setMessage("会删除全部 " + history.size() + " 条记录，不可恢复。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清空", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        Store.clearHistory(MainActivity.this);
                        reloadHistory();
                        refreshMine();
                    }
                }).show();
    }

    private class HistoryAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return history.size();
        }

        @Override
        public Object getItem(int position) {
            return history.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_history, parent, false);
            }
            final Store.Item it = history.get(position);
            TextView title = v.findViewById(R.id.tvTitle);
            TextView subText = v.findViewById(R.id.tvSub);
            TextView pos = v.findViewById(R.id.tvPos);
            ProgressBar pb = v.findViewById(R.id.pbProgress);

            title.setText(it.title == null || it.title.length() == 0 ? it.url : it.title);
            subText.setText(Util.host(it.url));
            if (it.dur > 0) {
                int pct = (int) Math.min(100, it.pos * 100 / it.dur);
                pb.setVisibility(View.VISIBLE);
                pb.setProgress(pct);
                pos.setVisibility(View.VISIBLE);
                pos.setText("看至 " + Util.fmtTime(it.pos) + " / " + Util.fmtTime(it.dur));
            } else {
                pb.setVisibility(View.GONE);
                pos.setVisibility(View.GONE);
            }
            v.findViewById(R.id.btnDelete).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    Store.removeHistory(MainActivity.this, it.url);
                    reloadHistory();
                }
            });
            return v;
        }
    }

    /* ---------------- 下载管理 ---------------- */

    private void bindDownloads() {
        listDl = findViewById(R.id.listDl);
        emptyDl = findViewById(R.id.emptyDl);
        dlAdapter = new DlAdapter();
        listDl.setAdapter(dlAdapter);
        findViewById(R.id.btnBackDownloads).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSub();
            }
        });
    }

    private void reloadDownloads() {
        dlRows.clear();
        files.clear();

        List<DlManager.Task> tasks = DlManager.list();
        if (!tasks.isEmpty()) {
            dlRows.add(new Section("下载任务"));
            dlRows.addAll(tasks);
        }

        scanFiles();
        if (!files.isEmpty()) {
            dlRows.add(new Section("已下载（" + files.size() + "）"));
            dlRows.addAll(files);
        }
        if (dlAdapter != null) {
            dlAdapter.notifyDataSetChanged();
        }
        if (emptyDl != null) {
            emptyDl.setVisibility(dlRows.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    /** 扫下载目录：29+ 走 MediaStore，老系统直接列目录 */
    private void scanFiles() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                queryMediaStore(MediaStore.Downloads.EXTERNAL_CONTENT_URI);
                queryMediaStore(MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
            } else {
                File a = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), DownloadService.DIR);
                File b = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), DownloadService.DIR);
                scanDir(a);
                scanDir(b);
            }
        } catch (Exception ignored) {
        }
    }

    private void queryMediaStore(Uri collection) {
        String[] projection = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.RELATIVE_PATH};
        Cursor c = null;
        try {
            c = getContentResolver().query(collection, projection, null, null,
                    MediaStore.MediaColumns.DATE_ADDED + " DESC");
            if (c == null) {
                return;
            }
            int nameIdx = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
            int sizeIdx = c.getColumnIndex(MediaStore.MediaColumns.SIZE);
            int timeIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED);
            int pathIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH);
            int limit = 0;
            while (c.moveToNext() && limit < 200) {
                String path = pathIdx >= 0 ? c.getString(pathIdx) : "";
                if (path == null || !path.contains(DownloadService.DIR)) {
                    continue;
                }
                FileItem f = new FileItem();
                f.name = c.getString(nameIdx);
                f.size = c.getLong(sizeIdx);
                f.time = c.getLong(timeIdx) * 1000;
                f.uri = ContentUris.withAppendedId(collection, c.getLong(c.getColumnIndex(MediaStore.MediaColumns._ID)));
                files.add(f);
                limit++;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) {
                c.close();
            }
        }
    }

    private void scanDir(File dir) {
        File[] arr = dir.listFiles();
        if (arr == null) {
            return;
        }
        for (File f : arr) {
            if (!f.isFile()) {
                continue;
            }
            String n = f.getName().toLowerCase();
            if (!(n.endsWith(".mp4") || n.endsWith(".ts") || n.endsWith(".mkv") || n.endsWith(".flv")
                    || n.endsWith(".webm") || n.endsWith(".mp3") || n.endsWith(".m4a"))) {
                continue;
            }
            FileItem item = new FileItem();
            item.name = f.getName();
            item.size = f.length();
            item.time = f.lastModified();
            item.path = f.getAbsolutePath();
            files.add(item);
            if (files.size() >= 200) {
                return;
            }
        }
    }

    private class DlAdapter extends BaseAdapter {
        private static final int TYPE_SECTION = 0;
        private static final int TYPE_TASK = 1;
        private static final int TYPE_FILE = 2;

        @Override
        public int getCount() {
            return dlRows.size();
        }

        @Override
        public Object getItem(int position) {
            return dlRows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 3;
        }

        @Override
        public int getItemViewType(int position) {
            Object o = dlRows.get(position);
            if (o instanceof Section) {
                return TYPE_SECTION;
            }
            if (o instanceof DlManager.Task) {
                return TYPE_TASK;
            }
            return TYPE_FILE;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Object o = dlRows.get(position);
            LayoutInflater inf = LayoutInflater.from(MainActivity.this);
            if (o instanceof Section) {
                View v = convertView;
                if (v == null || v.findViewById(R.id.tvSub) != null) {
                    v = inf.inflate(R.layout.item_section, parent, false);
                }
                ((TextView) v.findViewById(R.id.tvTitle)).setText(((Section) o).title);
                return v;
            }
            if (o instanceof DlManager.Task) {
                final DlManager.Task t = (DlManager.Task) o;
                View v = convertView;
                if (v == null || v.findViewById(R.id.tvTaskName) == null) {
                    v = inf.inflate(R.layout.item_task, parent, false);
                }
                ((TextView) v.findViewById(R.id.tvTaskName)).setText(t.name);
                ((TextView) v.findViewById(R.id.tvTaskMeta)).setText(t.progressText());
                ProgressBar pb = v.findViewById(R.id.pbTask);
                pb.setProgress(t.progressValue());
                ImageView pause = v.findViewById(R.id.btnTaskPause);
                pause.setVisibility(t.state == DlManager.FAILED || t.state == DlManager.DONE ? View.GONE : View.VISIBLE);
                pause.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        if (t.isPaused()) {
                            t.resume();
                        } else {
                            t.pause();
                        }
                        notifyDataSetChanged();
                    }
                });
                v.findViewById(R.id.btnTaskCancel).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("取消下载")
                                .setMessage("未下载完的部分会删除\n" + t.name)
                                .setNegativeButton("继续下载", null)
                                .setPositiveButton("取消下载", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d, int w) {
                                        t.cancel();
                                        reloadDownloads();
                                    }
                                }).show();
                    }
                });
                return v;
            }

            final FileItem f = (FileItem) o;
            View v = convertView;
            if (v == null || v.findViewById(R.id.tvName) == null) {
                v = inf.inflate(R.layout.item_file, parent, false);
            }
            ((TextView) v.findViewById(R.id.tvName)).setText(f.name);
            String meta = sizeText(f.size);
            if (f.time > 0) {
                meta += " · " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(f.time));
            }
            ((TextView) v.findViewById(R.id.tvMeta)).setText(meta);
            v.findViewById(R.id.btnDeleteFile).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    confirmDeleteFile(f);
                }
            });
            v.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    playLocal(f);
                }
            });
            return v;
        }
    }

    private String sizeText(long bytes) {
        if (bytes > 1024L * 1024 * 1024) {
            return String.format(Locale.getDefault(), "%.2fGB", bytes / 1024.0 / 1024 / 1024);
        }
        if (bytes > 1024L * 1024) {
            return String.format(Locale.getDefault(), "%.1fMB", bytes / 1024.0 / 1024);
        }
        return (bytes / 1024) + "KB";
    }

    private void playLocal(FileItem f) {
        Intent i = new Intent(this, LocalPlayerActivity.class);
        if (f.uri != null) {
            i.putExtra(LocalPlayerActivity.EXTRA_URI, f.uri.toString());
        } else {
            i.putExtra(LocalPlayerActivity.EXTRA_URI, "file://" + f.path);
        }
        i.putExtra(LocalPlayerActivity.EXTRA_NAME, f.name);
        startActivity(i);
    }

    private void confirmDeleteFile(final FileItem f) {
        new AlertDialog.Builder(this)
                .setTitle("删除文件")
                .setMessage(f.name)
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        try {
                            if (f.uri != null) {
                                getContentResolver().delete(f.uri, null, null);
                            } else if (f.path != null) {
                                new File(f.path).delete();
                            }
                        } catch (Exception e) {
                            Util.toast(MainActivity.this, "删除失败");
                        }
                        reloadDownloads();
                    }
                }).show();
    }

    /* ---------------- 设置 ---------------- */

    private void bindSettings() {
        findViewById(R.id.btnBackSettings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSub();
            }
        });
        android.widget.Switch wifi = findViewById(R.id.swWifiOnly);
        wifi.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                Store.setWifiOnly(MainActivity.this, checked);
            }
        });
        findViewById(R.id.rowDlDir).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDlDirDialog();
            }
        });
        findViewById(R.id.rowTheme).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showThemeDialog();
            }
        });
        findViewById(R.id.rowClearHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmClearHistory();
            }
        });
        findViewById(R.id.rowAbout).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("关于")
                        .setMessage("轻浏览 · 定制浏览器\n\n版本 " + versionName()
                                + "\n下载目录：" + dlDirText()
                                + "\n\n支持 m3u8 / mp4 在线播放与下载，嗅探到视频会在页面底部提示。")
                        .setPositiveButton("好", null).show();
            }
        });
    }

    private void syncSettings() {
        android.widget.Switch wifi = findViewById(R.id.swWifiOnly);
        wifi.setChecked(Store.isWifiOnly(this));
        ((TextView) findViewById(R.id.tvDlDir)).setText(dlDirText());
        String[] themes = {"跟随系统", "浅色", "深色"};
        ((TextView) findViewById(R.id.tvTheme)).setText(themes[Store.getTheme(this)]);
    }

    private String dlDirText() {
        String tree = Store.getDlTreeName(this);
        if (tree != null && tree.length() > 0) {
            return tree;
        }
        return Store.getDlDir(this) == 0 ? "Download/" + DownloadService.DIR : "Movies/" + DownloadService.DIR;
    }

    private void showDlDirDialog() {
        final String[] items = {"手机存储/Download/" + DownloadService.DIR, "手机存储/Movies/" + DownloadService.DIR, "自选文件夹"};
        new AlertDialog.Builder(this)
                .setTitle("默认下载位置")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 2) {
                            pickTree();
                        } else {
                            Store.setDlDir(MainActivity.this, which);
                            Store.setDlTree(MainActivity.this, "");
                            Store.setDlTreeName(MainActivity.this, "");
                            syncSettings();
                        }
                    }
                }).show();
    }

    private void pickTree() {
        if (Build.VERSION.SDK_INT < 21) {
            Util.toast(this, "系统版本不支持");
            return;
        }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(i, 1001);
        } catch (Exception e) {
            Util.toast(this, "没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1001 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri tree = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
            Store.setDlTree(this, tree.toString());
            Store.setDlTreeName(this, tree.getLastPathSegment());
            syncSettings();
        }
    }

    private void showThemeDialog() {
        final String[] items = {"跟随系统", "浅色", "深色"};
        new AlertDialog.Builder(this)
                .setTitle("系统配色")
                .setSingleChoiceItems(items, Store.getTheme(this), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Store.setTheme(MainActivity.this, which);
                        d.dismiss();
                        recreate();
                    }
                }).show();
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0";
        }
    }

    /* ---------------- 桥回调 ---------------- */

    @Override
    public void onMediaList(String json) {
    }

    @Override
    public void onToast(String msg) {
        Util.toast(this, msg);
    }
}
