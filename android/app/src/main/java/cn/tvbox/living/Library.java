package cn.tvbox.living;

import android.content.SharedPreferences;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.List;

import static cn.tvbox.living.Catalog.*;

// Save metadata only. Playback URLs are obtained again when an item is opened.
final class Library {
    static final String RECENT = "recent", SAVED = "saved";
    private final SharedPreferences prefs;
    private final Catalog catalog;

    Library(SharedPreferences prefs, Catalog catalog) {
        this.prefs = prefs;
        this.catalog = catalog;
    }

    static String key(Video v) { return v.site.key + ":" + v.id; }

    List<Video> read(String shelf) {
        List<Video> items = new ArrayList<>();
        try {
            JSONArray data = new JSONArray(prefs.getString(shelf, "[]"));
            for (int i = 0; i < data.length(); i++) {
                JSONArray a = data.optJSONArray(i);
                if (a == null) continue;
                for (Site site : catalog.sites) {
                    if (site.key.equals(a.optString(0))) {
                        items.add(new Video(site, a.optString(1), a.optString(2), a.optString(3),
                                a.optString(4), a.optString(5), a.optString(6)));
                        break;
                    }
                }
            }
        } catch (org.json.JSONException ignored) { }
        return items;
    }

    boolean saved(Video item) {
        for (Video v : read(SAVED)) if (key(v).equals(key(item))) return true;
        return false;
    }

    void update(String shelf, Video item, boolean add) {
        JSONArray out = new JSONArray();
        List<Video> entries = read(shelf);
        if (add) entries.add(0, item);
        for (Video v : entries) {
            if (v != item && key(v).equals(key(item))) continue;
            out.put(new JSONArray().put(v.site.key).put(v.id).put(v.title).put(v.pic)
                    .put(v.remark).put(v.genre).put(v.year));
            if (shelf.equals(RECENT) && out.length() == 60) break;
        }
        prefs.edit().putString(shelf, out.toString()).apply();
    }
}
