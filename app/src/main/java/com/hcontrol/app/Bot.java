package com.hcontrol.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Drives the router's own web pages in an invisible WebView, so every change goes
 * through the router's own form scripts (security checksum, validation) exactly as
 * if you clicked the buttons yourself. The router remembers a login per device IP,
 * so once you log in on the phone these pages are usable.
 *
 * All public methods block and must be called from a background thread.
 */
public class Bot {

    public static final String BASE = "http://192.168.1.1";

    public static class NotLoggedInException extends IOException {
        NotLoggedInException() { super("Router login has expired. Please log in again."); }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView wv;
    private volatile CountDownLatch nav;
    private volatile boolean sawLoginPage;
    public final List<String> alerts = new CopyOnWriteArrayList<>();

    /** Must be created on the main thread. */
    @SuppressLint("SetJavaScriptEnabled")
    public Bot(Context ctx) {
        wv = new WebView(ctx);
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, android.webkit.WebResourceRequest req) {
                // Never let the background browser open the login page: each load of it
                // replaces the CAPTCHA code shown on the visible login screen.
                String u = req.getUrl().toString();
                if (u.contains("login.asp") || u.contains("formLogin")) {
                    sawLoginPage = true;
                    return new android.webkit.WebResourceResponse("text/html", "utf-8",
                            new java.io.ByteArrayInputStream("<html><body>not logined</body></html>".getBytes()));
                }
                return null;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                CountDownLatch l = nav;
                if (l != null) l.countDown();
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                alerts.add(message);
                result.confirm();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                result.confirm();
                return true;
            }
        });
    }

    // ------------------------------------------------------------------ low level

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    /** Runs a JS function body (must `return` a value) and returns the result as a string. */
    public String js(String body) throws IOException {
        final String code = "(function(){try{" + body + "}catch(e){return 'ERR:'+e.message;}})()";
        final CountDownLatch l = new CountDownLatch(1);
        final AtomicReference<String> out = new AtomicReference<>("");
        main.post(() -> wv.evaluateJavascript(code, v -> { out.set(v); l.countDown(); }));
        try {
            if (!l.await(20, TimeUnit.SECONDS)) throw new IOException("Router page did not respond");
        } catch (InterruptedException e) {
            throw new IOException("Interrupted");
        }
        String v = out.get();
        if (v == null || v.equals("null")) return "";
        try {
            Object o = new JSONTokener(v).nextValue();
            return o == null ? "" : o.toString();
        } catch (Exception e) {
            return v;
        }
    }

    /**
     * Opens a router page and waits until it is really there. Retries for a while,
     * because a Wi-Fi change on the router briefly disconnects this phone.
     */
    public void open(String path, String expectInUrl) throws IOException {
        for (int attempt = 0; attempt < 8; attempt++) {
            nav = new CountDownLatch(1);
            final String url = BASE + path;
            main.post(() -> wv.loadUrl(url));
            try { nav.await(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            // wait for redirects to land on the expected page
            for (int i = 0; i < 20; i++) {
                sleep(400);
                String state = js("return document.readyState+'|'+location.href+'|'+(document.body?document.body.innerText.length:0);");
                String[] p = state.split("\\|");
                boolean ready = p.length == 3 && p[0].equals("complete") && !p[2].equals("0");
                boolean right = expectInUrl == null || (p.length > 1 && p[1].contains(expectInUrl));
                if (ready && right) {
                    String txt = js("return document.body.innerText.slice(0,400);");
                    if (txt.contains("not logined") || txt.contains("have not logined")) {
                        stopHere();
                        throw new NotLoggedInException();
                    }
                    return;
                }
                if (p.length > 1 && p[1].contains("login.asp")) {
                    // the router redirected us to its login page: leave at once, because
                    // every load of that page changes the CAPTCHA you are typing
                    stopHere();
                    throw new NotLoggedInException();
                }
            }
            sleep(3000);
        }
        throw new IOException("Could not reach the router. Is this phone on your home Wi-Fi?");
    }

    /** Runs JS that clicks a submit button, then waits for the router's reply page. */
    public String clickAndWait(String body) throws IOException {
        nav = new CountDownLatch(1);
        alerts.clear();
        String r = js(body);
        if (r.startsWith("ERR:") || r.startsWith("SKIP")) return r;
        try { nav.await(40, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        sleep(2500);
        if (!alerts.isEmpty()) return "ALERT:" + alerts.get(0);
        return r;
    }

    private static final String ROWS_JS =
            "return JSON.stringify([].slice.call(document.querySelectorAll('tr')).map(function(r){" +
            "return [].slice.call(r.cells).map(function(c){return c.innerText.trim();});}));";

    private List<List<String>> rows() throws IOException {
        List<List<String>> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(js(ROWS_JS));
            for (int i = 0; i < a.length(); i++) {
                JSONArray r = a.getJSONArray(i);
                List<String> cells = new ArrayList<>();
                for (int j = 0; j < r.length(); j++) cells.add(r.getString(j));
                out.add(cells);
            }
        } catch (Exception e) {
            throw new IOException("Could not read router table: " + e.getMessage());
        }
        return out;
    }

    public static String norm(String mac) {
        return mac == null ? "" : mac.replaceAll("[^0-9A-Fa-f]", "").toLowerCase();
    }

    public static String pretty(String mac) {
        String m = norm(mac);
        if (m.length() != 12) return mac;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) b.append(':');
            b.append(m, i, i + 2);
        }
        return b.toString();
    }

    private static boolean isMac(String s) {
        return s != null && s.trim().matches("(?i)[0-9a-f]{2}([-:]?[0-9a-f]{2}){5}");
    }

    // ------------------------------------------------------------------ reads

    /** Leave the current router page without running any of its redirect scripts. */
    private void stopHere() {
        final CountDownLatch l = new CountDownLatch(1);
        main.post(() -> { wv.stopLoading(); wv.loadUrl("about:blank"); l.countDown(); });
        try { l.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
    }

    /**
     * Checks the login with a plain HTTP request (no page scripts, no redirects),
     * so it never opens the router's login page and never changes the CAPTCHA.
     */
    public boolean loggedIn() {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(BASE + "/status.asp").openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(5000);
            c.setReadTimeout(8000);
            int code = c.getResponseCode();
            if (code != 200) return false;
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0 && buf.size() < 200000) buf.write(b, 0, n);
            String body = buf.toString("UTF-8");
            return !body.contains("not logined") && !body.contains("login.asp") && body.contains("Uptime");
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Active DHCP clients: mac, ip, name, interface, rssi */
    public List<String[]> clients() throws IOException {
        open("/status_client_list.asp", "status_client_list");
        List<String[]> out = new ArrayList<>();
        for (List<String> r : rows()) {
            if (r.size() >= 4 && isMac(r.get(0))) {
                out.add(new String[]{norm(r.get(0)), r.get(1), r.get(2), r.get(3), r.size() > 4 ? r.get(4) : ""});
            }
        }
        return out;
    }

    /** ARP table: devices the router has talked to recently. Returns {mac, ip}. */
    public List<String[]> arp() throws IOException {
        open("/arptable.asp", "arptable");
        String txt = js("return document.body.innerText;");
        List<String[]> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+\\.\\d+\\.\\d+\\.\\d+)\\s+([0-9A-Fa-f]{2}(?:[-:][0-9A-Fa-f]{2}){5})")
                .matcher(txt);
        while (m.find()) out.add(new String[]{norm(m.group(2)), m.group(1)});
        return out;
    }

    private void openAc(int idx) throws IOException {
        open("/boaform/formWlanRedirect?redirect-url=/wlactrl.asp&wlan_idx=" + idx, "wlactrl");
    }

    private static final String AC_LIST_JS =
            "var f=document.forms['formWlAcDel'];var t=f?f.innerText:'';" +
            "var m=t.match(/[0-9A-Fa-f]{2}([-:]?[0-9A-Fa-f]{2}){5}/g)||[];" +
            "return JSON.stringify({mode:document.forms['formWlAcAdd'].wlanAcEnabled.value,macs:m});";

    /** MACs on the Wi-Fi deny list (both bands) while deny mode is on. */
    public List<String> blocked() throws IOException {
        List<String> out = new ArrayList<>();
        for (int idx = 0; idx < 2; idx++) {
            openAc(idx);
            try {
                JSONObject o = new JSONObject(js(AC_LIST_JS));
                if (!"2".equals(o.optString("mode"))) continue;
                JSONArray a = o.getJSONArray("macs");
                for (int i = 0; i < a.length(); i++) {
                    String m = norm(a.getString(i));
                    if (!out.contains(m)) out.add(m);
                }
            } catch (Exception e) {
                throw new IOException("Could not read the Wi-Fi block list");
            }
        }
        return out;
    }

    /** Parental control rows that contain a MAC: {mac, rowText}. */
    public List<String[]> schedules() throws IOException {
        open("/parental-ctrl.asp", "parental");
        List<String[]> out = new ArrayList<>();
        for (List<String> r : rows()) {
            String mac = null;
            for (String c : r) if (isMac(c)) { mac = norm(c); break; }
            if (mac == null) continue;
            out.add(new String[]{mac, describeSchedule(r)});
        }
        return out;
    }

    private static String describeSchedule(List<String> r) {
        // columns: Name, IP, MAC, Sun..Sat, Start, End, Select
        if (r.size() < 12) return android.text.TextUtils.join(" ", r);
        String[] dn = {"Su", "Mo", "Tu", "We", "Th", "Fr", "Sa"};
        StringBuilder days = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            String v = r.get(3 + i).trim();
            if (!v.isEmpty() && !v.equals("-") && !v.equalsIgnoreCase("x") && !v.equals("0")) days.append(dn[i]).append(' ');
        }
        return r.get(10) + "-" + r.get(11) + " " + days.toString().trim();
    }

    /** Traffic shaping rules: JSON array of the router's own rule objects. */
    public JSONArray speedRules() throws IOException {
        open("/net_qos_traffictl.asp", "traffictl");
        try {
            return new JSONArray(js("return JSON.stringify(typeof traffictlRules!=='undefined'?traffictlRules:[]);"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    // ------------------------------------------------------------------ Wi-Fi block

    public void block(String mac) throws IOException {
        String m = norm(mac).toUpperCase();
        for (int idx = 0; idx < 2; idx++) {
            openAc(idx);
            String r = clickAndWait(
                    "var f=document.forms['formWlAcAdd'];" +
                    "if(f.wlanAcEnabled.value==='2') return 'SKIP';" +
                    "f.wlanAcEnabled.value='2'; if(window.updateState) updateState();" +
                    "var b=f.setFilterMode; b.disabled=false; b.click(); return 'OK';");
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
            openAc(idx);
            r = clickAndWait(
                    "var t=(document.forms['formWlAcDel'].innerText||'').replace(/[^0-9A-Fa-f]/g,'').toUpperCase();" +
                    "if(t.indexOf('" + m + "')>=0) return 'SKIP';" +
                    "var f=document.forms['formWlAcAdd']; if(window.updateState) updateState();" +
                    "f.mac.disabled=false; f.mac.value='" + m + "';" +
                    "var b=f.addFilterMac; b.disabled=false; b.click(); return 'OK';");
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
        }
    }

    private static String clickRowJs(String formSel, String macUpper, String deleteBtn) {
        return "var f=" + formSel + "; if(!f) return 'SKIP';" +
               "var rows=f.querySelectorAll('tr'); var hit=false;" +
               "for(var i=0;i<rows.length;i++){var t=rows[i].innerText.replace(/[^0-9A-Fa-f]/g,'').toUpperCase();" +
               " if(t.indexOf('" + macUpper + "')>=0){var c=rows[i].querySelector('input[type=checkbox]'); if(c){c.checked=true; hit=true; break;}}}" +
               "if(!hit) return 'SKIP';" +
               "var b=f.querySelector('[name=" + deleteBtn + "]'); b.disabled=false; b.click(); return 'OK';";
    }

    public void unblock(String mac) throws IOException {
        String m = norm(mac).toUpperCase();
        for (int idx = 0; idx < 2; idx++) {
            openAc(idx);
            String r = clickAndWait(clickRowJs("document.forms['formWlAcDel']", m, "deleteSelFilterMac"));
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
            // if the list is now empty, switch the block list off again (router default)
            openAc(idx);
            clickAndWait(
                    "var t=document.forms['formWlAcDel'].innerText;" +
                    "if(/[0-9A-Fa-f]{2}([-:]?[0-9A-Fa-f]{2}){5}/.test(t)) return 'SKIP';" +
                    "var f=document.forms['formWlAcAdd']; if(f.wlanAcEnabled.value==='0') return 'SKIP';" +
                    "f.wlanAcEnabled.value='0'; var b=f.setFilterMode; b.disabled=false; b.click(); return 'OK';");
        }
    }

    // ------------------------------------------------------------------ time limits

    private String addOneSchedule(String mac, String name, boolean[] days, int sh, int sm, int eh, int em) throws IOException {
        open("/parental-ctrl.asp", "parental");
        StringBuilder d = new StringBuilder();
        String[] dn = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        for (int i = 0; i < 7; i++) d.append("f.").append(dn[i]).append(".checked=").append(days[i]).append(';');
        String safeName = name.replaceAll("[^A-Za-z0-9_-]", "").trim();
        if (safeName.isEmpty()) safeName = "dev";
        if (safeName.length() > 15) safeName = safeName.substring(0, 15);
        return clickAndWait(
                "var f=document.forms['formParentCtrlAdd'];" +
                "f.usrname.value='" + safeName + "';" +
                "var r=f.specPC; for(var i=0;i<r.length;i++){ if(r[i].value==='1'){ r[i].checked=true; } }" +
                "if(window.updateState) updateState();" +
                "f.mac.disabled=false; f.mac.value='" + norm(mac) + "';" +
                d +
                "f.starthr.value='" + sh + "'; f.startmin.value='" + sm + "';" +
                "f.endhr.value='" + eh + "'; f.endmin.value='" + em + "';" +
                "var b=f.addfilterMac; b.disabled=false; b.click(); return 'OK';");
    }

    public void addSchedule(String mac, String name, boolean[] days, int sh, int sm, int eh, int em) throws IOException {
        // make sure parental control is switched on
        open("/parental-ctrl.asp", "parental");
        String r = clickAndWait(
                "var f=document.forms['formParentCtrl']; var on=f.parental_ctrl_on;" +
                "for(var i=0;i<on.length;i++){ if(on[i].value==='1'){ if(on[i].checked) return 'SKIP'; on[i].checked=true; } }" +
                "var b=f.parentalCtrlSet; b.disabled=false; b.click(); return 'OK';");
        if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);

        if (sh * 60 + sm <= eh * 60 + em) {
            r = addOneSchedule(mac, name, days, sh, sm, eh, em);
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
        } else {
            // crosses midnight, e.g. 22:00 -> 07:00: split into two blocks
            r = addOneSchedule(mac, name, days, sh, sm, 23, 59);
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
            boolean[] next = new boolean[7];
            for (int i = 0; i < 7; i++) next[(i + 1) % 7] = days[i];
            r = addOneSchedule(mac, name, next, 0, 0, eh, em);
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
        }
    }

    public void removeSchedules(String mac) throws IOException {
        String m = norm(mac).toUpperCase();
        for (int i = 0; i < 10; i++) {
            open("/parental-ctrl.asp", "parental");
            String r = clickAndWait(clickRowJs("document.forms['formParentCtrlDel']", m, "deleteSelFilterMac"));
            if (r.startsWith("SKIP")) return;
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
        }
    }

    // ------------------------------------------------------------------ speed limits

    public void setQos(boolean enable) throws IOException {
        open("/net_qos_imq_policy.asp", "qos");
        String want = enable ? "1" : "0";
        String r = clickAndWait(
                "var r=document.getElementsByName('qosen'); if(!r.length) return 'ERR:no qos switch';" +
                "var idx=" + (enable ? 1 : 0) + "; if(r[idx].checked) return 'SKIP';" +
                "r[idx].checked=true; if(r[idx].onclick) r[idx].onclick();" +
                "var bs=document.querySelectorAll('input[type=button],input[type=submit]');" +
                "for(var i=0;i<bs.length;i++){ if(/apply/i.test(bs[i].value)){ bs[i].disabled=false; bs[i].click(); return 'OK'; } }" +
                "return 'ERR:no apply button';");
        if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said (QoS " + want + "): " + r);
    }

    /** Limits download speed of one device IP, in kbit/s. */
    public void setSpeedLimit(String ip, int kbps) throws IOException {
        removeSpeedLimit(ip, false);
        setQos(true);
        open("/net_qos_traffictl_edit.asp", "traffictl_edit");
        String r = clickAndWait(
                "var f=document.forms[0];" +
                "f.IpProtocolType.value='1'; if(window.protocolChange) protocolChange();" +
                "f.direction.value='1'; f.protolist.value='0';" +
                "f.srcip.value=''; f.srcnetmask.value='';" +
                "f.dstip.value='" + ip + "'; f.dstnetmask.value='255.255.255.255';" +
                "f.sport.value=''; f.dport.value=''; f.rate.value='" + kbps + "';" +
                "on_apply(); return 'OK';");
        if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
    }

    public void removeSpeedLimit(String ip, boolean turnQosOffIfEmpty) throws IOException {
        for (int n = 0; n < 6; n++) {
            open("/net_qos_traffictl.asp", "traffictl");
            String r = clickAndWait(
                    "if(typeof traffictlRules==='undefined') return 'SKIP';" +
                    "var k=-1; for(var i=0;i<traffictlRules.length;i++){var x=traffictlRules[i];" +
                    " if(x.dstip==='" + ip + "'||x.srcip==='" + ip + "'){k=i;break;}}" +
                    "if(k<0) return 'SKIP';" +
                    "var row=document.querySelectorAll('table tr'); var boxes=document.querySelectorAll('input[type=checkbox]');" +
                    "if(!boxes[k]) return 'ERR:no checkbox'; boxes[k].click();" +
                    "var bs=document.querySelectorAll('input[type=button],input[type=submit]');" +
                    "for(var i=0;i<bs.length;i++){ if(/apply/i.test(bs[i].value)){ bs[i].click(); return 'OK'; } }" +
                    "return 'ERR:no apply button';");
            if (r.startsWith("SKIP")) break;
            if (r.startsWith("ALERT:") || r.startsWith("ERR:")) throw new IOException("Router said: " + r);
        }
        if (turnQosOffIfEmpty && speedRules().length() == 0) setQos(false);
    }
}
