package com.myvideo;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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

    /** 下载页多选模式 */
    private boolean selectMode = false;
    private final java.util.Set<String> selected = new java.util.HashSet<String>();
    private View barDlAction;
    private TextView tvSelectCount;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (sub != SUB_DOWNLOADS || dlAdapter == null) {
                return;
            }
            boolean busy = false;
            for (DlManager.Task t : DlManager.list()) {
                if (t.state == DlManager.RUNNING || t.state == DlManager.PAUSED) {
                    busy = true;
                    break;
                }
            }
            if (busy) {
                dlAdapter.notifyDataSetChanged();
                handler.postDelayed(this, 700);
            }
        }
    };

    public static class FileItem {
        public File file;
        public String name;
        public long size;
        public long time;
        public String path;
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
        ThemeUtil.apply(this);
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

        // 进程重启后先恢复上次未完成的下载任务
        try {
            DlManager.restore(Store.loadDlTasks(this));
        } catch (Exception ignored) {
        }

        bindHome();
        bindMine();
        bindHistory();
        bindDownloads();
        bindSettings();
        restoreState(savedInstanceState);

        requestNotiPermission();
        handleIntent(getIntent());
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("tab", tab);
        outState.putInt("sub", sub);
    }

    /** 重建 Activity（如切换配色）后恢复上次所在标签页与子页面，不跳回首页 */
    private void restoreState(Bundle b) {
        if (b != null) {
            tab = b.getInt("tab", TAB_HOME);
            sub = b.getInt("sub", SUB_NONE);
        }
        switchTab(tab);
        if (sub != SUB_NONE) {
            openSub(sub);
        }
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
        if (url != null && !url.startsWith("http://") && !url.startsWith("https://")) {
            File f = new File(url);
            if (f.exists()) {
                Intent i = new Intent(this, LocalPlayerActivity.class);
                i.putExtra(LocalPlayerActivity.EXTRA_URI, "file://" + f.getAbsolutePath());
                i.putExtra(LocalPlayerActivity.EXTRA_NAME, f.getName());
                startActivity(i);
                return;
            }
        }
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
        findViewById(R.id.rowAbout).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAbout();
            }
        });
        refreshMine();
    }

    private void refreshMine() {
        syncSettings();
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
        selectMode = false;
        selected.clear();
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
            v.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View view) {
                    new AlertDialog.Builder(MainActivity.this)
                            .setMessage("删除这条观看记录？")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                                @Override
                                public void onClick(DialogInterface d, int which) {
                                    Store.removeHistory(MainActivity.this, it.url);
                                    reloadHistory();
                                }
                            }).show();
                    return true;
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
        barDlAction = findViewById(R.id.barDlAction);
        tvSelectCount = findViewById(R.id.tvSelectCount);
        findViewById(R.id.btnBackDownloads).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (selectMode) {
                    exitSelect();
                } else {
                    closeSub();
                }
            }
        });
        findViewById(R.id.btnDlDelete).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deleteSelected();
            }
        });
        findViewById(R.id.btnDlRename).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renameSelected();
            }
        });
        findViewById(R.id.btnDlExport).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportSelected();
            }
        });
        findViewById(R.id.btnDlShare).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareSelected();
            }
        });
        refreshSelectBar();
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

    /** 扫私有下载目录（不经过 MediaStore，相册不可见） */
    private void scanFiles() {
        files.clear();
        try {
            for (File f : DlFiles.list(this)) {
                FileItem item = new FileItem();
                item.file = f;
                item.name = f.getName();
                item.size = f.length();
                item.time = f.lastModified();
                item.path = f.getAbsolutePath();
                files.add(item);
            }
        } catch (Exception ignored) {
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
                if (v == null || v.findViewById(R.id.tvTitle) == null) {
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
                ((TextView) v.findViewById(R.id.tvTaskName)).setText(t.displayName());
                TextView pctTv = v.findViewById(R.id.tvTaskPct);
                int pv = t.progressValue();
                if (t.state == DlManager.DONE) {
                    pctTv.setText("100%");
                } else if (t.state == DlManager.FAILED) {
                    pctTv.setText("--");
                } else {
                    pctTv.setText(pv + "%");
                }
                ((TextView) v.findViewById(R.id.tvTaskMeta)).setText(t.statusText());
                ProgressBar pb = v.findViewById(R.id.pbTask);
                pb.setProgress(pv);
                final String tkey = "task:" + t.id;
                final ImageView check = v.findViewById(R.id.btnCheckTask);
                final boolean ended = t.state == DlManager.FAILED || t.state == DlManager.DONE;
                final boolean isSel = selected.contains(tkey);
                check.setVisibility(selectMode ? View.VISIBLE : View.GONE);
                check.setAlpha(isSel ? 1f : 0.25f);
                v.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        if (selectMode) {
                            toggleKey(tkey);
                            return;
                        }
                        if (ended) {
                            return;
                        }
                        if (t.isPaused()) {
                            t.resume();
                        } else {
                            t.pause();
                        }
                        DownloadService.persist(MainActivity.this);
                        notifyDataSetChanged();
                    }
                });
                v.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override
                    public boolean onLongClick(View view) {
                        if (selectMode) {
                            toggleKey(tkey);
                        } else {
                            enterSelect(tkey);
                        }
                        return true;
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
            final ImageView check = v.findViewById(R.id.btnCheckFile);
            final boolean isSel = selected.contains(f.path);
            check.setVisibility(selectMode ? View.VISIBLE : View.GONE);
            check.setImageResource(R.drawable.ic_check);
            check.setAlpha(isSel ? 1f : 0.25f);
            v.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (selectMode) {
                        toggleSelect(f);
                    } else {
                        playLocal(f);
                    }
                }
            });
            v.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View view) {
                    if (selectMode) {
                        toggleSelect(f);
                    } else {
                        enterSelect(f.path);
                    }
                    return true;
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
        String local = f.file != null ? f.file.getAbsolutePath() : f.path;
        Intent i = new Intent(this, LocalPlayerActivity.class);
        i.putExtra(LocalPlayerActivity.EXTRA_URI, "file://" + local);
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
                        if (!DlFiles.delete(f.file)) {
                            Util.toast(MainActivity.this, "删除失败");
                        }
                        reloadDownloads();
                    }
                }).show();
    }

    /* ---------------- 多选模式 ---------------- */

    private void enterSelect(String path) {
        selectMode = true;
        selected.clear();
        selected.add(path);
        refreshSelectBar();
        if (dlAdapter != null) {
            dlAdapter.notifyDataSetChanged();
        }
    }

    private void toggleSelect(FileItem f) {
        if (selected.contains(f.path)) {
            selected.remove(f.path);
        } else {
            selected.add(f.path);
        }
        refreshSelectBar();
        if (dlAdapter != null) {
            dlAdapter.notifyDataSetChanged();
        }
    }

    private void toggleKey(String k) {
        if (selected.contains(k)) {
            selected.remove(k);
        } else {
            selected.add(k);
        }
        refreshSelectBar();
        if (dlAdapter != null) {
            dlAdapter.notifyDataSetChanged();
        }
    }

    private void exitSelect() {
        selectMode = false;
        selected.clear();
        refreshSelectBar();
        if (dlAdapter != null) {
            dlAdapter.notifyDataSetChanged();
        }
    }

    private void refreshSelectBar() {
        if (barDlAction == null) {
            return;
        }
        barDlAction.setVisibility(selectMode ? View.VISIBLE : View.GONE);
        if (tvSelectCount != null) {
            tvSelectCount.setText("已选 " + selected.size());
            tvSelectCount.setVisibility(selectMode ? View.VISIBLE : View.GONE);
        }
    }

    private List<FileItem> selectedFiles() {
        List<FileItem> out = new ArrayList<FileItem>();
        for (FileItem f : files) {
            if (selected.contains(f.path)) {
                out.add(f);
            }
        }
        return out;
    }

    private void deleteSelected() {
        final List<FileItem> sel = selectedFiles();
        final List<DlManager.Task> selTasks = new ArrayList<DlManager.Task>();
        for (String k : selected) {
            if (k.startsWith("task:")) {
                try {
                    DlManager.Task t = DlManager.find(Long.parseLong(k.substring(5)));
                    if (t != null) {
                        selTasks.add(t);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        if (sel.isEmpty() && selTasks.isEmpty()) {
            return;
        }
        final int total = sel.size() + selTasks.size();
        new AlertDialog.Builder(this)
                .setTitle("删除选中")
                .setMessage("删除 " + total + " 项？")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        for (FileItem f : sel) {
                            DlFiles.delete(f.file);
                        }
                        for (DlManager.Task t : selTasks) {
                            t.cancel();
                            DlManager.remove(t);
                            if (t.partPath != null) {
                                DlFiles.delete(new File(t.partPath));
                            }
                        }
                        DownloadService.persist(MainActivity.this);
                        exitSelect();
                        reloadDownloads();
                        Util.toast(MainActivity.this, "已删除 " + total + " 项");
                    }
                }).show();
    }

    private void renameSelected() {
        List<FileItem> sel = selectedFiles();
        if (sel.size() != 1) {
            Util.toast(this, "重命名请单选一个文件");
            return;
        }
        final FileItem f = sel.get(0);
        final EditText et = new EditText(this);
        et.setText(DlManager.Task.stripExt(f.name));
        new AlertDialog.Builder(this)
                .setTitle("重命名")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String n = et.getText().toString().trim();
                        if (n.length() == 0) {
                            return;
                        }
                        File nf = DlFiles.rename(f.file, n);
                        if (nf != null) {
                            reloadDownloads();
                        } else {
                            Util.toast(MainActivity.this, "重命名失败");
                        }
                    }
                }).show();
    }

    private void exportSelected() {
        List<FileItem> sel = selectedFiles();
        if (sel.isEmpty()) {
            return;
        }
        int ok = 0;
        for (FileItem f : sel) {
            if (DlFiles.exportToDownloads(this, f.file) != null) {
                ok++;
            }
        }
        Util.toast(this, "已保存到下载目录 " + ok + "/" + sel.size());
        exitSelect();
    }

    private void shareSelected() {
        List<FileItem> sel = selectedFiles();
        if (sel.isEmpty()) {
            return;
        }
        if (sel.size() > 1) {
            Util.toast(this, "一次只能分享一个文件");
            return;
        }
        try {
            Intent si = DlFiles.shareIntent(sel.get(0).file);
            startActivity(Intent.createChooser(si, "分享到"));
        } catch (Exception e) {
            Util.toast(this, "没有可用的分享应用");
        }
    }

    /* ---------------- 设置 ---------------- */

    private void bindSettings() {
        findViewById(R.id.btnBackSettings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeSub();
            }
        });
        bindSwitch(R.id.swWifiOnly, new SwitchSetter() {
            public void set(boolean v) { Store.setWifiOnly(MainActivity.this, v); }
        });
        bindSwitch(R.id.swNetTip, new SwitchSetter() {
            public void set(boolean v) { Store.setNetTip(MainActivity.this, v); }
        });
        bindSwitch(R.id.swAutoFull, new SwitchSetter() {
            public void set(boolean v) { Store.setAutoFull(MainActivity.this, v); }
        });
        bindSwitch(R.id.swHideSeek, new SwitchSetter() {
            public void set(boolean v) { Store.setHideProgress(MainActivity.this, v); }
        });
        bindSwitch(R.id.swBinge, new SwitchSetter() {
            public void set(boolean v) { Store.setBinge(MainActivity.this, v); }
        });
        findViewById(R.id.rowBinge).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBingeSecDialog();
            }
        });
        findViewById(R.id.rowDlDir).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showDlDirDialog();
            }
        });
        findViewById(R.id.rowCache).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCacheDialog();
            }
        });
        findViewById(R.id.rowTheme).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showThemeDialog();
            }
        });
    }

    private interface SwitchSetter {
        void set(boolean v);
    }

    private void bindSwitch(int id, final SwitchSetter setter) {
  android.widget.Switch sw = findViewById(id);
        if (sw == null) {
            return;
        }
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                setter.set(checked);
            }
        });
    }

    private void syncSettings() {
        android.widget.Switch wifi = findViewById(R.id.swWifiOnly);
        if (wifi != null) {
            wifi.setChecked(Store.isWifiOnly(this));
        }
        android.widget.Switch netTip = findViewById(R.id.swNetTip);
        if (netTip != null) {
            netTip.setChecked(Store.getNetTip(this));
        }
        android.widget.Switch autoFull = findViewById(R.id.swAutoFull);
        if (autoFull != null) {
            autoFull.setChecked(Store.getAutoFull(this));
        }
        android.widget.Switch hideSeek = findViewById(R.id.swHideSeek);
        if (hideSeek != null) {
            hideSeek.setChecked(Store.getHideProgress(this));
        }
        android.widget.Switch binge = findViewById(R.id.swBinge);
        if (binge != null) {
            binge.setChecked(Store.getBinge(this));
        }
        TextView dir = findViewById(R.id.tvDlDir);
        if (dir != null) {
            dir.setText(dlDirText());
        }
        TextView cache = findViewById(R.id.tvCacheSize);
        if (cache != null) {
            cache.setText(sizeText(cacheSize()));
        }
        TextView theme = findViewById(R.id.tvTheme);
        if (theme != null) {
            String[] themes = {"跟随系统", "浅色", "深色"};
            theme.setText(themes[Store.getTheme(this)]);
        }
        TextView bingeSub = findViewById(R.id.tvBingeSub);
        if (bingeSub != null) {
            bingeSub.setText("片头 " + Store.getHeadSec(this) + "s · 片尾 " + Store.getTailSec(this) + "s");
        }
    }

    private void showDlDirDialog() {
        final List<File> subs = DlFiles.subDirs(this);
        final String cur = Store.getDlSubdir(this);
        final List<String> names = new ArrayList<String>();
        final List<String> labels = new ArrayList<String>();
        names.add("");
        labels.add("根目录（我的视频）");
        for (File f : subs) {
            names.add(f.getName());
            labels.add(f.getName());
        }
        int sel = 0;
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equals(cur)) {
                sel = i;
                break;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("下载位置")
                .setSingleChoiceItems(labels.toArray(new String[0]), sel, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Store.setDlSubdir(MainActivity.this, names.get(which));
                        d.dismiss();
                        syncSettings();
                        reloadDownloads();
                    }
                })
                .setNegativeButton("新建文件夹", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        showNewSubdirDialog();
                    }
                })
                .setPositiveButton("关闭", null)
                .show();
    }

    private void showNewSubdirDialog() {
        final EditText et = new EditText(this);
        et.setHint("文件夹名称");
        new AlertDialog.Builder(this)
                .setTitle("新建文件夹")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        String name = et.getText().toString().trim();
                        if (name.length() == 0) {
                            Util.toast(MainActivity.this, "请输入文件夹名称");
                            return;
                        }
                        Store.setDlSubdir(MainActivity.this, name);
                        syncSettings();
                        reloadDownloads();
                    }
                }).show();
    }

    private void showCacheDialog() {
        final long size = cacheSize();
        new AlertDialog.Builder(this)
                .setTitle("缓存清理")
                .setMessage("当前缓存 " + sizeText(size) + "，清理后不影响已下载的视频和观看记录。")
                .setNegativeButton("取消", null)
                .setPositiveButton("清理", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        clearCache();
                        TextView cache = findViewById(R.id.tvCacheSize);
                        if (cache != null) {
                            cache.setText(sizeText(cacheSize()));
                        }
                        Util.toast(MainActivity.this, "缓存已清理");
                    }
                }).show();
    }

    private long dirSize(File f) {
        if (f == null || !f.exists()) {
            return 0;
        }
        long s = 0;
        File[] arr = f.listFiles();
        if (arr == null) {
            return f.isFile() ? f.length() : 0;
        }
        for (File x : arr) {
            s += x.isFile() ? x.length() : dirSize(x);
        }
        return s;
    }

    private long cacheSize() {
        long s = 0;
        s += dirSize(getCacheDir());
        s += dirSize(getExternalCacheDir());
        File web = new File(getFilesDir(), "WebView");
        if (web.exists()) {
            s += dirSize(web);
        }
        return s;
    }

    private void clearDir(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] arr = f.listFiles();
        if (arr == null) {
            return;
        }
        for (File x : arr) {
            if (x.isDirectory()) {
                clearDir(x);
                x.delete();
            } else {
                x.delete();
            }
        }
    }

    private void clearCache() {
        clearDir(getCacheDir());
        clearDir(getExternalCacheDir());
    }

    private String dlDirText() {
        String sub = Store.getDlSubdir(this);
        return sub == null || sub.length() == 0 ? "根目录" : sub;
    }

    private void showThemeDialog() {
        final String[] items = {"跟随系统", "浅色", "深色"};
        new AlertDialog.Builder(this)
                .setTitle("系统主题")
                .setSingleChoiceItems(items, Store.getTheme(this), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        Store.setTheme(MainActivity.this, which);
                        App.applyTheme(MainActivity.this);
                        d.dismiss();
                        // 重建当前界面以套用新配色；标签页与子页面状态由 onSaveInstanceState 保留，停留在本页
                        recreate();
                    }
                }).show();
    }

    private static final int[] HEAD_OPTS = {0, 5, 10, 15, 20, 30};
    private static final int[] TAIL_OPTS = {0, 10, 20, 30, 45, 60};

    private static String[] secLabels(int[] opts) {
        String[] out = new String[opts.length];
        for (int i = 0; i < opts.length; i++) {
            out[i] = opts[i] == 0 ? "不跳过" : opts[i] + " 秒";
        }
        return out;
    }

    private static int indexOf(int[] opts, int v) {
        for (int i = 0; i < opts.length; i++) {
            if (opts[i] == v) return i;
        }
        return 0;
    }

    private void showBingeSecDialog() {
        new AlertDialog.Builder(this)
                .setTitle("片头跳过时长")
                .setSingleChoiceItems(secLabels(HEAD_OPTS), indexOf(HEAD_OPTS, Store.getHeadSec(this)),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                Store.setHeadSec(MainActivity.this, HEAD_OPTS[w]);
                                d.dismiss();
                                showTailSecDialog();
                                syncSettings();
                            }
                        }).show();
    }

    private void showTailSecDialog() {
        new AlertDialog.Builder(this)
                .setTitle("片尾跳过时长")
                .setSingleChoiceItems(secLabels(TAIL_OPTS), indexOf(TAIL_OPTS, Store.getTailSec(this)),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                Store.setTailSec(MainActivity.this, TAIL_OPTS[w]);
                                d.dismiss();
                                syncSettings();
                            }
                        }).show();
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("我的视频")
                .setMessage("版本 " + versionName()
                        + "\n\n一款简洁的视频浏览与下载工具。\n"
                        + "· 在线播放网页视频，支持倍速、续播与追剧连播\n"
                        + "· 自动嗅探 m3u8 / mp4 / 分片视频流\n"
                        + "· 支持下载管理与缓存清理\n"
                        + "· 跟随系统深浅色，也可手动切换")
                .setPositiveButton("好", null).show();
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
