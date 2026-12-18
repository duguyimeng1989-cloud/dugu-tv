package cn.tvbox.living;

import android.content.Context;
import android.text.Html;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The bundled configuration (assets/*.json, desktop "tvbox-desktop/1" or classic TVBox layout)
 * and the network access it describes: Apple CMS v10 JSON sites and txt / m3u live lists.
 * All network methods block; call them off the main thread.
 */
final class Catalog {
    static final String UA = "Mozilla/5.0 (Linux; Android 12; TV) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern MEDIA = Pattern.compile(
            "\\.(m3u8|mp4|flv|mkv|avi|mov|ts|m4v|webm)(\\?|#|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMENTARY = Pattern.compile(
            "(解说|速看|盘点|混剪|拆解|影评|剧情介绍|一口气看完|分钟看完)");

    static final class Site {
        final String key, name, api;
        final boolean searchable;
        volatile List<Category> categories;

        Site(String key, String name, String api, boolean searchable) {
            this.key = key;
            this.name = name;
            this.api = api;
            this.searchable = searchable;
        }
    }

    static final class Category {
        final String id, name, parent;
        Category(String id, String name, String parent) {
            this.id = id;
            this.name = name;
            this.parent = parent;
        }
    }

    static final class Video {
        final Site site;
        final String id, title, pic, remark, genre, year;

        Video(Site site, String id, String title, String pic, String remark, String genre, String year) {
            this.site = site;
            this.id = id;
            this.title = title;
            this.pic = pic == null ? "" : pic;
            this.remark = remark == null ? "" : remark;
            this.genre = genre == null ? "" : genre;
            this.year = year == null ? "" : year;
        }
    }

    static final class Episode {
        final String name, url;
        Episode(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    static final class Line {
        final String name;
        final List<Episode> episodes;
        Line(String name, List<Episode> episodes) {
            this.name = name;
            this.episodes = episodes;
        }
    }

    static final class Detail {
        final Video video;
        final String area, actor, director, content, type;
        final List<Line> lines;
        final boolean direct;   // false when no line has a recognisable media URL

        Detail(Video video, String area, String actor, String director, String content, String type,
               List<Line> lines, boolean direct) {
            this.video = video;
            this.area = area;
            this.actor = actor;
            this.director = director;
            this.content = content;
            this.type = type;
            this.lines = lines;
            this.direct = direct;
        }
    }

    static final class Page {
        final List<Video> items;
        final int page, pageCount;
        final boolean hasResults;
        Page(List<Video> items, int page, int pageCount, boolean hasResults) {
            this.items = items;
            this.page = page;
            this.pageCount = pageCount;
            this.hasResults = hasResults;
        }
        boolean more() { return page < pageCount && hasResults; }
    }

    static final class Section {
        final String title, typeId;
        final Site site;
        Section(String title, Site site, String typeId) {
            this.title = title;
            this.site = site;
            this.typeId = typeId;
        }
    }

    static final class Live {
        final String name, url;
        Live(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    /** A live group. Each Episode is a channel; several sources are joined with '#'. */
    static final class Group {
        final String name;
        final List<Episode> channels = new ArrayList<>();
        Group(String name) { this.name = name; }
    }

    final String name, file;
    final List<Site> sites = new ArrayList<>();
    final List<Live> lives = new ArrayList<>();
    final List<Section> sections = new ArrayList<>();
    final List<String> skipped = new ArrayList<>();
    volatile boolean filterCommentary = true;

    private Catalog(String name, String file) {
        this.name = name;
        this.file = file;
    }

    // ------------------------------------------------------------------ configuration

    /** Uses assets/tvbox.json when present, otherwise the first *.json in assets/. */
    static Catalog load(Context context) throws IOException, JSONException {
        String file = null;
        String[] names = context.getAssets().list("");
        if (names != null) {
            Arrays.sort(names);
            for (String n : names) {
                if (n.equals("tvbox.json")) { file = n; break; }
                if (file == null && n.toLowerCase(Locale.ROOT).endsWith(".json")) file = n;
            }
        }
        if (file == null) throw new IOException("APK 内没有找到配置文件（assets/*.json）");
        String raw;
        try (InputStream in = context.getAssets().open(file)) {
            raw = new String(readAll(in), StandardCharsets.UTF_8);
        }
        return parse(raw, file);
    }

    static Catalog parse(String raw, String file) throws JSONException {
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        JSONObject root = new JSONObject(raw);
        Catalog c = new Catalog(root.optString("name", "TVBox"), file);
        JSONArray sites = root.optJSONArray("sites");
        for (int i = 0; sites != null && i < sites.length(); i++) {
            JSONObject s = sites.optJSONObject(i);
            if (s == null) continue;
            String name = s.optString("name", s.optString("key"));
            String api = s.optString("api").trim();
            String type = s.optString("type", "cms").trim().toLowerCase(Locale.ROOT);
            boolean cms = type.equals("cms") || type.equals("1") || type.equals("json");
            if (!cms || !(api.startsWith("http://") || api.startsWith("https://"))) {
                c.skipped.add(name);
                continue;
            }
            String key = s.optString("key", "site" + i);
            c.sites.add(new Site(key, name, api, s.optInt("searchable", 1) != 0));
        }
        JSONArray lives = root.optJSONArray("lives");
        for (int i = 0; lives != null && i < lives.length(); i++) {
            JSONObject l = lives.optJSONObject(i);
            if (l == null) continue;
            String url = l.optString("url").trim();
            if (url.startsWith("http://") || url.startsWith("https://"))
                c.lives.add(new Live(l.optString("name", "直播 " + (i + 1)), url));
        }
        JSONObject desktop = root.optJSONObject("tvboxDesktop");
        JSONObject home = desktop == null ? null : desktop.optJSONObject("home");
        JSONArray secs = home == null ? null : home.optJSONArray("sections");
        for (int i = 0; secs != null && i < secs.length(); i++) {
            JSONObject s = secs.optJSONObject(i);
            Site site = s == null ? null : c.site(s.optString("site"));
            if (site == null) continue;
            String type = s.has("typeId") ? s.optString("typeId") : "";
            c.sections.add(new Section(s.optString("title", site.name), site, type));
        }
        if (c.sections.isEmpty())
            for (Site site : c.sites) c.sections.add(new Section(site.name + " · 最近更新", site, ""));
        return c;
    }

    Site site(String key) {
        for (Site s : sites) if (s.key.equals(key)) return s;
        return null;
    }

    // ------------------------------------------------------------------ Apple CMS v10

    private static String endpoint(Site site, String query) {
        String api = site.api;
        return api + (api.contains("?") ? "&" : "?") + query;
    }

    private static JSONObject json(String url) throws IOException {
        String body = get(url).trim();
        if (body.startsWith("\uFEFF")) body = body.substring(1);
        try {
            return new JSONObject(body);
        } catch (JSONException e) {
            throw new IOException("接口返回的不是 JSON");
        }
    }

    List<Category> categories(Site site) throws IOException {
        List<Category> cached = site.categories;
        if (cached != null) return cached;
        JSONArray arr = json(endpoint(site, "ac=list")).optJSONArray("class");
        List<Category> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("type_name").trim();
            if (name.isEmpty() || name.contains("伦理") || name.contains("福利")) continue;
            out.add(new Category(o.optString("type_id"), name, o.optString("type_pid", "0")));
        }
        site.categories = Collections.unmodifiableList(out);
        return site.categories;
    }

    Page list(Site site, String typeId, int page) throws IOException {
        String q = "ac=detail&pg=" + page + (typeId == null || typeId.isEmpty() ? "" : "&t=" + typeId);
        return page(site, json(endpoint(site, q)), page);
    }

    Page search(Site site, String word, int page) throws IOException {
        String q = "ac=detail&pg=" + page + "&wd=" + URLEncoder.encode(word, "UTF-8");
        return page(site, json(endpoint(site, q)), page);
    }

    private Page page(Site site, JSONObject o, int page) {
        JSONArray arr = o.optJSONArray("list");
        List<Video> items = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject v = arr.optJSONObject(i);
            if (v == null) continue;
            Video item = video(site, v);
            if (!item.title.isEmpty() && (!filterCommentary || !isCommentary(item)))
                items.add(item);
        }
        int count = o.optInt("pagecount", items.isEmpty() ? page : page + 1);
        return new Page(items, page, count, arr != null && arr.length() > 0);
    }

    private static boolean isCommentary(Video video) {
        return COMMENTARY.matcher(video.title).find() || COMMENTARY.matcher(video.genre).find();
    }

    private static Video video(Site site, JSONObject v) {
        String genre = v.optString("type_name");
        if (genre.isEmpty()) genre = v.optString("vod_class");
        return new Video(site, v.optString("vod_id"), v.optString("vod_name").trim(),
                v.optString("vod_pic").trim(), v.optString("vod_remarks").trim(), genre.trim(),
                v.optString("vod_year").trim());
    }

    Detail detail(Video item) throws IOException {
        JSONArray arr = json(endpoint(item.site, "ac=detail&ids=" + item.id)).optJSONArray("list");
        JSONObject v = arr == null ? null : arr.optJSONObject(0);
        if (v == null) throw new IOException("这部影片在源站已下架");
        Video video = video(item.site, v);
        if (video.pic.isEmpty() && !item.pic.isEmpty())
            video = new Video(item.site, video.id, video.title, item.pic, video.remark, video.genre, video.year);
        String[] froms = v.optString("vod_play_from").split("\\$\\$\\$");
        String[] urls = v.optString("vod_play_url").split("\\$\\$\\$");
        List<Line> all = new ArrayList<>(), direct = new ArrayList<>();
        for (int i = 0; i < urls.length; i++) {
            List<Episode> eps = new ArrayList<>();
            int playable = 0;
            for (String part : urls[i].split("#")) {
                part = part.trim();
                if (part.isEmpty()) continue;
                int cut = part.indexOf('$');
                String name = cut < 0 ? "第" + (eps.size() + 1) + "集" : part.substring(0, cut).trim();
                String url = cut < 0 ? part : part.substring(cut + 1).trim();
                if (!url.startsWith("http")) continue;
                if (name.isEmpty()) name = "第" + (eps.size() + 1) + "集";
                if (MEDIA.matcher(url).find()) playable++;
                eps.add(new Episode(name, url));
            }
            if (eps.isEmpty()) continue;
            String from = i < froms.length && !froms[i].trim().isEmpty() ? froms[i].trim() : "线路" + (i + 1);
            Line line = new Line(from, eps);
            all.add(line);
            if (playable * 2 >= eps.size()) direct.add(line);
        }
        String content = Html.fromHtml(v.optString("vod_content")).toString()
                .replace('\u00a0', ' ').replaceAll("\\s+", " ").trim();
        return new Detail(video, v.optString("vod_area").trim(), clean(v.optString("vod_actor")),
                clean(v.optString("vod_director")), content, v.optString("type_name").trim(),
                direct.isEmpty() ? all : direct, !direct.isEmpty());
    }

    private static String clean(String s) {
        return s.replaceAll("\\s*,\\s*", " / ").replaceAll("(^[ /]+|[ /]+$)", "").trim();
    }

    // ------------------------------------------------------------------ live lists

    static List<Group> live(String url) throws IOException {
        return parseLive(get(url));
    }

    static List<Group> parseLive(String body) {
        if (body.startsWith("\uFEFF")) body = body.substring(1);
        Map<String, Group> groups = new LinkedHashMap<>();
        Map<String, Map<String, List<String>>> index = new LinkedHashMap<>();
        boolean m3u = body.trim().startsWith("#EXTM3U");
        String group = "频道", pending = null;
        for (String raw : body.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (m3u) {
                if (line.startsWith("#EXTINF")) {
                    int comma = line.lastIndexOf(',');
                    pending = comma < 0 ? "" : line.substring(comma + 1).trim();
                    String g = attr(line, "group-title");
                    group = g.isEmpty() ? "频道" : g;
                } else if (!line.startsWith("#") && pending != null) {
                    add(groups, index, group, pending.isEmpty() ? "频道" : pending, line);
                    pending = null;
                }
            } else {
                int comma = line.indexOf(',');
                if (comma < 0) continue;
                String name = line.substring(0, comma).trim(), rest = line.substring(comma + 1).trim();
                if (rest.equals("#genre#")) { group = name.isEmpty() ? "频道" : name; continue; }
                for (String u : rest.split("#")) add(groups, index, group, name, u.trim());
            }
        }
        List<Group> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, List<String>>> g : index.entrySet()) {
            Group target = groups.get(g.getKey());
            for (Map.Entry<String, List<String>> ch : g.getValue().entrySet())
                target.channels.add(new Episode(ch.getKey(), android.text.TextUtils.join("#", ch.getValue())));
            if (!target.channels.isEmpty()) out.add(target);
        }
        return out;
    }

    private static void add(Map<String, Group> groups, Map<String, Map<String, List<String>>> index,
                            String group, String name, String url) {
        if (!(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("rtmp://")
                || url.startsWith("rtsp://"))) return;
        if (!groups.containsKey(group)) {
            groups.put(group, new Group(group));
            index.put(group, new LinkedHashMap<>());
        }
        Map<String, List<String>> channels = index.get(group);
        List<String> urls = channels.get(name);
        if (urls == null) channels.put(name, urls = new ArrayList<>());
        if (!urls.contains(url)) urls.add(url);
    }

    private static String attr(String line, String key) {
        int i = line.indexOf(key + "=\"");
        if (i < 0) return "";
        int start = i + key.length() + 2, end = line.indexOf('"', start);
        return end < 0 ? "" : line.substring(start, end).trim();
    }

    // ------------------------------------------------------------------ http

    static String get(String address) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection c = null;
            try {
                URL url = new URL(address);
                for (int hop = 0; hop < 5; hop++) {
                    c = (HttpURLConnection) url.openConnection();
                    c.setConnectTimeout(9000);
                    c.setReadTimeout(15000);
                    c.setInstanceFollowRedirects(false);
                    c.setRequestProperty("User-Agent", UA);
                    c.setRequestProperty("Accept", "*/*");
                    int code = c.getResponseCode();
                    if (code / 100 == 3 && c.getHeaderField("Location") != null) {
                        url = new URL(url, c.getHeaderField("Location"));  // also http <-> https
                        c.disconnect();
                        continue;
                    }
                    if (code != 200) throw new IOException("服务器返回 " + code);
                    try (InputStream in = c.getInputStream()) {
                        return new String(readAll(in), StandardCharsets.UTF_8);
                    }
                }
                throw new IOException("重定向次数过多");
            } catch (IOException e) {
                last = e;
            } finally {
                if (c != null) c.disconnect();
            }
        }
        throw last;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static String friendly(Throwable e) {
        if (e instanceof java.net.UnknownHostException) return "无法连接网络，请检查电视联网";
        if (e instanceof java.net.SocketTimeoutException) return "连接超时，源站可能繁忙";
        if (e instanceof javax.net.ssl.SSLException) return "安全连接失败，请检查电视日期时间";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "加载失败" : m;
    }
}
