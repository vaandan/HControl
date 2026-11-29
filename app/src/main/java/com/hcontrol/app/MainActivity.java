package com.hcontrol.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private Bot bot;
    private Store store;
    private Creds creds;
    private CheckBox remember;

    private LinearLayout mainPanel, loginPanel, list;
    private TextView status;
    private WebView loginWeb;
    private AlertDialog busy;
    private String myIp = "";
    private List<Store.Dev> current = new ArrayList<>();

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ------------------------------------------------------------------ setup

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        bot = new Bot(this);
        store = new Store(this);
        creds = new Creds(this);
        buildUi();
        current = store.all();
        render();
        checkLoginThenRefresh();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildUi() {
        FrameLayout root = new FrameLayout(this);

        // main panel
        mainPanel = new LinearLayout(this);
        mainPanel.setOrientation(LinearLayout.VERTICAL);
        mainPanel.setPadding(dp(14), dp(14), dp(14), dp(6));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("HControl");
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button refresh = new Button(this);
        refresh.setText("Refresh");
        refresh.setOnClickListener(v -> refresh());
        bar.addView(refresh);
        Button login = new Button(this);
        login.setText("Login");
        login.setOnClickListener(v -> showLogin());
        bar.addView(login);
        mainPanel.addView(bar);

        status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(0, dp(4), 0, dp(8));
        mainPanel.addView(status);

        ScrollView sv = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        mainPanel.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(mainPanel);

        // login panel: the router's real login page
        loginPanel = new LinearLayout(this);
        loginPanel.setOrientation(LinearLayout.VERTICAL);
        loginPanel.setPadding(dp(8), dp(8), dp(8), dp(8));
        TextView hint = new TextView(this);
        hint.setText("Type the code shown in the box (case-sensitive; tap Refresh on the page for a new code if it is hard to read). "
                + "Username and password are filled in once saved. The app continues automatically.\n"
                + "Tip: you can also log in at http://192.168.1.1 in your phone's browser, then come back and tap Refresh.");
        hint.setPadding(dp(6), dp(6), dp(6), dp(6));
        loginPanel.addView(hint);
        loginWeb = new WebView(this);
        WebSettings s = loginWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUseWideViewPort(false);
        s.setLoadWithOverviewMode(false);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        loginWeb.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                // Show the router's tiny code picture 3x bigger (same picture, just larger)
                view.evaluateJavascript(
                        "(function(){var s=document.createElement('style');" +
                        "s.textContent='#captcha canvas{width:300px!important;height:90px!important;" +
                        "border:1px solid #888;background:#fff}input{font-size:20px!important;min-height:40px}';" +
                        "document.head&&document.head.appendChild(s);})()", null);
                // Fill the saved username/password, put the cursor in the code box,
                // and offer to remember what you type when you press Login.
                String[] saved = creds.load();
                String fill = saved == null ? "" :
                        "var u=document.getElementById('user'),p=document.getElementById('pass');" +
                        "if(u&&p){u.value=" + JSONObject.quote(saved[0]) + ";p.value=" + JSONObject.quote(saved[1]) + ";}";
                view.evaluateJavascript(
                        "(function(){" + fill +
                        "var c=document.getElementsByName('captchaTextBox')[0]; if(c){c.focus();}" +
                        "var f=document.forms['cmlogin']; if(f&&!f._hc){f._hc=1;f.addEventListener('submit',function(){" +
                        " try{HC.remember(document.getElementById('user').value,document.getElementById('pass').value);}catch(e){}});}" +
                        "})()", null);
                view.evaluateJavascript(
                        "(function(){return !!document.getElementById('contentIframe') || (document.body && document.body.innerText.indexOf('Fw ver')>=0);})()",
                        v -> { if ("true".equals(v)) onLoggedIn(); });
            }
        });
        loginWeb.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void remember(String u, String p) {
                if (remember.isChecked() && u != null && p != null && !u.isEmpty() && !p.isEmpty()) creds.save(u, p);
            }
        }, "HC");
        loginPanel.addView(loginWeb, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        remember = new CheckBox(this);
        remember.setText("Remember username & password on this phone (encrypted)");
        remember.setChecked(true);
        loginPanel.addView(remember);

        LinearLayout lb = new LinearLayout(this);
        Button forget = new Button(this);
        forget.setText("Forget saved login");
        forget.setOnClickListener(v -> {
            creds.clear();
            new AlertDialog.Builder(this).setMessage("Saved username and password removed from this phone.")
                    .setPositiveButton("OK", null).show();
            loginWeb.loadUrl(Bot.BASE + "/admin/login.asp");
        });
        lb.addView(forget, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button cancel = new Button(this);
        cancel.setText("Close");
        cancel.setOnClickListener(v -> hideLogin());
        lb.addView(cancel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        loginPanel.addView(lb);
        loginPanel.setVisibility(View.GONE);
        root.addView(loginPanel);

        setContentView(root);
    }

    @Override
    public void onBackPressed() {
        if (loginPanel.getVisibility() == View.VISIBLE) hideLogin();
        else super.onBackPressed();
    }

    // ------------------------------------------------------------------ login

    private void checkLoginThenRefresh() {
        setStatus("Checking router login…");
        worker.execute(() -> {
            boolean ok = bot.loggedIn();
            ui.post(() -> { if (ok) refresh(); else showLogin(); });
        });
    }

    private void showLogin() {
        mainPanel.setVisibility(View.GONE);
        loginPanel.setVisibility(View.VISIBLE);
        loginWeb.setInitialScale(160);
        loginWeb.loadUrl(Bot.BASE + "/admin/login.asp");
    }

    private void hideLogin() {
        loginPanel.setVisibility(View.GONE);
        mainPanel.setVisibility(View.VISIBLE);
    }

    private void onLoggedIn() {
        if (loginPanel.getVisibility() != View.VISIBLE) return;
        hideLogin();
        refresh();
    }

    // ------------------------------------------------------------------ refresh

    private void setStatus(String s) { ui.post(() -> status.setText(s)); }

    private void refresh() {
        setStatus("Reading devices from router…");
        worker.execute(() -> {
            try {
                myIp = findMyIp();
                List<String[]> clients = bot.clients();
                List<String[]> arp = bot.arp();
                List<String> blocked = bot.blocked();
                List<String[]> sched = bot.schedules();
                JSONArray rules = bot.speedRules();

                long now = System.currentTimeMillis();
                Map<String, Store.Dev> map = new HashMap<>();
                for (Store.Dev d : store.all()) map.put(d.mac, d);

                for (String[] c : clients) {
                    Store.Dev d = getOrNew(map, c[0], now);
                    if (now - d.lastSeen > 30 * 60 * 1000L) d.sightings++;
                    d.ip = c[1];
                    if (!c[2].isEmpty()) d.host = c[2];
                    d.iface = c[3];
                    d.lastSeen = now;
                    d.online = true;
                }
                for (String[] a : arp) {
                    Store.Dev d = getOrNew(map, a[0], now);
                    if (!d.online) {
                        d.recent = true;
                        if (d.ip.isEmpty()) d.ip = a[1];
                        if (d.lastSeen == 0) d.lastSeen = now;
                    }
                }
                for (String m : blocked) getOrNew(map, m, now).blocked = true;
                for (String[] s : sched) getOrNew(map, s[0], now).schedules.add(s[1]);
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject r = rules.getJSONObject(i);
                    String ip = r.optString("dstip");
                    if (ip.isEmpty() || ip.equals("0.0.0.0")) ip = r.optString("srcip");
                    for (Store.Dev d : map.values()) {
                        if (d.online && ip.equals(d.ip)) {
                            int kb = r.optInt("rate");
                            d.limit = kb >= 1000 ? (kb / 1000) + " Mbps" : kb + " kb/s";
                        }
                    }
                }

                List<Store.Dev> all = new ArrayList<>(map.values());
                store.saveAll(all);
                Collections.sort(all, (x, y) -> {
                    int sx = x.online ? 0 : x.recent ? 1 : 2, sy = y.online ? 0 : y.recent ? 1 : 2;
                    if (sx != sy) return sx - sy;
                    return Long.compare(y.lastSeen, x.lastSeen);
                });
                int on = 0;
                for (Store.Dev d : all) if (d.online) on++;
                final int onF = on;
                ui.post(() -> {
                    current = all;
                    render();
                    status.setText(onF + " online · " + all.size() + " known · tap a device for options");
                });
            } catch (Bot.NotLoggedInException e) {
                ui.post(this::showLogin);
            } catch (Exception e) {
                setStatus("Error: " + e.getMessage());
            }
        });
    }

    private static Store.Dev getOrNew(Map<String, Store.Dev> map, String mac, long now) {
        Store.Dev d = map.get(mac);
        if (d == null) {
            d = new Store.Dev();
            d.mac = mac;
            d.firstSeen = now;
            map.put(mac, d);
        }
        return d;
    }

    private static String findMyIp() {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.getHostAddress().startsWith("192.168.1.")) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return "";
    }

    // ------------------------------------------------------------------ list

    private void render() {
        list.removeAllViews();
        if (current.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("No devices yet. Log in and tap Refresh.");
            list.addView(t);
            return;
        }
        for (Store.Dev d : current) list.addView(row(d));
    }

    private View row(Store.Dev d) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        r.setLayoutParams(lp);
        r.setBackgroundColor(d.online ? 0x2200A060 : 0x14808080);

        TextView name = new TextView(this);
        String me = (!myIp.isEmpty() && d.online && myIp.equals(d.ip)) ? "  (this phone)" : "";
        name.setText(d.label() + me);
        name.setTextSize(17);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        r.addView(name);

        String state = d.online ? "Online" + (d.iface.isEmpty() ? "" : " · " + d.iface)
                : d.recent ? "Seen recently"
                : "Last seen " + (d.lastSeen > 0 ? DateUtils.getRelativeTimeSpanString(d.lastSeen) : "never");
        TextView sub = new TextView(this);
        sub.setText(Bot.pretty(d.mac) + (d.ip.isEmpty() ? "" : " · " + d.ip) + "\n" + state);
        sub.setTextSize(13);
        r.addView(sub);

        StringBuilder badges = new StringBuilder();
        if (d.blocked) badges.append("⛔ Blocked from Wi-Fi   ");
        for (String s : d.schedules) badges.append("⏰ Off ").append(s).append("   ");
        if (!d.limit.isEmpty()) badges.append("🐢 Limited to ").append(d.limit);
        if (badges.length() > 0) {
            TextView bt = new TextView(this);
            bt.setText(badges.toString().trim());
            bt.setTextColor(Color.rgb(220, 90, 40));
            bt.setTextSize(13);
            r.addView(bt);
        }
        if (isRandomMac(d.mac)) {
            TextView w = new TextView(this);
            w.setText("Private (random) address: turn it off on that phone so limits stay applied.");
            w.setTextSize(11);
            w.setAlpha(0.7f);
            r.addView(w);
        }
        r.setOnClickListener(v -> actions(d));
        return r;
    }

    private static boolean isRandomMac(String mac) {
        if (mac.length() < 2) return false;
        int first = Integer.parseInt(mac.substring(0, 2), 16);
        return (first & 0x02) != 0;
    }

    // ------------------------------------------------------------------ actions

    private void actions(Store.Dev d) {
        List<String> labels = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();

        labels.add("Rename");
        acts.add(() -> rename(d));
        if (d.blocked) {
            labels.add("Allow on Wi-Fi again");
            acts.add(() -> run("Allowing " + d.label() + "…", () -> bot.unblock(d.mac)));
        } else {
            labels.add("Disconnect & block from Wi-Fi");
            acts.add(() -> confirmBlock(d));
        }
        labels.add("Add internet time limit…");
        acts.add(() -> scheduleDialog(d));
        if (!d.schedules.isEmpty()) {
            labels.add("Remove time limits");
            acts.add(() -> run("Removing time limits…", () -> bot.removeSchedules(d.mac)));
        }
        if (d.online && !d.ip.isEmpty()) {
            labels.add("Limit speed…");
            acts.add(() -> speedDialog(d));
        }
        if (!d.limit.isEmpty() && !d.ip.isEmpty()) {
            labels.add("Remove speed limit");
            acts.add(() -> run("Removing speed limit…", () -> bot.removeSpeedLimit(d.ip, true)));
        }
        if (!d.online) {
            labels.add("Forget this device");
            acts.add(() -> { store.forget(d.mac); refresh(); });
        }

        new AlertDialog.Builder(this)
                .setTitle(d.label())
                .setItems(labels.toArray(new String[0]), (dlg, which) -> acts.get(which).run())
                .setNegativeButton("Close", null)
                .show();
    }

    private void rename(Store.Dev d) {
        EditText e = new EditText(this);
        e.setText(d.alias.isEmpty() ? d.host : d.alias);
        e.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle("Name for " + Bot.pretty(d.mac))
                .setView(e)
                .setPositiveButton("Save", (x, y) -> { store.rename(d.mac, e.getText().toString()); refresh(); })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void confirmBlock(Store.Dev d) {
        boolean me = !myIp.isEmpty() && d.online && myIp.equals(d.ip);
        String msg = "This removes " + d.label() + " from your Wi-Fi (both 2.4G and 5G) until you allow it again.\n\n"
                + "Wi-Fi restarts for a few seconds while the router applies it.";
        if (me) msg = "WARNING: this is THIS phone. You will lose Wi-Fi and won't be able to undo it from this phone.\n\n" + msg;
        new AlertDialog.Builder(this)
                .setTitle("Block " + d.label() + "?")
                .setMessage(msg)
                .setPositiveButton("Block", (x, y) -> run("Blocking " + d.label() + "…", () -> bot.block(d.mac)))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void scheduleDialog(Store.Dev d) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(0));
        TextView t = new TextView(this);
        t.setText("No internet between (24h, e.g. 22:00 and 07:00):");
        box.addView(t);
        LinearLayout times = new LinearLayout(this);
        EditText start = new EditText(this);
        start.setText("22:00");
        start.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        EditText end = new EditText(this);
        end.setText("07:00");
        end.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        times.addView(start, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView to = new TextView(this);
        to.setText("  to  ");
        times.addView(to);
        times.addView(end, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(times);
        String[] dn = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        CheckBox[] cb = new CheckBox[7];
        LinearLayout row1 = new LinearLayout(this), row2 = new LinearLayout(this);
        for (int i = 0; i < 7; i++) {
            cb[i] = new CheckBox(this);
            cb[i].setText(dn[i]);
            cb[i].setChecked(true);
            (i < 4 ? row1 : row2).addView(cb[i]);
        }
        box.addView(row1);
        box.addView(row2);

        new AlertDialog.Builder(this)
                .setTitle("Time limit for " + d.label())
                .setView(box)
                .setPositiveButton("Add", (x, y) -> {
                    int[] s = parseTime(start.getText().toString());
                    int[] e = parseTime(end.getText().toString());
                    if (s == null || e == null) { toastStatus("Times must look like 22:00"); return; }
                    boolean[] days = new boolean[7];
                    boolean any = false;
                    for (int i = 0; i < 7; i++) { days[i] = cb[i].isChecked(); any |= days[i]; }
                    if (!any) { toastStatus("Pick at least one day"); return; }
                    run("Adding time limit…", () -> bot.addSchedule(d.mac, d.label(), days, s[0], s[1], e[0], e[1]));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static int[] parseTime(String s) {
        try {
            String[] p = s.trim().split("[:.]");
            int h = Integer.parseInt(p[0].trim()), m = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
            if (h < 0 || h > 23 || m < 0 || m > 59) return null;
            return new int[]{h, m};
        } catch (Exception e) {
            return null;
        }
    }

    private void speedDialog(Store.Dev d) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(0));
        TextView t = new TextView(this);
        t.setText("Maximum download speed for " + d.label() + " (Mbps):\n\n"
                + "Note: this switches on the router's QoS feature. Test your speed afterwards; "
                + "if overall internet gets slower, remove the limit (QoS is switched off again when no limits remain).\n"
                + "The limit follows the device's current IP (" + d.ip + ").");
        box.addView(t);
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText("10");
        box.addView(e);
        new AlertDialog.Builder(this)
                .setTitle("Limit speed")
                .setView(box)
                .setPositiveButton("Apply", (x, y) -> {
                    int mbps;
                    try { mbps = Integer.parseInt(e.getText().toString().trim()); } catch (Exception ex) { mbps = 0; }
                    if (mbps <= 0 || mbps > 1000) { toastStatus("Enter a number from 1 to 1000"); return; }
                    final int kb = mbps * 1000;
                    run("Setting speed limit…", () -> bot.setSpeedLimit(d.ip, kb));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void toastStatus(String s) { status.setText(s); }

    interface Job { void go() throws Exception; }

    private void run(String what, Job job) {
        busy = new AlertDialog.Builder(this)
                .setTitle("Working")
                .setMessage(what + "\n\nWi-Fi may drop for a few seconds while the router applies changes. Please wait.")
                .setCancelable(false)
                .show();
        worker.execute(() -> {
            String err = null;
            try {
                job.go();
            } catch (Bot.NotLoggedInException e) {
                err = "LOGIN";
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String errF = err;
            ui.post(() -> {
                if (busy != null) busy.dismiss();
                if ("LOGIN".equals(errF)) { showLogin(); return; }
                if (errF != null) {
                    new AlertDialog.Builder(this).setTitle("Problem").setMessage(errF).setPositiveButton("OK", null).show();
                }
                refresh();
            });
        });
    }
}
