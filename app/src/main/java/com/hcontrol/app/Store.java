package com.hcontrol.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Remembers every device ever seen (names, last IP, last seen time) on the phone. */
public class Store {

    public static class Dev {
        public String mac = "";
        public String alias = "";      // name you gave it
        public String host = "";       // name the device reports
        public String ip = "";
        public String iface = "";
        public long firstSeen;
        public long lastSeen;
        public int sightings;

        // live state, not saved
        public boolean online;
        public boolean recent;
        public boolean blocked;
        public List<String> schedules = new ArrayList<>();
        public String limit = "";

        public String label() {
            if (!alias.isEmpty()) return alias;
            if (!host.isEmpty()) return host;
            return "Unknown device";
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("alias", alias).put("host", host).put("ip", ip).put("iface", iface)
             .put("first", firstSeen).put("last", lastSeen).put("n", sightings);
            return o;
        }

        static Dev fromJson(String mac, JSONObject o) {
            Dev d = new Dev();
            d.mac = mac;
            d.alias = o.optString("alias");
            d.host = o.optString("host");
            d.ip = o.optString("ip");
            d.iface = o.optString("iface");
            d.firstSeen = o.optLong("first");
            d.lastSeen = o.optLong("last");
            d.sightings = o.optInt("n");
            return d;
        }
    }

    private final SharedPreferences prefs;

    public Store(Context c) {
        prefs = c.getSharedPreferences("devices", Context.MODE_PRIVATE);
    }

    public synchronized List<Dev> all() {
        List<Dev> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(prefs.getString("all", "{}"));
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String k = it.next();
                out.add(Dev.fromJson(k, root.getJSONObject(k)));
            }
        } catch (Exception ignored) { }
        return out;
    }

    public synchronized void saveAll(List<Dev> devs) {
        try {
            JSONObject root = new JSONObject();
            for (Dev d : devs) root.put(d.mac, d.toJson());
            prefs.edit().putString("all", root.toString()).apply();
        } catch (Exception ignored) { }
    }

    public synchronized void forget(String mac) {
        List<Dev> devs = all();
        List<Dev> keep = new ArrayList<>();
        for (Dev d : devs) if (!d.mac.equals(mac)) keep.add(d);
        saveAll(keep);
    }

    public synchronized void rename(String mac, String alias) {
        List<Dev> devs = all();
        for (Dev d : devs) if (d.mac.equals(mac)) d.alias = alias.trim();
        saveAll(devs);
    }
}
