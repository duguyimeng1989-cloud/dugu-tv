package cn.tvbox.living;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.bumptech.glide.Glide;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static android.widget.LinearLayout.HORIZONTAL;
import static android.widget.LinearLayout.VERTICAL;

abstract class TvScreen extends Activity {
    static final int INK = 0xff0a101d, MINT = 0xff63e9be, WHITE = 0xfff5f8ff,
            MUTED = 0xffa5b4c9, PANEL = 0xff1b283b, TEAL = 0xff123c3c;
    private float scale;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        immersive();
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        scale = Math.min(m.widthPixels / 960f, m.heightPixels / 540f);
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (focus) immersive();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    int u(int size) { return Math.round(size * scale); }

    void pad(View v, int x, int y) { v.setPadding(u(x), u(y), u(x), u(y)); }

    GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(u(radius));
        return g;
    }

    LinearLayout box(int direction) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(direction);
        row.setGravity(direction == HORIZONTAL ? Gravity.CENTER_VERTICAL : Gravity.START);
        return row;
    }

    TextView text(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(size));
        t.setTextColor(color);
        t.setText(s);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    void gap(LinearLayout row, int size) { row.addView(new View(this), u(size), u(size)); }

    void stretch(LinearLayout row, View item) {
        row.addView(item, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
    }

    TextView action(String name, boolean active, Runnable click) {
        TextView t = text(name, 15, active ? MINT : WHITE, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(shape(active ? TEAL : PANEL, 8));
        t.setMinHeight(u(38));
        pad(t, 14, 7);
        t.setFocusable(true);
        t.setOnClickListener(v -> click.run());
        t.setOnFocusChangeListener((v, focus) -> {
            t.setBackground(shape(focus ? MINT : active ? TEAL : PANEL, 8));
            t.setTextColor(focus ? INK : active ? MINT : WHITE);
        });
        return t;
    }

    LinearLayout scroll(LinearLayout parent, boolean horizontal) {
        FrameLayout container = horizontal ? new HorizontalScrollView(this) : new ScrollView(this);
        container.setFocusable(false);
        container.setHorizontalScrollBarEnabled(false);
        container.setVerticalScrollBarEnabled(false);
        container.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout content = box(horizontal ? HORIZONTAL : VERTICAL);
        container.addView(content, horizontal ? WRAP_CONTENT : MATCH_PARENT, WRAP_CONTENT);
        parent.addView(container, MATCH_PARENT, horizontal ? WRAP_CONTENT : MATCH_PARENT);
        return content;
    }

    LinearLayout rail(LinearLayout parent) {
        LinearLayout row = scroll(parent, true);
        pad(row, 0, 4);
        return row;
    }

    void item(LinearLayout row, View view) {
        if (row.getChildCount() > 0) gap(row, 8);
        row.addView(view);
    }

    interface Cell { View create(int index); }

    void grid(LinearLayout parent, int count, int columns, Cell factory) {
        for (int i = 0; i < count; i += columns) {
            LinearLayout row = box(HORIZONTAL);
            pad(row, 0, 4);
            for (int j = 0; j < columns; j++) {
                if (j > 0) gap(row, 8);
                stretch(row, i + j < count ? factory.create(i + j) : new View(this));
            }
            parent.addView(row);
        }
    }

    ImageView art(Catalog.Video v) {
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(shape(PANEL, 8));
        cover.setClipToOutline(true);
        cover.setContentDescription(v.title);
        if (v.pic.startsWith("https://") || v.pic.startsWith("http://")) {
            Glide.with(this).load(v.pic).centerCrop().placeholder(R.drawable.icon)
                    .error(R.drawable.icon).into(cover);
        } else cover.setImageResource(R.drawable.icon);
        return cover;
    }

    View poster(Catalog.Video v, String note, Runnable click) {
        LinearLayout card = box(VERTICAL);
        card.setBackground(shape(Color.TRANSPARENT, 11));
        pad(card, 3, 3);
        card.setFocusable(true);
        card.setOnClickListener(view -> click.run());
        FrameLayout frame = new FrameLayout(this);
        frame.addView(art(v), MATCH_PARENT, MATCH_PARENT);
        if (!note.isEmpty()) {
            TextView badge = text(note, 12, WHITE, true);
            badge.setGravity(Gravity.BOTTOM | Gravity.END);
            badge.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0x00101a28, 0xec060c18}));
            pad(badge, 7, 6);
            frame.addView(badge, new FrameLayout.LayoutParams(MATCH_PARENT, u(44), Gravity.BOTTOM));
        }
        card.addView(frame, MATCH_PARENT, u(178));
        TextView title = text(v.title, 15, WHITE, true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        pad(title, 3, 0);
        card.addView(title, MATCH_PARENT, u(31));
        card.setOnFocusChangeListener((view, focus) -> {
            card.setBackground(shape(focus ? MINT : Color.TRANSPARENT, 11));
            title.setTextColor(focus ? INK : WHITE);
        });
        return card;
    }
}
