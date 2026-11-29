package com.rclam.novactl;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 直连 Nova3D 打印机 8081 接口：状态监控、暂停/停止、Z 轴控制、文件列表起印。
 * 不经过厂商云端，不需要登录，不做设备发现。
 */
public class MainActivity extends Activity {

    /** 与桌面版 NovaUploader 同代，便于两边对照。 */
    private static final String APP_VERSION = "0.9.0";
    private static final int PORT = 8081;
    private static final int POLL_MS = 3000;
    /** 连不上时退避到 10 秒，避免打印机不可用时狂刷无效连接。 */
    private static final int POLL_SLOW_MS = 10000;
    private static final int TIMEOUT_MS = 5000;
    /** 文件列表变化少，不必每轮都拉。 */
    private static final long FILE_LIST_MS = 30000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private volatile boolean running = true;
    private int pollGap = POLL_MS;
    private int failStreak = 0;
    private String lastDev = "—";
    private String devModel = "";
    private String devSn = "";
    private boolean needPrinterInfo = true;
    private long lastFileAt = 0;

    private String ip = "";
    private boolean printing = false;
    private boolean paused = false;
    private String jobId = null;

    private EditText etIp;
    private TextView tvConn, tvDev, tvPill, tvJob, tvLayers, tvTime, tvParams;
    private TextView tvHistory, tvHistoryArrow, tvZHint, tvFileHint;
    private ProgressBar pb;
    private Button btnPause, btnStop, btnHome, btnPrint, btnNotify, btnLog, btnAbout;
    private LinearLayout llFiles, llHistoryHead;
    private final List<Button> zButtons = new ArrayList<Button>();

    // ---- 日志与通知 ----
    private static final int LOG_LIMIT = 300;
    private static final int HIST_LIMIT = 200;
    private static final String CHANNEL_ID = "nova_job";
    private static final String REPO_URL = "https://github.com/Rechalliberalexmoll/nova-uploader";
    private static final int NOTIFY_ID = 1001;
    private static final int REQ_NOTIFY = 101;

    private final List<String> logs = new ArrayList<String>();
    private boolean notifyOn = true;
    /** 只在状态真正变化时记日志，避免 3 秒一次的轮询把日志刷满。 */
    private String lastConnLog = "";
    private boolean lastPrinting = false;
    private boolean lastPaused = false;
    private String lastJobName = "";

    private final List<TextView> fileRowViews = new ArrayList<TextView>();
    private final List<String> fileRowNames = new ArrayList<String>();
    private String selectedFile = null;
    private String lastFileSig = "";

    // ---------------- 生命周期 ----------------

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        SharedPreferences pref = getSharedPreferences("nova", MODE_PRIVATE);
        T.init(pref);
        setContentView(R.layout.activity_main);
        applyStaticText();

        etIp = (EditText) findViewById(R.id.etIp);
        tvConn = (TextView) findViewById(R.id.tvConn);
        tvDev = (TextView) findViewById(R.id.tvDev);
        tvPill = (TextView) findViewById(R.id.tvPill);
        tvJob = (TextView) findViewById(R.id.tvJob);
        tvLayers = (TextView) findViewById(R.id.tvLayers);
        tvTime = (TextView) findViewById(R.id.tvTime);
        tvParams = (TextView) findViewById(R.id.tvParams);
        tvHistory = (TextView) findViewById(R.id.tvHistory);
        tvHistoryArrow = (TextView) findViewById(R.id.tvHistoryArrow);
        tvZHint = (TextView) findViewById(R.id.tvZHint);
        tvFileHint = (TextView) findViewById(R.id.tvFileHint);
        pb = (ProgressBar) findViewById(R.id.pb);
        btnPause = (Button) findViewById(R.id.btnPause);
        btnStop = (Button) findViewById(R.id.btnStop);
        btnHome = (Button) findViewById(R.id.btnHome);
        btnPrint = (Button) findViewById(R.id.btnPrint);
        btnNotify = (Button) findViewById(R.id.btnNotify);
        btnLog = (Button) findViewById(R.id.btnLog);
        btnAbout = (Button) findViewById(R.id.btnAbout);
        llFiles = (LinearLayout) findViewById(R.id.llFiles);
        llHistoryHead = (LinearLayout) findViewById(R.id.llHistoryHead);

        zButtons.add((Button) findViewById(R.id.zbU0));
        zButtons.add((Button) findViewById(R.id.zbU1));
        zButtons.add((Button) findViewById(R.id.zbU2));
        zButtons.add((Button) findViewById(R.id.zbU3));
        zButtons.add((Button) findViewById(R.id.zbD0));
        zButtons.add((Button) findViewById(R.id.zbD1));
        zButtons.add((Button) findViewById(R.id.zbD2));
        zButtons.add((Button) findViewById(R.id.zbD3));

        ((TextView) findViewById(R.id.tvVer)).setText("v" + APP_VERSION);

