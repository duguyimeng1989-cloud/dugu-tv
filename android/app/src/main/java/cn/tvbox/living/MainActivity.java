package cn.tvbox.living;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;

import java.text.SimpleDateFormat;
import java.io.File;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static android.widget.LinearLayout.HORIZONTAL;
import static android.widget.LinearLayout.VERTICAL;
import static cn.tvbox.living.Catalog.*;

/** Home, categories, search, live and "mine" tabs plus the detail page, all driven by the D-pad. */
public final class MainActivity extends TvScreen {
    private static final String[] TABS = {"首页", "分类", "搜索", "直播", "我的"};
    private static final int HOME = 0, BROWSE = 1, SEARCH = 2, LIVE = 3, MINE = 4;
    private static final int CARD = 122, COLUMNS = 7, EPISODE_PAGE = 100;

    // Let each bundled site respond independently, even if several are slow.
    private final ExecutorService pool = Executors.newFixedThreadPool(10);
    private final Handler main = new Handler(Looper.getMainLooper());
    private Catalog catalog;
    private Library library;
    private SharedPreferences prefs;

    private FrameLayout root, body;
    private LinearLayout shell, homeRecent;
    private TextView clock;
    private final TextView[] tabs = new TextView[TABS.length];
    private final View[] pages = new View[TABS.length];
    private int tab = -1;
    private final List<View[]> stack = new ArrayList<>();   // {page, focus to restore}
    private long backAt;
    private int searchRun, browseRun;
    private TextView updateStatus, updateAction;
    private UpdateManager.Release availableUpdate;
    private File pendingInstall;
    private String updateMessage = "正在检查更新…";
    private boolean updateChecking, updateInProgress;

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("library", MODE_PRIVATE);
        root = new FrameLayout(this);
        root.setBackgroundColor(INK);
        setContentView(root);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener(this::focusMoved);
        start();
    }

    private void start() {
        root.removeAllViews();
        try {
            catalog = Catalog.load(this);
        } catch (Exception e) {
            LinearLayout box = box(VERTICAL);
            box.setGravity(Gravity.CENTER);
            box.addView(text("配置文件读取失败", 26, WHITE, true));
            gap(box, 12);
            box.addView(text(Catalog.friendly(e), 16, MUTED, false));
            gap(box, 18);
            TextView retry = action("重试", false, this::start);
            box.addView(retry);
            root.addView(box, MATCH_PARENT, MATCH_PARENT);
            retry.requestFocus();
            return;
        }
        library = new Library(prefs, catalog);
        catalog.filterCommentary = prefs.getBoolean("filterCommentary", true);
        shell = box(VERTICAL);
        LinearLayout header = box(HORIZONTAL);
        header.setPadding(u(32), u(16), u(32), u(8));
        header.addView(text("TVBox", 22, MINT, true));
        gap(header, 22);
        for (int i = 0; i < TABS.length; i++) {
            TextView t = text(TABS[i], 17, MUTED, true);
            t.setGravity(Gravity.CENTER);
            pad(t, 15, 7);
            t.setFocusable(true);
            final int index = i;
            t.setOnClickListener(v -> { showTab(index); focusInto(body); });
            tabs[i] = t;
            header.addView(t);
            gap(header, 4);
        }
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        clock = text("", 18, WHITE, true);
        header.addView(clock);
        shell.addView(header, MATCH_PARENT, WRAP_CONTENT);
        body = new FrameLayout(this);
        shell.addView(body, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        root.addView(shell, MATCH_PARENT, MATCH_PARENT);
        showTab(HOME);
        tabs[HOME].requestFocus();
        main.post(ticker);
        checkForUpdates();
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            clock.setText(new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date()));
            main.postDelayed(this, 15000);
        }
    };

    @Override protected void onResume() {
        super.onResume();
        if (pendingInstall != null && (Build.VERSION.SDK_INT < 26
                || getPackageManager().canRequestPackageInstalls())) {
            File apk = pendingInstall;
            pendingInstall = null;
            openInstaller(apk);
        }
        if (library == null) return;
        if (homeRecent != null && !homeRecent.hasFocus()) fillRecent();
        if (tab != MINE) pages[MINE] = null;
        View top = stack.isEmpty() ? null : stack.get(stack.size() - 1)[0];
        if (top != null && top.getTag() instanceof Runnable) ((Runnable) top.getTag()).run();
    }

    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        pool.shutdownNow();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (pop()) return;
        if (tab < 0) { super.onBackPressed(); return; }
        if (getCurrentFocus() != tabs[tab]) {
            tabs[tab].requestFocus();
            return;
        }
        if (tab != HOME) {
            tabs[HOME].requestFocus();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - backAt < 2200) {
            finish();
            return;
        }
        backAt = now;
        Toast.makeText(this, "再按一次返回键退出", Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ tabs and page stack

    private int tabIndex(View v) {
        for (int i = 0; i < tabs.length; i++) if (v != null && tabs[i] == v) return i;
        return -1;
    }

    // Moving up out of a page lands on the current tab, moving along the bar switches tabs.
    private void focusMoved(View old, View now) {
        int to = tabIndex(now);
        if (to >= 0 && old != null && tabIndex(old) < 0 && to != tab && tab >= 0) {
            main.post(() -> tabs[tab].requestFocus());
            return;
        }
        if (to >= 0) showTab(to);
        styleTabs();
    }

    private void styleTabs() {
        for (int i = 0; i < tabs.length; i++) {
            TextView t = tabs[i];
            if (t == null) continue;
            boolean focus = t.isFocused(), selected = i == tab;
            t.setBackground(shape(focus ? MINT : selected ? TEAL : 0x00000000, 8));
            t.setTextColor(focus ? INK : selected ? MINT : MUTED);
        }
    }

    private void showTab(int i) {
        if (tab == i && pages[i] != null && pages[i].getParent() == body) return;
        tab = i;
        if (pages[i] == null) pages[i] = switch (i) {
            case HOME -> buildHome();
            case BROWSE -> buildBrowse();
            case SEARCH -> buildSearch();
            case LIVE -> buildLive();
            default -> buildMine();
        };
        body.removeAllViews();
        body.addView(pages[i], MATCH_PARENT, MATCH_PARENT);
        styleTabs();
    }

    private void focusInto(ViewGroup page) {
        page.post(() -> {
            ArrayList<View> all = page.getFocusables(View.FOCUS_DOWN);
            if (!all.isEmpty()) all.get(0).requestFocus();
        });
    }

    private void push(View page) {
        View focus = getCurrentFocus();
        (stack.isEmpty() ? shell : stack.get(stack.size() - 1)[0]).setVisibility(View.GONE);
        stack.add(new View[]{page, focus});
        page.setBackgroundColor(INK);
        root.addView(page, MATCH_PARENT, MATCH_PARENT);
    }

    private boolean pop() {
        if (stack.isEmpty()) return false;
        View[] entry = stack.remove(stack.size() - 1);
        root.removeView(entry[0]);
        (stack.isEmpty() ? shell : stack.get(stack.size() - 1)[0]).setVisibility(View.VISIBLE);
        if (entry[1] != null && entry[1].isAttachedToWindow()) entry[1].requestFocus();
        else if (tab >= 0 && stack.isEmpty()) tabs[tab].requestFocus();
        return true;
    }

    // ------------------------------------------------------------------ async and small views

    interface Job<T> { T run() throws Exception; }
    interface Then<T> { void accept(T value); }

    private <T> void async(Job<T> job, Then<T> ok, Then<String> fail) {
        pool.execute(() -> {
            try {
                T value = job.run();
                main.post(() -> { if (!isDestroyed()) ok.accept(value); });
            } catch (Exception e) {
                String message = Catalog.friendly(e);
                main.post(() -> { if (!isDestroyed()) fail.accept(message); });
            }
        });
    }

    private TextView note(String s) {
        TextView t = text(s, 15, MUTED, false);
        pad(t, 4, 10);
        return t;
    }

    private TextView heading(LinearLayout parent, String title) {
        TextView t = text(title, 19, WHITE, true);
        t.setPadding(u(34), u(14), u(32), u(6));
        parent.addView(t, MATCH_PARENT, WRAP_CONTENT);
        return t;
    }

    private LinearLayout padded(LinearLayout row) {
        row.setPadding(u(32), u(5), u(32), u(5));
        return row;
    }

    private LinearLayout vpage(View[] holder) {
        LinearLayout page = box(VERTICAL);
        holder[0] = page;
        LinearLayout content = scroll(page, false);
        content.setPadding(0, 0, 0, u(30));
        return content;
    }

    private void railCard(LinearLayout rail, View card) {
        if (rail.getChildCount() > 0) gap(rail, 8);
        rail.addView(card, new LinearLayout.LayoutParams(u(CARD), WRAP_CONTENT));
    }

    private View moreCard(Runnable click) {
        TextView t = action("更多  ›", false, click);
        t.setMinHeight(u(178 + 31 + 6));
        return t;
    }

    private void listen(TextView view, Runnable onFocus) {
        View.OnFocusChangeListener style = view.getOnFocusChangeListener();
        view.setOnFocusChangeListener((v, f) -> {
            if (style != null) style.onFocusChange(v, f);
            if (f) onFocus.run();
        });
    }

    private void retry(LinearLayout into, String error, Runnable again) {
        into.removeAllViews();
        into.addView(note(error + "   "));
        into.addView(action("重试", false, () -> {
            into.removeAllViews();
            into.addView(note("加载中…"));
            again.run();
        }));
    }

    /** Fills a grid row by row so later pages can continue the last half-empty row. */
    private final class Grid {
        final LinearLayout list;
        final int columns;
        LinearLayout row;
        int filled;

        Grid(LinearLayout list, int columns) {
            this.list = list;
            this.columns = columns;
        }

        void add(View cell) {
            if (row == null || filled == columns) {
                row = box(HORIZONTAL);
                row.setPadding(u(32), u(4), u(32), u(4));
                for (int j = 0; j < columns; j++) {
                    if (j > 0) gap(row, 8);
                    stretch(row, new View(MainActivity.this));
                }
                list.addView(row, MATCH_PARENT, WRAP_CONTENT);
                filled = 0;
            }
            int at = filled * 2;
            row.removeViewAt(at);
            row.addView(cell, at, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            filled++;
        }
    }

    /** Paged poster grid of one site / category, with a "load more" button. */
    private void feed(LinearLayout parent, Site site, String typeId) {
        LinearLayout list = box(VERTICAL), footer = box(HORIZONTAL);
        footer.setGravity(Gravity.CENTER);
        pad(footer, 0, 8);
        parent.addView(list, MATCH_PARENT, WRAP_CONTENT);
        parent.addView(footer, MATCH_PARENT, WRAP_CONTENT);
        Grid grid = new Grid(list, COLUMNS);
        int[] loaded = {0};
        Runnable[] next = new Runnable[1];
        next[0] = () -> {
            boolean keepFocus = footer.hasFocus();
            footer.removeAllViews();
            footer.addView(note("加载中…"));
            async(() -> catalog.list(site, typeId, loaded[0] + 1), p -> {
                footer.removeAllViews();
                loaded[0] = p.page;
                View first = null;
                for (Video v : p.items) {
                    View card = poster(v, v.remark, () -> openDetail(v));
                    grid.add(card);
                    if (first == null) first = card;
                }
                if (p.items.isEmpty()) {
                    if (p.more()) footer.addView(action("本页没有可显示影片，加载下一页", false, next[0]));
                    else footer.addView(note(p.page == 1 ? "这个分类暂时没有内容" : "已经到底了"));
                } else if (p.more()) footer.addView(action("加载更多   第 " + (p.page + 1) + " / "
                        + p.pageCount + " 页", false, next[0]));
                else footer.addView(note("已经到底了"));
                if (keepFocus && first != null) first.requestFocus();
            }, error -> retry(footer, error, next[0]));
        };
        next[0].run();
    }

    // ------------------------------------------------------------------ home

    private View buildHome() {
        View[] page = new View[1];
        LinearLayout content = vpage(page);
        homeRecent = box(VERTICAL);
        content.addView(homeRecent, MATCH_PARENT, WRAP_CONTENT);
        fillRecent();
        for (Section s : catalog.sections) {
            heading(content, s.title);
            LinearLayout rail = padded(rail(content));
            rail.addView(note("加载中…"));
            loadRail(rail, s);
        }
        return page[0];
    }

    private void loadRail(LinearLayout rail, Section s) {
        async(() -> catalog.list(s.site, s.typeId, 1), p -> {
            rail.removeAllViews();
            if (p.items.isEmpty()) {
                rail.addView(note("暂时没有内容"));
                return;
            }
            for (Video v : p.items) railCard(rail, poster(v, v.remark, () -> openDetail(v)));
            railCard(rail, moreCard(() -> openGrid(s.title, s.site, s.typeId)));
        }, error -> retry(rail, s.site.name + "：" + error, () -> loadRail(rail, s)));
    }

    private void fillRecent() {
        homeRecent.removeAllViews();
        List<Video> recent = library.read(Library.RECENT);
        if (recent.isEmpty()) return;
        heading(homeRecent, "继续观看");
        LinearLayout rail = padded(rail(homeRecent));
        for (int i = 0; i < recent.size() && i < 20; i++) {
            Video v = recent.get(i);
            railCard(rail, poster(v, PlaybackActivity.lastEpisode(this, Library.key(v)), () -> openDetail(v)));
        }
    }

    private void openGrid(String title, Site site, String typeId) {
        View[] page = new View[1];
        LinearLayout content = vpage(page);
        TextView head = heading(content, title + "   ·   " + site.name);
        head.setPadding(u(34), u(22), u(32), u(8));
        push(page[0]);
        feed(content, site, typeId);
        focusWhenReady(content);
    }

    private void focusWhenReady(ViewGroup content) {
        final long until = SystemClock.uptimeMillis() + 20000;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (!content.isAttachedToWindow() || content.hasFocus()) return;
                ArrayList<View> all = content.getFocusables(View.FOCUS_DOWN);
                if (!all.isEmpty()) all.get(0).requestFocus();
                else if (SystemClock.uptimeMillis() < until) main.postDelayed(this, 200);
            }
        }, 200);
    }

    // ------------------------------------------------------------------ browse by category

    private View buildBrowse() {
        LinearLayout page = box(VERTICAL);
        if (catalog.sites.isEmpty()) {
            page.addView(note("    配置里没有可用的点播源"));
            return page;
        }
        LinearLayout sites = padded(rail(page)), types = padded(rail(page));
        LinearLayout content = scroll(page, false);
        int initial = Math.max(0, prefs.getInt("browse/site", 0)) % catalog.sites.size();
        selectSite(sites, types, content, initial, false);
        return page;
    }

    private void selectSite(LinearLayout sites, LinearLayout types, LinearLayout content, int index,
                            boolean focus) {
        final int run = ++browseRun;
        prefs.edit().putInt("browse/site", index).apply();
        sites.removeAllViews();
        TextView active = null;
        for (int i = 0; i < catalog.sites.size(); i++) {
            final int n = i;
            TextView chip = action(catalog.sites.get(i).name, i == index,
                    () -> selectSite(sites, types, content, n, true));
            item(sites, chip);
            if (i == index) active = chip;
        }
        if (focus && active != null) active.requestFocus();
        Site site = catalog.sites.get(index);
        types.removeAllViews();
        types.addView(note("正在读取分类…"));
        content.removeAllViews();
        async(() -> catalog.categories(site), list -> {
            if (run != browseRun) return;
            List<Category> shown = new ArrayList<>();
            shown.add(new Category("", "最新", "0"));
            for (Category c : list) {
                boolean parentWithChildren = false;
                if ("0".equals(c.parent)) for (Category x : list) if (c.id.equals(x.parent)) parentWithChildren = true;
                if (!parentWithChildren) shown.add(c);
            }
            selectType(types, content, site, shown, 0, false);
        }, error -> {
            if (run != browseRun) return;
            types.removeAllViews();
            types.addView(note(site.name + "：" + error + "   "));
            types.addView(action("重试", false, () -> selectSite(sites, types, content, index, true)));
        });
    }

    private void selectType(LinearLayout types, LinearLayout content, Site site, List<Category> shown,
                            int index, boolean focus) {
        types.removeAllViews();
        TextView active = null;
        for (int i = 0; i < shown.size(); i++) {
            final int n = i;
            TextView chip = action(shown.get(i).name, i == index,
                    () -> selectType(types, content, site, shown, n, true));
            item(types, chip);
            if (i == index) active = chip;
        }
        if (focus && active != null) active.requestFocus();
        content.removeAllViews();
        feed(content, site, shown.get(index).id);
    }

    // ------------------------------------------------------------------ search

    private View buildSearch() {
        LinearLayout page = box(VERTICAL);
        LinearLayout bar = box(HORIZONTAL);
        bar.setPadding(u(32), u(8), u(32), u(4));
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(17));
        input.setTextColor(WHITE);
        input.setHintTextColor(MUTED);
        input.setHint("输入片名，按确定键弹出键盘");
        input.setBackground(shape(PANEL, 8));
        pad(input, 14, 6);
        input.setOnFocusChangeListener((v, f) -> input.setBackground(shape(f ? TEAL : PANEL, 8)));
        bar.addView(input, new LinearLayout.LayoutParams(0, u(42), 1));
        gap(bar, 10);
        LinearLayout history = padded(rail(page));
        LinearLayout results = scroll(page, false);
        Runnable go = () -> search(input, history, results, input.getText().toString().trim());
        input.setOnEditorActionListener((v, id, e) -> {
            boolean enter = e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && e.getAction() == KeyEvent.ACTION_DOWN;
            if (id == EditorInfo.IME_ACTION_SEARCH || id == EditorInfo.IME_ACTION_DONE || enter) {
                go.run();
                return true;
            }
            return false;
        });
        bar.addView(action("搜索", false, go));
        page.addView(bar, 0, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        fillHistory(input, history, results);
        results.addView(note("    在 " + searchableCount() + " 个点播源里同时搜索，结果按源分组显示"));
        return page;
    }

    private int searchableCount() {
        int n = 0;
        for (Site s : catalog.sites) if (s.searchable) n++;
        return n;
    }

    private List<String> searches() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs.getString("searches", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.optString(i));
        } catch (org.json.JSONException ignored) { }
        return out;
    }

    private void fillHistory(EditText input, LinearLayout history, LinearLayout results) {
        history.removeAllViews();
        List<String> words = searches();
        if (words.isEmpty()) return;
        history.addView(text("最近搜索", 14, MUTED, false));
        gap(history, 8);
        for (String w : words) {
            item(history, action(w, false, () -> {
                input.setText(w);
                search(input, history, results, w);
            }));
        }
        item(history, action("清空", false, () -> {
            prefs.edit().remove("searches").apply();
            history.removeAllViews();
            input.requestFocus();
        }));
    }

    private void search(EditText input, LinearLayout history, LinearLayout results, String word) {
        if (word.isEmpty()) {
            input.requestFocus();
            ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            return;
        }
        ((InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(input.getWindowToken(), 0);
        List<String> words = searches();
        words.remove(word);
        words.add(0, word);
        JSONArray save = new JSONArray();
        for (int i = 0; i < words.size() && i < 12; i++) save.put(words.get(i));
        prefs.edit().putString("searches", save.toString()).apply();
        fillHistory(input, history, results);

        final int run = ++searchRun;
        results.removeAllViews();
        TextView summary = note("    正在搜索「" + word + "」…");
        results.addView(summary);
        int[] pending = {searchableCount()}, found = {0}, failed = {0};
        Runnable updateSummary = () -> {
            String message = "    「" + word + "」已找到 " + found[0] + " 条";
            if (pending[0] > 0) message += "，还有 " + pending[0] + " 个源在搜索…";
            else if (failed[0] == searchableCount()) message = "    所有源连接失败，请检查网络后重试";
            else if (failed[0] > 0) message += "，" + failed[0] + " 个源未响应";
            else if (found[0] == 0) message = "    没有找到「" + word + "」，换个关键词试试";
            summary.setText(message);
        };
        boolean[] focused = {false};
        for (Site site : catalog.sites) {
            if (!site.searchable) continue;
            TextView head = heading(results, site.name + "   ·   搜索中…");
            LinearLayout rail = padded(rail(results));
            async(() -> catalog.search(site, word, 1), p -> {
                if (run != searchRun) return;
                pending[0]--;
                found[0] += p.items.size();
                if (p.items.isEmpty()) {
                    head.setVisibility(View.GONE);
                    ((View) rail.getParent()).setVisibility(View.GONE);
                } else {
                    head.setText(site.name + "   ·   " + p.items.size() + " 条" + (p.more() ? "+" : ""));
                    for (Video v : p.items) {
                        String badge = v.remark.isEmpty() ? v.genre : v.remark;
                        railCard(rail, poster(v, badge, () -> openDetail(v)));
                    }
                    if (!focused[0] && !input.hasFocus() && !history.hasFocus()) {
                        focused[0] = true;
                        rail.getChildAt(0).requestFocus();
                    }
                }
                updateSummary.run();
            }, error -> {
                if (run != searchRun) return;
                pending[0]--;
                head.setText(site.name + "   ·   " + error);
                head.setTextColor(MUTED);
                ((View) rail.getParent()).setVisibility(View.GONE);
                failed[0]++;
                updateSummary.run();
            });
        }
        if (pending[0] == 0) summary.setText("    配置里没有支持搜索的源");
    }

    // ------------------------------------------------------------------ live

    private List<Group> liveGroups;
    private int liveSource;

    private View buildLive() {
        LinearLayout page = box(HORIZONTAL);
        page.setPadding(u(32), u(6), u(32), 0);
        page.setGravity(Gravity.TOP);
        if (catalog.lives.isEmpty()) {
            page.addView(note("配置里没有直播清单"));
            return page;
        }
        LinearLayout left = box(VERTICAL);
        page.addView(left, new LinearLayout.LayoutParams(u(190), MATCH_PARENT));
        gap(page, 16);
        LinearLayout right = box(VERTICAL);
        page.addView(right, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        LinearLayout groups = scroll(left, false);
        LinearLayout channels = scroll(right, false);
        loadLive(groups, channels);
        return page;
    }

    private void loadLive(LinearLayout groups, LinearLayout channels) {
        groups.removeAllViews();
        channels.removeAllViews();
        if (catalog.lives.size() > 1) {
            for (int i = 0; i < catalog.lives.size(); i++) {
                final int n = i;
                TextView t = action(catalog.lives.get(i).name, i == liveSource, () -> {
                    liveSource = n;
                    liveGroups = null;
                    loadLive(groups, channels);
                });
                groups.addView(t, MATCH_PARENT, WRAP_CONTENT);
                gap(groups, 6);
            }
            gap(groups, 10);
        }
        if (liveGroups != null) {
            showGroups(groups, channels, liveGroups);
            return;
        }
        Live live = catalog.lives.get(liveSource);
        channels.addView(note("正在读取「" + live.name + "」…"));
        async(() -> Catalog.live(live.url), list -> {
            liveGroups = list;
            showGroups(groups, channels, list);
        }, error -> {
            channels.removeAllViews();
            channels.addView(note("直播清单读取失败：" + error));
            channels.addView(action("重试", false, () -> loadLive(groups, channels)));
        });
    }

    private void showGroups(LinearLayout groups, LinearLayout channels, List<Group> list) {
        channels.removeAllViews();
        if (list.isEmpty()) {
            channels.addView(note("清单里没有可用的频道"));
            return;
        }
        String lastGroup = prefs.getString("live/group", "");
        int start = 0;
        for (int i = 0; i < list.size(); i++) if (list.get(i).name.equals(lastGroup)) start = i;
        int[] shown = {-1};
        for (int i = 0; i < list.size(); i++) {
            Group g = list.get(i);
            final int n = i;
            TextView t = action(g.name + "  (" + g.channels.size() + ")", false, () -> focusInto(channels));
            t.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            listen(t, () -> {
                if (shown[0] != n) {
                    shown[0] = n;
                    showChannels(channels, g);
                }
            });
            groups.addView(t, MATCH_PARENT, WRAP_CONTENT);
            gap(groups, 6);
        }
        shown[0] = start;
        showChannels(channels, list.get(start));
    }

    private void showChannels(LinearLayout channels, Group g) {
        channels.removeAllViews();
        ((View) channels.getParent()).scrollTo(0, 0);
        TextView head = text(g.name + "   ·   " + g.channels.size() + " 个频道", 17, WHITE, true);
        pad(head, 2, 6);
        channels.addView(head);
        String last = prefs.getString("live/group", "").equals(g.name) ? prefs.getString("live/channel", "") : "";
        grid(channels, g.channels.size(), 3, i -> {
            Episode ch = g.channels.get(i);
            int sources = ch.url.split("#").length;
            TextView t = action(ch.name + (sources > 1 ? "   · " + sources + "源" : ""), ch.name.equals(last), () -> {
                prefs.edit().putString("live/group", g.name).putString("live/channel", ch.name).apply();
                PlaybackActivity.start(this, g.name, "live", new Line(g.name, g.channels), i, true);
            });
            t.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            return t;
        });
    }

    // ------------------------------------------------------------------ mine

    private View buildMine() {
        View[] page = new View[1];
        LinearLayout content = vpage(page);
        shelf(content, "最近观看", library.read(Library.RECENT), "还没有观看记录");
        shelf(content, "我的收藏", library.read(Library.SAVED), "在影片详情页选择「收藏」即可加到这里");
        heading(content, "内置配置");
        LinearLayout info = box(VERTICAL);
        info.setPadding(u(34), 0, u(32), 0);
        content.addView(info, MATCH_PARENT, WRAP_CONTENT);
        List<String> names = new ArrayList<>();
        for (Site s : catalog.sites) names.add(s.name);
        List<String> lives = new ArrayList<>();
        for (Live l : catalog.lives) lives.add(l.name);
        info.addView(note(catalog.name));
        TextView siteNames = note("点播源 " + catalog.sites.size() + " 个　" + TextUtils.join("、", names));
        siteNames.setSingleLine(false);
        info.addView(siteNames, MATCH_PARENT, WRAP_CONTENT);
        info.addView(note("直播清单 " + catalog.lives.size() + " 个：" + TextUtils.join("、", lives)));
        if (!catalog.skipped.isEmpty())
            info.addView(note("已跳过不支持的源：" + TextUtils.join("、", catalog.skipped)));
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) { }
        info.addView(note("版本 " + version));
        updateStatus = note(updateMessage);
        info.addView(updateStatus);
        LinearLayout actions = padded(box(HORIZONTAL));
        content.addView(actions, MATCH_PARENT, WRAP_CONTENT);
        LinearLayout report = box(VERTICAL);
        report.setPadding(u(34), 0, u(32), 0);
        item(actions, action("过滤解说　" + (catalog.filterCommentary ? "开" : "关"),
                catalog.filterCommentary, () -> {
                    catalog.filterCommentary = !catalog.filterCommentary;
                    prefs.edit().putBoolean("filterCommentary", catalog.filterCommentary).apply();
                    pages[HOME] = null;
                    pages[BROWSE] = null;
                    pages[SEARCH] = null;
                    browseRun++;
                    searchRun++;
                    pages[MINE] = null;
                    tab = -1;
                    showTab(MINE);
                    tabs[MINE].requestFocus();
                }));
        item(actions, action("检测源状态", false, () -> checkSources(report)));
        updateAction = action(updateButtonLabel(), false, this::updateClicked);
        item(actions, updateAction);
        item(actions, action("清空观看记录", false, () -> {
            prefs.edit().remove(Library.RECENT).apply();
            getSharedPreferences("playback", MODE_PRIVATE).edit().clear().apply();
            Toast.makeText(this, "观看记录已清空", Toast.LENGTH_SHORT).show();
            fillRecent();
            pages[MINE] = buildMine();
            tab = -1;
            showTab(MINE);
            tabs[MINE].requestFocus();
        }));
        content.addView(report, MATCH_PARENT, WRAP_CONTENT);
        return page[0];
    }

    private String updateButtonLabel() {
        if (updateInProgress) return "正在下载…";
        if (availableUpdate != null) return "升级到 " + availableUpdate.versionName;
        return "检查更新";
    }

    private void refreshUpdateViews() {
        if (updateStatus != null) updateStatus.setText(updateMessage);
        if (updateAction != null) updateAction.setText(updateButtonLabel());
    }

    private void updateClicked() {
        if (updateChecking || updateInProgress) return;
        if (availableUpdate == null) {
            checkForUpdates();
            return;
        }
        downloadUpdate(availableUpdate);
    }

    private void checkForUpdates() {
        if (updateChecking || updateInProgress) return;
        updateChecking = true;
        updateMessage = "正在检查更新…";
        refreshUpdateViews();
        async(() -> UpdateManager.check(this), release -> {
            updateChecking = false;
            availableUpdate = release;
            updateMessage = release == null ? "当前已是最新版本" : "发现新版本 " + release.versionName;
            refreshUpdateViews();
        }, error -> {
            updateChecking = false;
            updateMessage = "更新检查失败：" + error;
            refreshUpdateViews();
        });
    }

    private void downloadUpdate(UpdateManager.Release release) {
        updateInProgress = true;
        updateMessage = "正在下载新版本 0%";
        refreshUpdateViews();
        async(() -> UpdateManager.download(this, release, percent -> main.post(() -> {
            updateMessage = "正在下载新版本 " + percent + "%";
            refreshUpdateViews();
        })), apk -> {
            updateInProgress = false;
            updateMessage = "下载完成，正在打开系统安装器";
            refreshUpdateViews();
            openInstaller(apk);
        }, error -> {
            updateInProgress = false;
            updateMessage = "升级失败：" + error;
            refreshUpdateViews();
        });
    }

    private void openInstaller(File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstall = apk;
            Toast.makeText(this, "请允许 TVBox 安装应用，返回后会继续升级", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                pendingInstall = null;
                Toast.makeText(this, "请在系统设置中允许 TVBox 安装应用后重试", Toast.LENGTH_LONG).show();
            }
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            startActivity(intent);
        } catch (Exception e) {
            updateMessage = "无法打开系统安装器：" + e.getMessage();
            refreshUpdateViews();
        }
    }

    private void shelf(LinearLayout content, String title, List<Video> items, String empty) {
        heading(content, title + (items.isEmpty() ? "" : "   ·   " + items.size()));
        LinearLayout rail = padded(rail(content));
        if (items.isEmpty()) rail.addView(note(empty));
        for (Video v : items) {
            String badge = PlaybackActivity.lastEpisode(this, Library.key(v));
            railCard(rail, poster(v, badge.isEmpty() ? v.remark : badge, () -> openDetail(v)));
        }
    }

    private TextView sourceStatus(LinearLayout report, String name) {
        TextView line = note(name + "   检测中…");
        line.setFocusable(true);
        line.setOnFocusChangeListener((v, focus) -> {
            line.setTextColor(focus ? MINT : MUTED);
            line.setBackground(focus ? shape(TEAL, 6) : null);
        });
        report.addView(line, MATCH_PARENT, WRAP_CONTENT);
        return line;
    }

    private void checkSources(LinearLayout report) {
        report.removeAllViews();
        for (Site s : catalog.sites) {
            TextView line = sourceStatus(report, s.name);
            long t0 = SystemClock.uptimeMillis();
            async(() -> catalog.list(s, "", 1), p -> line.setText(p.hasResults
                    ? s.name + "   ✓ 列表可用   " + (SystemClock.uptimeMillis() - t0) + " ms"
                    : s.name + "   暂未返回影片"),
                    error -> line.setText(s.name + "   ✗ " + error));
        }
        for (Live l : catalog.lives) {
            TextView line = sourceStatus(report, l.name);
            async(() -> Catalog.live(l.url), groups -> {
                int n = 0;
                for (Group g : groups) n += g.channels.size();
                line.setText(l.name + "   ✓ " + groups.size() + " 个分组，" + n + " 个频道");
            }, error -> line.setText(l.name + "   ✗ " + error));
        }
    }

    // ------------------------------------------------------------------ detail

    private void openDetail(Video v) {
        View[] page = new View[1];
        LinearLayout content = vpage(page);
        content.setPadding(u(36), u(24), u(36), u(30));
        content.addView(note("正在打开《" + v.title + "》…"));
        push(page[0]);
        loadDetail(page[0], content, v);
    }

    private void loadDetail(View page, LinearLayout content, Video v) {
        async(() -> catalog.detail(v), d -> {
            int[] line = {0};
            String saved = prefs.getString("line/" + Library.key(d.video), "");
            for (int i = 0; i < d.lines.size(); i++) if (d.lines.get(i).name.equals(saved)) line[0] = i;
            renderDetail(content, d, line[0], -1, true);
            page.setTag((Runnable) () -> renderDetail(content, d, currentLine(d), -1, true));
        }, error -> {
            content.removeAllViews();
            content.addView(text(v.title, 26, WHITE, true));
            gap(content, 10);
            content.addView(note(v.site.name + "：" + error));
            TextView again = action("重试", false, () -> {
                content.removeAllViews();
                content.addView(note("正在打开《" + v.title + "》…"));
                loadDetail(page, content, v);
            });
            LinearLayout row = box(HORIZONTAL);
            row.addView(again);
            content.addView(row);
            again.requestFocus();
        });
    }

    private int currentLine(Detail d) {
        String saved = prefs.getString("line/" + Library.key(d.video), "");
        for (int i = 0; i < d.lines.size(); i++) if (d.lines.get(i).name.equals(saved)) return i;
        return 0;
    }

    private int resumeIndex(Detail d, Line line) {
        String last = PlaybackActivity.lastEpisode(this, Library.key(d.video));
        for (int i = 0; i < line.episodes.size(); i++) if (line.episodes.get(i).name.equals(last)) return i;
        return -1;
    }

    /** chunk < 0 picks the chunk holding the resume episode. */
    private void renderDetail(LinearLayout content, Detail d, int lineIndex, int chunk, boolean focusPlay) {
        content.removeAllViews();
        Video v = d.video;
        String key = Library.key(v);
        Line line = d.lines.isEmpty() ? null : d.lines.get(Math.min(lineIndex, d.lines.size() - 1));

        LinearLayout top = box(HORIZONTAL);
        top.setGravity(Gravity.TOP);
        content.addView(top, MATCH_PARENT, WRAP_CONTENT);
        top.addView(art(v), new LinearLayout.LayoutParams(u(168), u(236)));
        gap(top, 24);
        LinearLayout info = box(VERTICAL);
        top.addView(info, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        info.addView(text(v.title, 27, WHITE, true));
        gap(info, 10);
        List<String> meta = new ArrayList<>();
        for (String s : new String[]{v.year, d.area, d.type.isEmpty() ? v.genre : d.type, v.remark})
            if (s != null && !s.isEmpty()) meta.add(s);
        meta.add("来源 " + v.site.name);
        info.addView(text(TextUtils.join("   ·   ", meta), 15, MINT, false));
        gap(info, 8);
        if (!d.director.isEmpty()) info.addView(text("导演   " + d.director, 14, MUTED, false));
        if (!d.actor.isEmpty()) {
            gap(info, 4);
            info.addView(text("主演   " + d.actor, 14, MUTED, false));
        }
        if (!d.content.isEmpty()) {
            gap(info, 10);
            TextView about = text(d.content, 14, 0xffc7d1e1, false);
            about.setSingleLine(false);
            about.setMaxLines(4);
            about.setLineSpacing(u(4), 1f);
            info.addView(about, MATCH_PARENT, WRAP_CONTENT);
        }
        gap(info, 16);
        LinearLayout buttons = box(HORIZONTAL);
        info.addView(buttons);
        TextView play = null;
        if (line != null) {
            int resume = resumeIndex(d, line);
            int index = Math.max(resume, 0);
            Episode ep = line.episodes.get(index);
            String label;
            if (resume >= 0) {
                long at = PlaybackActivity.position(this, key, ep.name);
                label = "▶  继续播放  " + ep.name + (at > 0 ? "  " + clock(at) : "");
            } else label = "▶  立即播放" + (line.episodes.size() > 1 ? "  " + ep.name : "");
            final int target = index;
            play = action(label, true, () -> play(d, line, target));
            buttons.addView(play);
            gap(buttons, 10);
        }
        boolean saved = library.saved(v);
        TextView[] fav = new TextView[1];
        fav[0] = action(saved ? "★  已收藏" : "☆  收藏", saved, () -> {
            library.update(Library.SAVED, v, !library.saved(v));
            Toast.makeText(this, library.saved(v) ? "已加入收藏" : "已取消收藏", Toast.LENGTH_SHORT).show();
            renderDetail(content, d, lineIndex, chunk, false);
            content.post(() -> {
                View f = content.findViewWithTag("fav");
                if (f != null) f.requestFocus();
            });
        });
        fav[0].setTag("fav");
        buttons.addView(fav[0]);

        if (line == null) {
            gap(content, 20);
            content.addView(note("这部影片暂时没有播放地址"));
            if (focusPlay) fav[0].requestFocus();
            return;
        }
        if (!d.direct) {
            gap(content, 10);
            content.addView(note("提示：这部影片只有网页播放地址，电视上可能无法直接播放，可以换个源搜索同名影片"));
        }
        if (d.lines.size() > 1) {
            TextView h = text("播放线路", 17, WHITE, true);
            h.setPadding(0, u(18), 0, u(4));
            content.addView(h);
            LinearLayout lines = rail(content);
            for (int i = 0; i < d.lines.size(); i++) {
                final int n = i;
                Line l = d.lines.get(i);
                TextView chip = action(l.name + "  (" + l.episodes.size() + ")", i == lineIndex, () -> {
                    prefs.edit().putString("line/" + key, l.name).apply();
                    renderDetail(content, d, n, -1, false);
                    content.post(() -> {
                        View f = content.findViewWithTag("line" + n);
                        if (f != null) f.requestFocus();
                    });
                });
                chip.setTag("line" + i);
                item(lines, chip);
            }
        }
        int count = line.episodes.size();
        if (count > 1) {
            int resume = resumeIndex(d, line);
            int chunks = (count + EPISODE_PAGE - 1) / EPISODE_PAGE;
            int part = chunk >= 0 ? chunk : Math.max(resume, 0) / EPISODE_PAGE;
            TextView h = text("选集   ·   共 " + count + " 集", 17, WHITE, true);
            h.setPadding(0, u(18), 0, u(4));
            content.addView(h);
            if (chunks > 1) {
                LinearLayout ranges = rail(content);
                for (int c = 0; c < chunks; c++) {
                    final int n = c;
                    String label = (c * EPISODE_PAGE + 1) + " - " + Math.min(count, (c + 1) * EPISODE_PAGE);
                    TextView chip = action(label, c == part, () -> {
                        renderDetail(content, d, lineIndex, n, false);
                        content.post(() -> {
                            View f = content.findViewWithTag("chunk" + n);
                            if (f != null) f.requestFocus();
                        });
                    });
                    chip.setTag("chunk" + c);
                    item(ranges, chip);
                }
            }
            int from = part * EPISODE_PAGE, to = Math.min(count, from + EPISODE_PAGE);
            LinearLayout eps = box(VERTICAL);
            content.addView(eps, MATCH_PARENT, WRAP_CONTENT);
            grid(eps, to - from, 8, i -> {
                int n = from + i;
                return action(line.episodes.get(n).name, n == resume, () -> play(d, line, n));
            });
        }
        if (focusPlay && play != null) play.requestFocus();
    }

    private void play(Detail d, Line line, int index) {
        String key = Library.key(d.video);
        library.update(Library.RECENT, d.video, true);
        prefs.edit().putString("line/" + key, line.name).apply();
        PlaybackActivity.start(this, d.video.title, key, line, index, false);
    }

    private static String clock(long ms) {
        long s = ms / 1000;
        return (s >= 3600 ? s / 3600 + ":" : "") + String.format(Locale.ROOT, "%02d:%02d", s / 60 % 60, s % 60);
    }
}