        SharedPreferences sp = getSharedPreferences("nova", MODE_PRIVATE);
        ip = sp.getString("ip", "");
        etIp.setText(ip);
        notifyOn = sp.getBoolean("notify", true);
        updateNotifyBtn();
        addLog(T.t("应用启动 v") + APP_VERSION);
        requestNotifyPermission();

        findViewById(R.id.btnSave).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String v2 = etIp.getText().toString().trim();
                if (!v2.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
                    toast(T.t("IP 格式不正确，应形如 192.168.1.100"));
                    return;
                }
                ip = v2;
                getSharedPreferences("nova", MODE_PRIVATE).edit()
                        .putString("ip", ip).apply();
                lastFileSig = "";
                lastConnLog = "";
                addLog(T.t("打印机地址改为 ") + ip);
                toast(T.t("已保存"));
                ui.removeCallbacks(pollTick);
                ui.post(pollTick);
            }
        });

        findViewById(R.id.btnRefresh).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                // 立即重新拉取：清掉文件签名并重置轮询，不等下一个 3 秒周期
                lastFileSig = "";
                tvConn.setText(T.t("刷新中…"));
                tvConn.setTextColor(colorOf(R.color.text_dim));
                ui.removeCallbacks(pollTick);
                ui.post(pollTick);
            }
        });

        btnPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (jobId == null) return;
                fire(base() + "/job/toggle/" + jobId, paused ? T.t("继续打印") : T.t("暂停打印"));
            }
        });

        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (jobId == null) return;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(T.t("停止打印"))
                        .setMessage(T.t("将立即停止当前打印任务。\n\n停止后无法恢复，已打印的部分只能报废。\n\n确定吗？"))
                        .setPositiveButton(T.t("确定停止"), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                fire(base() + "/job/stop/" + jobId, T.t("停止打印"));
                            }
                        })
                        .setNegativeButton(T.t("取消"), null)
                        .show();
            }
        });

        // Z 轴
        final double[] steps = {0.05, 1, 10, 50};
        for (int i = 0; i < 4; i++) {
            final double v = steps[i];
            zButtons.get(i).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    moveZ(v);
                }
            });
            zButtons.get(i + 4).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View x) {
                    moveZ(-v);
                }
            });
        }

        btnHome.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (printing) {
                    toast(T.t("打印中不能归位"));
                    return;
                }
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(T.t("Z 轴归位"))
                        .setMessage(T.t("Z 轴将回到原点，移动幅度较大。\n请确认平台上方没有干涉、料槽已取下。\n\n确定归位？"))
                        .setPositiveButton(T.t("归位"), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                fire(base() + "/printer/home", T.t("Z 轴归位"));
                            }
                        })
                        .setNegativeButton(T.t("取消"), null)
                        .show();
            }
        });

        // 开始打印
        btnPrint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String f = selectedFile;
                if (f == null || printing) return;
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(T.t("开始打印"))
                        .setMessage(T.t("将对以下文件开始打印：\n\n") + f
                                + T.t("\n\n打印机会立即开始工作，确定吗？"))
                        .setPositiveButton(T.t("开始打印"), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                fire(base() + "/file/print/" + enc(f), T.t("开始打印 ") + f);
                            }
                        })
                        .setNegativeButton(T.t("取消"), null)
                        .show();
            }
        });

        // 通知开关
        btnNotify.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                notifyOn = !notifyOn;
                getSharedPreferences("nova", MODE_PRIVATE).edit()
                        .putBoolean("notify", notifyOn).apply();
                updateNotifyBtn();
                addLog(T.t(notifyOn ? "通知 开" : "通知 关"));
                if (notifyOn) requestNotifyPermission();
            }
        });

        // 日志
        btnLog.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLog();
            }
        });

        // 关于
        btnAbout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAbout();
            }
        });

        // 历史折叠
        llHistoryHead.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = tvHistory.getVisibility() != View.VISIBLE;
                tvHistory.setVisibility(show ? View.VISIBLE : View.GONE);
                tvHistoryArrow.setText(show ? "▾" : "▸");
            }
        });

        updateActionState();
        ui.post(pollTick);
    }

    @Override
    protected void onResume() {
        super.onResume();
        pollGap = POLL_MS;
        ui.removeCallbacks(pollTick);
        ui.post(pollTick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 后台时不值得 3 秒一次，降到 10 秒省电也省打印机的连接数
        pollGap = POLL_SLOW_MS;
        ui.removeCallbacks(pollTick);
        ui.postDelayed(pollTick, pollGap);
    }

    @Override
    protected void onDestroy() {
        running = false;
        ui.removeCallbacks(pollTick);
        super.onDestroy();
    }

    /** layout 里写死的中文在这里按语言覆盖一遍。 */
    private void applyStaticText() {
        setTextOf(R.id.tvZTitle, "Z 轴");
        setTextOf(R.id.tvZHmm, "单位为毫米（已实机测量），打印中自动锁定");
        setTextOf(R.id.tvFilesTitle, "文件列表");
        setTextOf(R.id.btnHome, "归位");
        setTextOf(R.id.btnPrint, "开始打印所选文件");
        setTextOf(R.id.tvFoot, "直连打印机 8081 接口，不经过云端");
        setTextOf(R.id.btnSave, "保存");
        setTextOf(R.id.btnRefresh, "刷新");
        setTextOf(R.id.btnStop, "停止打印");
        setTextOf(R.id.btnLog, "日志");
        setTextOf(R.id.btnAbout, "关于");
        setTextOf(R.id.tvHistoryTitle, "打印历史");
        try {
            etIp.setHint(T.t("打印机 IP，例如 192.168.1.100"));
        } catch (Exception ignored) {
        }
    }

    private void setTextOf(int id, String key) {
        try {
            TextView tv = (TextView) findViewById(id);
            if (tv != null) {
                tv.setText(T.t(key));
            }
        } catch (Exception ignored) {
        }
    }

    // ---------------- 日志与通知 ----------------

    private void addLog(String text) {
        String flat = text.replace('\n', ' ').replace("  ", " ").trim();
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + flat;
        synchronized (logs) {
            logs.add(line);
            while (logs.size() > LOG_LIMIT) {
                logs.remove(0);
            }
        }
    }

    private void clearLog() {
        synchronized (logs) {
            logs.clear();
        }
        addLog(T.t("日志已清空"));
    }

    private void showAbout() {
        String text = T.t("版本 v") + APP_VERSION + "\n\n"
                + T.t("Nova3D 光固化树脂打印机的第三方安卓工具。\n")
                + T.t("手机直接连接打印机自带的 8081 接口，不经过电脑，也不经过厂商云端。\n\n")
                + "github.com/Rechalliberalexmoll/nova-uploader\n\n"
                + T.t("MIT 许可　·　日志只存在内存，除打印机外不上传任何数据");
        new AlertDialog.Builder(this)
                .setTitle(T.t("关于 Nova 打印机"))
                .setMessage(text)
                .setPositiveButton(T.t("关闭"), null)
                .setNeutralButton(T.t("打开项目主页"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        openRepo();
                    }
                })
                .setNegativeButton(T.t("语言"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        showLanguagePicker();
                    }
                })
                .show();
    }

    /** 打开仓库地址；国产系统常拦截外链跳转，所以先把地址放进剪贴板。 */
    /** 选语言：存进配置后 recreate，整屏按新语言重建。 */
    private void showLanguagePicker() {
        final String[] names = {"中文", "日本語", "English"};
        final String[] codes = {"zh", "ja", "en"};
        int cur = 0;
        for (int i = 0; i < codes.length; i++) {
            if (codes[i].equals(T.lang())) {
                cur = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(T.t("语言"))
                .setSingleChoiceItems(names, cur, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        switchLang(codes[which]);
                    }
                })
                .setNegativeButton(T.t("取消"), null)
                .show();
    }

    private void switchLang(String code) {
        if (code.equals(T.lang())) {
            return;
        }
        getSharedPreferences("nova", MODE_PRIVATE).edit()
                .putString("lang", code).apply();
        recreate();
    }

    private void openRepo() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("NovaUploader", REPO_URL));
        } catch (Exception ignored) {
        }
        try {
            // 用选择器而不是直接 startActivity：国产系统会拦「链式跳转」，
            // 让用户明确点一次应用，才不会被静默拦掉
            Intent view = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(REPO_URL));
            startActivity(Intent.createChooser(view, T.t("打开项目主页")));
            addLog(T.t("已请求打开项目主页（地址同时复制到剪贴板）"));
            toast(T.t("地址已复制到剪贴板"));
        } catch (Exception e) {
            addLog(T.t("没有可用浏览器，地址已复制到剪贴板"));
            toast(T.t("地址已复制，粘贴到浏览器即可打开"));
        }
    }

    private void showLog() {
        String body;
        int count;
        synchronized (logs) {
            count = logs.size();
            if (count == 0) {
                body = T.t("暂无日志");
            } else {
                StringBuilder sb = new StringBuilder();
                for (int i = count - 1; i >= 0; i--) {
                    sb.append(logs.get(i)).append('\n');
                }
                body = sb.toString();
            }
        }
        TextView tv = new TextView(this);
        tv.setText(body);
        tv.setTextSize(11);
        tv.setTextColor(colorOf(R.color.text_dim));
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));

        ScrollView sv = new ScrollView(this);
        sv.addView(tv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        int lines = Math.min(count, 16);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(20 * lines + 26)));

        new AlertDialog.Builder(this)
                .setTitle(T.t("运行日志（") + count + T.t(" 条）"))
                .setView(sv)
                .setPositiveButton(T.t("关闭"), null)
                .setNeutralButton(T.t("清空"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        clearLog();
                    }
                })
                .show();
    }

    private void updateNotifyBtn() {
        btnNotify.setText(T.t(notifyOn ? "通知 开" : "通知 关"));
        btnNotify.setTextColor(colorOf(notifyOn ? R.color.ok : R.color.text_dim));
    }

    private void requestNotifyPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] granted) {
        super.onRequestPermissionsResult(code, perms, granted);
        if (code == REQ_NOTIFY) {
            boolean ok = granted.length > 0 && granted[0] == PackageManager.PERMISSION_GRANTED;
            addLog(ok ? T.t("通知权限已授予") : T.t("通知权限被拒绝，打印完成时不会提醒"));
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, T.t("打印任务"),
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription(T.t("打印完成提醒"));
            nm.createNotificationChannel(ch);
        }
    }

    private void notifyDone(String job) {
        if (!notifyOn) {
            addLog(T.t("通知已关闭，跳过打印完成提醒"));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            addLog(T.t("缺少通知权限，未发送提醒"));
            return;
        }
        try {
            ensureChannel();
            int pflags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class), pflags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(T.t("打印完成"))
                    .setContentText(job.length() > 0 ? job : T.t("任务已结束"))
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIFY_ID, b.build());
            addLog(T.t("已发送通知：打印完成 ") + job);
        } catch (Exception e) {
            addLog(T.t("通知发送失败：") + shortErr(e));
        }
    }

    /** 把状态变化写进日志，并在打印结束时发通知。轮询每 3 秒一次，所以必须去重。 */
    private void trackEvents(Ui u) {
        if (!u.conn.equals(lastConnLog)) {
            lastConnLog = u.conn;
            addLog(T.t("已连接").equals(u.conn) ? T.t("已连接：") + u.dev : u.conn);
        }
        if (u.printing && !lastPrinting) {
            lastJobName = u.job;
            addLog(T.t("开始打印：") + u.job);
        } else if (u.printing && u.paused && !lastPaused) {
            addLog(T.t("已暂停打印：") + lastJobName);
        } else if (u.printing && !u.paused && lastPaused) {
            addLog(T.t("已继续打印：") + lastJobName);
        } else if (!u.printing && lastPrinting) {
            addLog(T.t("打印结束：") + lastJobName);
            notifyDone(lastJobName);
        }
        lastPrinting = u.printing;
        lastPaused = u.paused;
    }

    // ---------------- 轮询 ----------------

    private final Runnable pollTick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            if (ip.length() > 0 && busy.compareAndSet(false, true)) {
                new Thread(ioTask).start();
            }
            // 先清掉排队中的自身，避免动作后 post(pollTick) 造成轮询越跑越密
            ui.removeCallbacks(this);
            ui.postDelayed(this, failStreak >= 3 ? POLL_SLOW_MS : pollGap);
        }
    };

    private final Runnable ioTask = new Runnable() {
        @Override
        public void run() {
            Ui tmp;
            try {
                tmp = fetchUi();
                failStreak = 0;
            } catch (Exception e) {
                failStreak++;
                tmp = new Ui();
                tmp.conn = T.t("连接失败：") + humanErr(e);
                tmp.connColor = colorOf(R.color.err);
                tmp.dev = ip.isEmpty() ? T.t("请先填写打印机 IP") : ip;
                // 连接断了不要清空打印状态，否则按钮会在打印中解锁
                tmp.printing = printing;
                tmp.paused = paused;
                tmp.jobId = jobId;
                tmp.pill = T.t("未连接");
                tmp.pillColor = colorOf(R.color.err);
                tmp.job = lastDev;
                tmp.files = null;
                tmp.fileSig = lastFileSig;
            } finally {
                busy.set(false);
            }
            final Ui u = tmp;
            ui.post(new Runnable() {
                @Override
                public void run() {
                    applyUi(u);
                }
            });
        }
    };

    private static class Ui {
        String conn = T.t("未连接");
        int connColor = 0;
        String dev = "—";
        String pill = T.t("未知");
        int pillColor = 0;
        String job = "—";
        String layers = "—";
        int progress = 0;
        String time = "";
        String params = "";
        String history = "—";
        boolean printing = false;
        boolean paused = false;
        String jobId = null;
        List<String> files = new ArrayList<String>();
        String fileSig = "";
    }

    private Ui fetchUi() throws Exception {
        Ui u = new Ui();
        // 型号与序列号不会变，拉到一次就不再每轮请求，减轻打印机负担
        if (needPrinterInfo) {
            String pinfo = safeGet(base() + "/setting/printerInfo");
            if (pinfo.length() > 0) {
                lastDev = prettyDev(pinfo);
                int dash = pinfo.lastIndexOf('-');
                if (dash > 0 && pinfo.length() - dash - 1 >= 6) {
                    devModel = pinfo.substring(0, dash).trim();
                    devSn = pinfo.substring(dash + 1).trim();
                } else {
                    devModel = pinfo.trim();
                }
                needPrinterInfo = false;
            }
        }
        String jobsRaw = getRetry(base() + "/job/list");

        u.conn = T.t("已连接");
        u.connColor = colorOf(R.color.ok);
        u.dev = lastDev;

        JSONArray arr = new JSONArray(jobsRaw);
        JSONObject active = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o.optBoolean("printInProgress")) {
                active = o;
                break;
            }
        }

        if (active != null) {
            int total = active.optInt("totalSlices");
            int cur = active.optInt("currentSlice");
            int pct = total > 0 ? (int) Math.round(cur * 100.0 / total) : 0;
            long elapsed = active.optLong("elapsedTime");
            double avg = active.optDouble("averageSliceTime", 0) / 1000.0;
            boolean isPaused = active.optBoolean("printPaused");

            u.printing = true;
            u.paused = isPaused;
            u.jobId = active.optString("id", null);
            u.pill = isPaused ? T.t("已暂停") : T.t("打印中");
            u.pillColor = colorOf(isPaused ? R.color.warn : R.color.accent);
            u.job = active.optString("jobName", "—");
            u.layers = T.t("层数　") + cur + " / " + total + "　（" + pct + "%）";
            u.progress = pct;
            long remainMs = (long) ((total - cur) * avg * 1000);
            String eta = "";
            if (avg > 0 && total > cur) {
                eta = T.t("　预计 ")
                        + new SimpleDateFormat("HH:mm", Locale.US)
                        .format(new Date(System.currentTimeMillis() + remainMs))
                        + T.t(" 完成");
            }
            u.time = T.t("已用 ") + dur(elapsed) + T.t("　　剩余 ")
                    + (avg > 0 ? dur(remainMs) : T.t("计算中…")) + eta;
            u.params = paramsLine(active);
        } else {
            u.printing = false;
            u.paused = false;
            u.jobId = null;
            u.pill = T.t("空闲");
            u.pillColor = colorOf(R.color.text_dim);
            JSONObject last = lastJob(arr);
            if (last != null) {
                u.job = last.optString("jobName", "—");
                int total = last.optInt("totalSlices");
                u.layers = T.t("共 ") + total + T.t(" 层");
                u.time = T.t("上次 ") + ts(last.optLong("endPrintTime")) + "　"
                        + statusCn(last.optString("status"));
                u.params = paramsLine(last);
            }
        }
        mergeHistory(arr, devModel, devSn);
        u.history = localHistoryText();

        // 文件列表：30 秒拉一次即可，起印/删除后会主动重置计时
        long now = System.currentTimeMillis();
        if (now - lastFileAt >= FILE_LIST_MS) {
            lastFileAt = now;
            try {
                String fl = get(base() + "/file/list");
                JSONArray fa = new JSONArray(fl);
                StringBuilder sig = new StringBuilder();
                for (int i = 0; i < fa.length(); i++) {
                    JSONObject o = fa.getJSONObject(i);
                    String name = o.optString("name", "");
                    String ext = o.optString("extension", "");
                    if (name.length() == 0) continue;
                    String full = ext.length() > 0 ? name + "." + ext : name;
                    u.files.add(full);
                    sig.append(full).append('|').append(o.optLong("size")).append(';');
                }
                u.fileSig = sig.toString();
            } catch (Exception ignored) {
                u.fileSig = lastFileSig;
            }
        } else {
            u.fileSig = lastFileSig;
        }
        return u;
    }

    private String paramsLine(JSONObject j) {
        double thick = j.optDouble("thickness", 0);
        long layerMs = j.optLong("layerTime", 0);
        long bottomMs = j.optLong("bottomLayersTime", 0);
        int bottomNum = j.optInt("numberOfBottomLayers", 0);
        double liftD = j.optDouble("zliftDistance", 0);
        double liftS = j.optDouble("zliftSpeed", 0);
        long curMs = j.optLong("currentSliceTime", 0);

        StringBuilder sb = new StringBuilder();
        if (thick > 0) sb.append(T.t("层高 ")).append(trim(thick)).append("mm");
        if (bottomMs > 0 || layerMs > 0) {
            if (sb.length() > 0) sb.append("　·　");
            sb.append(T.t("曝光 底层 ")).append(one(bottomMs / 1000.0)).append("s×").append(bottomNum)
                    .append(T.t("层 / 常规 ")).append(one(layerMs / 1000.0)).append("s");
        }
        if (liftD > 0 && liftS > 0) {
            if (sb.length() > 0) sb.append("　·　");
            sb.append(T.t("抬升 ")).append(trim(liftD)).append("mm @ ")
                    .append(trim(liftS)).append("mm/min");
        }
        if (curMs > 0) {
            if (sb.length() > 0) sb.append("　·　");
            sb.append(T.t("当前层 ")).append(one(curMs / 1000.0)).append("s");
        }
        return sb.toString();
    }

    /** 把固件返回的任务合并进本地历史，按 id 去重，只留最近若干条。 */
    private void mergeHistory(JSONArray jobs, String model, String sn) {
        try {
            SharedPreferences sp = getSharedPreferences("nova", MODE_PRIVATE);
            Map<String, JSONObject> byId = new LinkedHashMap<String, JSONObject>();
            JSONArray old = new JSONArray(sp.getString("history", "[]"));
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o != null && o.optString("id", "").length() > 0) {
                    byId.put(o.optString("id"), o);
                }
            }
            for (int i = 0; i < jobs.length(); i++) {
                JSONObject j = jobs.optJSONObject(i);
                if (j == null) {
                    continue;
                }
                String id = j.optString("id", "");
                if (id.length() == 0) {
                    continue;
                }
                JSONObject rec = byId.get(id);
                if (rec == null) {
                    rec = new JSONObject();
                }
                rec.put("id", id);
                rec.put("name", j.optString("jobName", ""));
                rec.put("status", j.optString("status", ""));
                rec.put("begin", j.optLong("beginPrintTime"));
                rec.put("end", j.optLong("endPrintTime"));
                rec.put("slices", j.optInt("totalSlices"));
                rec.put("elapsed", j.optLong("elapsedTime"));
                rec.put("avg", j.optLong("averageSliceTime"));
                if (model != null && model.length() > 0) {
                    rec.put("model", model);
                }
                if (sn != null && sn.length() > 0) {
                    rec.put("sn", sn);
                }
                byId.put(id, rec);
            }
            List<JSONObject> all = new ArrayList<JSONObject>(byId.values());
            Collections.sort(all, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    long x = a.optLong("begin");
                    long y = b.optLong("begin");
                    return x == y ? 0 : (y > x ? 1 : -1);
                }
            });
            JSONArray keep = new JSONArray();
            for (int i = 0; i < Math.min(all.size(), HIST_LIMIT); i++) {
                keep.put(all.get(i));
            }
            sp.edit().putString("history", keep.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 读本地历史渲染成折叠区里的文本，不依赖打印机是否还留着记录。 */
    private String localHistoryText() {
        StringBuilder sb = new StringBuilder();
        try {
            JSONArray arr = new JSONArray(
                    getSharedPreferences("nova", MODE_PRIVATE).getString("history", "[]"));
            if (arr.length() == 0) {
                return T.t("打印机上还没有任务记录");
            }
            int n = Math.min(arr.length(), 12);
            for (int i = 0; i < n; i++) {
                JSONObject o = arr.getJSONObject(i);
                long el = o.optLong("elapsed");
                sb.append(ts(o.optLong("begin")))
                        .append("  ").append(statusCn(o.optString("status", "")))
                        .append(el > 0 ? "  " + dur(el) : "")
                        .append("  ").append(o.optString("name", ""));
                if (i < n - 1) {
                    sb.append('\n');
                }
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    private String historyText(JSONArray arr) {
        List<JSONObject> list = new ArrayList<JSONObject>();
        for (int i = 0; i < arr.length(); i++) {
            try {
                list.add(arr.getJSONObject(i));
            } catch (Exception ignored) {
            }
        }
        Collections.sort(list, new Comparator<JSONObject>() {
            @Override
            public int compare(JSONObject a, JSONObject b) {
                long ta = a.optLong("endPrintTime", a.optLong("beginPrintTime", 0));
                long tb = b.optLong("endPrintTime", b.optLong("beginPrintTime", 0));
                return tb < ta ? -1 : (tb > ta ? 1 : 0);
            }
        });
        if (list.isEmpty()) return T.t("打印机上还没有任务记录");
        StringBuilder sb = new StringBuilder();
        int n = Math.min(10, list.size());
        for (int i = 0; i < n; i++) {
            JSONObject o = list.get(i);
            long ms = o.optLong("elapsedTime", 0);
            if (i > 0) sb.append("\n");
            sb.append(ts(o.optLong("endPrintTime", o.optLong("beginPrintTime", 0))))
                    .append("  ").append(pad(statusCn(o.optString("status", "")), 4))
                    .append("  ").append(pad(ms > 0 ? dur(ms) : "—", 7))
                    .append("  ").append(o.optString("jobName", "—"));
        }
        return sb.toString();
    }

    private JSONObject lastJob(JSONArray arr) {
        JSONObject best = null;
        long bt = -1;
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                long t = o.optLong("endPrintTime", o.optLong("beginPrintTime", 0));
                if (t > bt) {
                    bt = t;
                    best = o;
                }
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    private void applyUi(Ui u) {
        if (u.connColor != 0) tvConn.setTextColor(u.connColor);
        tvConn.setText(u.conn);
        tvDev.setText(u.dev);

        if (u.pillColor != 0) {
            tvPill.setBackgroundTintList(ColorStateList.valueOf(u.pillColor));
        }
        tvPill.setText(u.pill);
        tvJob.setText(u.job);
        tvLayers.setText(u.layers);
        pb.setProgress(u.progress);
        tvTime.setText(u.time);
        tvParams.setText(u.params);
        tvHistory.setText(u.history);

        printing = u.printing;
        paused = u.paused;
        jobId = u.jobId;

        trackEvents(u);

        if (!u.fileSig.equals(lastFileSig)) {
            lastFileSig = u.fileSig;
            rebuildFiles(u.files);
        }
        updateActionState();
    }

    // ---------------- 文件列表 ----------------

    private void rebuildFiles(List<String> names) {
        llFiles.removeAllViews();
        fileRowViews.clear();
        fileRowNames.clear();

        if (names.isEmpty()) {
            selectedFile = null;
            TextView t = new TextView(this);
            t.setText(T.t("打印机上没有文件"));
            t.setTextColor(colorOf(R.color.text_dim));
            t.setTextSize(12);
            t.setPadding(dp(10), dp(8), dp(10), dp(8));
            llFiles.addView(t);
            return;
        }
        if (selectedFile != null && !names.contains(selectedFile)) {
            selectedFile = null;
        }
        for (int i = 0; i < names.size(); i++) {
            final String n = names.get(i);
            TextView t = new TextView(this);
            t.setText(n);
            t.setTextSize(13);
            t.setTextColor(colorOf(n.equals(selectedFile) ? android.R.color.white : R.color.text));
            t.setPadding(dp(10), dp(10), dp(10), dp(10));
            t.setBackgroundResource(n.equals(selectedFile)
                    ? R.drawable.file_row_sel : R.drawable.file_row);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(5);
            t.setLayoutParams(lp);
            t.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectFile(n);
                }
            });
            llFiles.addView(t);
            fileRowViews.add(t);
            fileRowNames.add(n);
        }
    }

    private void selectFile(String name) {
        selectedFile = name;
        for (int i = 0; i < fileRowViews.size(); i++) {
            boolean sel = fileRowNames.get(i).equals(name);
            fileRowViews.get(i).setBackgroundResource(
                    sel ? R.drawable.file_row_sel : R.drawable.file_row);
            fileRowViews.get(i).setTextColor(
                    colorOf(sel ? android.R.color.white : R.color.text));
        }
        updateActionState();
    }

    // ---------------- 按钮状态 ----------------

    private void updateActionState() {
        btnPause.setEnabled(printing);
        btnStop.setEnabled(printing);
        btnPause.setText(T.t(paused ? "继续" : "暂停"));
        btnPause.setTextColor(colorOf(paused ? R.color.ok : R.color.text));

        boolean zOk = !printing;
        for (int i = 0; i < zButtons.size(); i++) {
            zButtons.get(i).setEnabled(zOk);
        }
        btnHome.setEnabled(zOk);
        tvZHint.setText(printing ? T.t("打印中已锁定") : "");

        btnPrint.setEnabled(!printing && selectedFile != null);
        tvFileHint.setText(printing ? T.t("打印中，不能起印")
                : (selectedFile == null ? T.t("未选择") : T.t("已选")));
    }

    // ---------------- 动作 ----------------

    private void moveZ(double v) {
        if (printing) {
            toast(T.t("打印中不能移动 Z 轴"));
            return;
        }
        String arrow = v > 0 ? "↑" : "↓";
        fire(base() + "/printer/move/" + fmtVal(v),
                T.t("Z 轴 ") + arrow + trim(Math.abs(v)));
    }

    private void fire(final String url, final String label) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 打印机不支持并发，等轮询那一轮结束再发动作请求
                long deadline = System.currentTimeMillis() + 15000;
                while (!busy.compareAndSet(false, true)) {
                    if (System.currentTimeMillis() > deadline) {
                        final String late = label + T.t(" → 打印机忙，请稍后重试");
                        addLog(late);
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                toast(late);
                            }
                        });
                        return;
                    }
                    try {
                        Thread.sleep(120);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                String msg;
                try {
                    msg = get(url);
                } catch (Exception e) {
                    msg = T.t("失败：") + humanErr(e);
                } finally {
                    busy.set(false);
                }
                final String shown = label + " → " + summarize(msg);
                addLog(shown);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(shown);
                    }
                });
                ui.post(pollTick);
            }
        }).start();
    }

    // ---------------- 网络 ----------------

    private String base() {
        return "http://" + ip + ":" + PORT;
    }

    private String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(TIMEOUT_MS);
        c.setReadTimeout(TIMEOUT_MS);
        c.setUseCaches(false);
        c.setRequestMethod("GET");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** 打印机偶发拒绝新连接，给一次重试就能恢复。 */
    private String getRetry(String url) throws Exception {
        try {
            return get(url);
        } catch (Exception first) {
            try {
                Thread.sleep(400);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            return get(url);
        }
    }

    /** 把 Socket 异常翻成人话，界面上不再出现 failed to connect to /x.x.x.x 这种原文。 */
    private String humanErr(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        String cls = e.getClass().getSimpleName();
        if (m.contains("ECONNREFUSED") || m.contains("Connection refused")) {
            return T.t("打印机拒绝连接，请确认地址正确、服务在线");
        }
        if (cls.contains("ConnectException") || m.contains("failed to connect")) {
            return T.t("连不上打印机，检查是否同一网络");
        }
        if (cls.contains("SocketTimeout") || m.contains("timed out") || m.contains("timeout")) {
            return T.t("打印机响应超时");
        }
        if (cls.contains("UnknownHost")) {
            return T.t("地址无法解析");
        }
        if (m.startsWith("HTTP ")) {
            return T.t("打印机返回 ") + m.substring(5);
        }
        String s = m.length() > 30 ? m.substring(0, 30) : m;
        return s.length() == 0 ? cls : s;
    }

    private String safeGet(String url) {
        try {
            return get(url);
        } catch (Exception e) {
            return "";
        }
    }

    private String shortErr(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        return m.length() > 40 ? m.substring(0, 40) : m;
    }

    // ---------------- 工具 ----------------

    /** /setting/printerInfo 返回 T.t("型号-序列号")，如 L3130-K40-XXXXXXXXXX。 */
    private static String prettyDev(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "—";
        String model = s;
        String sn = "";
        int i = s.lastIndexOf('-');
        if (i > 0 && s.length() - i - 1 >= 6) {
            model = s.substring(0, i);
            sn = s.substring(i + 1);
        }
        String friendly = friendlyModel(model);
        StringBuilder sb = new StringBuilder();
        sb.append(friendly != null ? friendly + "（" + model + "）" : model);
        if (sn.length() > 0) sb.append("\nSN ").append(sn);
        return sb.toString();
    }

    /** 型号代码到商品名的映射，认不出就原样显示代码。 */
    private static String friendlyModel(String model) {
        if (model == null) return null;
        String m = model.toUpperCase(Locale.US);
        if (m.startsWith("L3130")) return "Bene 4 Mono";
        return null;
    }

    private int colorOf(int res) {
        return getResources().getColor(res);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    /** 接口返回压成单行摘要：成功就显示“成功”，否则截断，避免整包 JSON 刷屏。 */
    private static String summarize(String body) {
        if (body == null) return T.t("无返回");
        String s = body.trim().replaceAll("\\s+", " ");
        if (s.length() == 0) return T.t("无返回");
        if (s.contains("\"response\":true") || s.contains("\"response\": true")) {
            return T.t("成功");
        }
        if (s.length() > 60) s = s.substring(0, 60) + "…";
        return s;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    /** 与桌面版一致：固定小数位后裁掉尾零，避免出现 1e-05 这种写法。 */
    private static String fmtVal(double v) {
        String s = String.format(Locale.US, "%.5f", v);
        if (s.indexOf('.') >= 0) {
            s = s.replaceAll("0+$", "");
            s = s.replaceAll("\\.$", "");
        }
        if (s.length() == 0 || s.equals("-")) s = "0";
        return s;
    }

    private static String statusCn(String s) {
        if (s == null) return "—";
        if (s.equals("Printing")) return T.t("打印中");
        if (s.equals("Completed")) return T.t("已完成");
        if (s.equals("Paused")) return T.t("已暂停");
        if (s.equals("Cancelled")) return T.t("已取消");
        if (s.equals("Stopped")) return T.t("已停止");
        if (s.equals("Preparing")) return T.t("准备中");
        return s;
    }

    private static String dur(long ms) {
        if (ms <= 0) return "—";
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long sec = s % 60;
        if (h > 0) return h + T.t("小时") + (m < 10 ? "0" : "") + m + T.t("分");
        if (m > 0) return m + T.t("分") + (sec < 10 ? "0" : "") + sec + T.t("秒");
        return sec + T.t("秒");
    }

    private static String ts(long ms) {
        if (ms <= 0) return "—";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(ms));
    }

    private static String one(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    private static String trim(double v) {
        if (Math.abs(v - Math.round(v)) < 0.001) return String.valueOf(Math.round(v));
        return String.format(Locale.US, "%.2f", v);
    }

    /** 中文按两格宽对齐，让历史列表列对得齐。 */
    private static String pad(String s, int width) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            w += s.charAt(i) < 128 ? 1 : 2;
        }
        StringBuilder sb = new StringBuilder(s);
        while (w < width) {
            sb.append(' ');
            w++;
        }
        return sb.toString();
    }
}
