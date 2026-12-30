package com.vdisp.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 虚拟屏小窗 UI（v3，CodexGo 虚拟屏 PiP 风格）。
 *
 * 三态：
 *  - EXPANDED：44dp 顶栏（状态点 + 名称/副标题 + 实时胶囊 + X 退出/收起按钮） + 画面区 + 右下角缩放手柄
 *  - MINI：小窗预览（无顶栏），右上角小 X（→胶囊），底部「点此展开」提示
 *  - CAPSULE：药丸胶囊（状态点 + 虚拟屏），点按展开
 * 没有底部 dock（声音/大小/关闭等）。
 *
 * 暗色玻璃色板与部分尺寸常量（GLASS/GLASS_EDGE/WELL/CHIP_BG/CHIP_EDGE、
 * HEADER_HEIGHT_DP=44）借用自 CodexGo（Apache-2.0，Copyright (c) 2026 张重阳），
 * 详见 THIRD_PARTY_NOTICES.md 与 licenses/Apache-2.0.txt。
 */
public final class WindowChrome {

    public static final int MODE_EXPANDED = 0;
    public static final int MODE_MINI = 1;
    public static final int MODE_CAPSULE = 2;

    // CodexGo 暗色玻璃色板
    public static final int GLASS = 0xff1e2026;
    public static final int GLASS_EDGE = 0xff3e434f;
    public static final int WELL = 0xff101216;
    public static final int CHIP_BG = 0xff2a2e37;
    public static final int CHIP_EDGE = 0xff454b58;
    public static final int INK = 0xfff1f3f8;
    public static final int INK2 = 0xff9aa3b2;
    public static final int LIVE = 0xff34d399;
    public static final int LIVE_SOFT = 0x2634d399;

    public static final int HEADER_HEIGHT_DP = 44;

    public interface RootConfigListener { void onRootConfigurationChanged(android.content.res.Configuration cfg); }
    public RootConfigListener configListener;

    /** 根容器：感知窗口所在 display 的配置变化（旋转等）。 */
    public final class RootLayout extends FrameLayout {
        public RootLayout(Context context) { super(context); }
        @Override
        protected void onConfigurationChanged(android.content.res.Configuration newConfig) {
            super.onConfigurationChanged(newConfig);
            if (configListener != null) configListener.onRootConfigurationChanged(newConfig);
        }
    }

    public final FrameLayout root;
    public final FrameLayout card;
    public final LinearLayout expanded;
    public final LinearLayout header;
    public final TextView title;
    public final TextView subtitle;
    public final TextView pill;
    public final View quitBtn;
    public final View closeBtn;
    public final FrameLayout stage;
    public final TextureView texture;
    public final View corner;
    public final View miniClose;
    public final TextView miniHint;
    public final LinearLayout capsule;
    public final TextView capsuleText;
    public final TextView errorLabel;

    private final GradientDrawable cardBg;
    private final GradientDrawable stageBg;
    private final float density;
    private int mode = MODE_EXPANDED;
    private boolean compact = false;
    private boolean narrow = false;
    private String subtitleFull = "1080×2400";
    private String subtitleCompact = "1080×2400";

    public WindowChrome(Context context) {
        density = context.getResources().getDisplayMetrics().density;

        root = new RootLayout(context);
        root.setClipChildren(true);

        card = new FrameLayout(context);
        cardBg = rounded(GLASS, GLASS_EDGE, dp(18), dp(1));
        card.setBackground(cardBg);
        card.setClipToOutline(true);
        card.setClipChildren(true);
        root.addView(card, new FrameLayout.LayoutParams(-1, -1));

        // ---- 展开层：顶栏 + 画面 ----
        expanded = new LinearLayout(context);
        expanded.setOrientation(LinearLayout.VERTICAL);
        card.addView(expanded, new FrameLayout.LayoutParams(-1, -1));

        header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(10), 0, dp(6), 0);
        expanded.addView(header, new LinearLayout.LayoutParams(-1, dp(HEADER_HEIGHT_DP)));

        View dot = new View(context);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(LIVE);
        dot.setBackground(dotBg);
        header.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tclp = new LinearLayout.LayoutParams(0, -2, 1f);
        tclp.leftMargin = dp(6);
        header.addView(titleCol, tclp);

        title = new TextView(context);
        title.setText("虚拟屏");
        title.setTextColor(INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setSingleLine(true);
        titleCol.addView(title);

        subtitle = new TextView(context);
        subtitle.setText("1080×2400");
        subtitle.setTextColor(INK2);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        subtitle.setSingleLine(true);
        titleCol.addView(subtitle);

        // 关闭虚拟屏按钮：固定在「实时」胶囊左侧
        quitBtn = new GlyphView(context, GlyphView.GLYPH_POWER);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(30), dp(30));
        qlp.rightMargin = dp(6);
        header.addView(quitBtn, qlp);

        pill = new TextView(context);
        pill.setText("实时");
        pill.setTextColor(LIVE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        pill.setTypeface(pill.getTypeface(), android.graphics.Typeface.BOLD);
        pill.setScaleY(1f);
        pill.setGravity(Gravity.CENTER);
        pill.setBackground(rounded(LIVE_SOFT, 0, dp(9), 0));
        pill.setPadding(dp(7), dp(2), dp(7), dp(2));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
        plp.rightMargin = dp(6);
        header.addView(pill, plp);

        closeBtn = new GlyphView(context, GlyphView.GLYPH_X);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(30), dp(30));
        header.addView(closeBtn, clp);

        // 画面区（圆角 WELL 底）
        stage = new FrameLayout(context);
        stageBg = rounded(WELL, 0, dp(14), 0);
        stage.setBackground(stageBg);
        stage.setClipToOutline(true);
        stage.setClipChildren(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1f);
        slp.leftMargin = dp(6);
        slp.rightMargin = dp(6);
        slp.bottomMargin = dp(6);
        expanded.addView(stage, slp);

        texture = new TextureView(context);
        stage.addView(texture, new FrameLayout.LayoutParams(-1, -1));

        // 右下角缩放手柄（展开态）
        corner = new GlyphView(context, GlyphView.GLYPH_ARROW);
        FrameLayout.LayoutParams colp = new FrameLayout.LayoutParams(dp(22), dp(22),
                Gravity.BOTTOM | Gravity.RIGHT);
        colp.rightMargin = dp(10);
        colp.bottomMargin = dp(10);
        card.addView(corner, colp);

        // mini 右上角小 X（→ 胶囊）
        miniClose = new GlyphView(context, GlyphView.GLYPH_X, dp(22));
        FrameLayout.LayoutParams mclp = new FrameLayout.LayoutParams(dp(22), dp(22),
                Gravity.TOP | Gravity.RIGHT);
        mclp.rightMargin = dp(4);
        mclp.topMargin = dp(4);
        card.addView(miniClose, mclp);

        // mini 底部提示
        miniHint = new TextView(context);
        miniHint.setText("点此展开");
        miniHint.setTextColor(INK);
        miniHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        miniHint.setBackground(rounded(0xcc111827, 0, dp(9), 0));
        miniHint.setPadding(dp(6), dp(2), dp(6), dp(2));
        FrameLayout.LayoutParams mhlp = new FrameLayout.LayoutParams(-2, -2,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        mhlp.bottomMargin = dp(4);
        card.addView(miniHint, mhlp);

        // 胶囊层
        capsule = new LinearLayout(context);
        capsule.setOrientation(LinearLayout.HORIZONTAL);
        capsule.setGravity(Gravity.CENTER);
        capsule.setPadding(dp(12), 0, dp(12), 0);
        card.addView(capsule, new FrameLayout.LayoutParams(-1, -1));

        View cdot = new View(context);
        GradientDrawable cdotBg = new GradientDrawable();
        cdotBg.setShape(GradientDrawable.OVAL);
        cdotBg.setColor(LIVE);
        cdot.setBackground(cdotBg);
        capsule.addView(cdot, new LinearLayout.LayoutParams(dp(7), dp(7)));

        capsuleText = new TextView(context);
        capsuleText.setText("虚拟屏");
        capsuleText.setTextColor(INK);
        capsuleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        capsuleText.setTypeface(capsuleText.getTypeface(), android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(-2, -2);
        ctlp.leftMargin = dp(6);
        capsule.addView(capsuleText, ctlp);

        // 错误提示
        errorLabel = new TextView(context);
        errorLabel.setTextColor(INK);
        errorLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        errorLabel.setPadding(dp(12), dp(8), dp(12), dp(8));
        errorLabel.setBackground(rounded(GLASS, GLASS_EDGE, dp(12), dp(1)));
        errorLabel.setVisibility(View.GONE);
        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(-2, -2,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        elp.topMargin = dp(50);
        card.addView(errorLabel, elp);
        errorLabel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { errorLabel.setVisibility(View.GONE); }
        });

        setMode(MODE_EXPANDED);
    }

    public int dp(int v) {
        return Math.round(v * density);
    }

    public float density() { return density; }

    public int headerHeightPx() { return dp(HEADER_HEIGHT_DP); }

    public int getMode() { return mode; }

    public void setMode(int newMode) {
        mode = newMode;
        boolean exp = newMode == MODE_EXPANDED;
        boolean mini = newMode == MODE_MINI;
        boolean cap = newMode == MODE_CAPSULE;

        expanded.setVisibility(cap ? View.GONE : View.VISIBLE);
        header.setVisibility(exp ? View.VISIBLE : View.GONE);
        pill.setVisibility(exp && !compact ? View.VISIBLE : View.GONE);
        quitBtn.setVisibility(exp && !compact ? View.VISIBLE : View.GONE);
        corner.setVisibility(exp ? View.VISIBLE : View.GONE);
        miniClose.setVisibility(mini ? View.VISIBLE : View.GONE);
        miniHint.setVisibility(mini ? View.VISIBLE : View.GONE);
        capsule.setVisibility(cap ? View.VISIBLE : View.GONE);

        // 画面区边距：展开态 6dp（左右下），mini 态 0（铺满）
        LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) stage.getLayoutParams();
        int m = exp ? dp(6) : 0;
        if (slp.leftMargin != m || slp.rightMargin != m || slp.bottomMargin != m) {
            slp.leftMargin = m;
            slp.rightMargin = m;
            slp.bottomMargin = m;
            stage.setLayoutParams(slp);
        }

        // 圆角：展开 18dp / mini 16dp / 胶囊 18dp(高36dp → 半高)
        float r = exp ? 18 : (mini ? 16 : 18);
        cardBg.setCornerRadius(dp((int) r));
        card.invalidateOutline();
        stageBg.setCornerRadius(dp(exp ? 14 : 16));
        stage.invalidateOutline();

        if (cap) {
            // 胶囊文字根据宽度自适应不换行
            capsuleText.setSingleLine(true);
        }
    }

    /** 紧凑模式：窄窗口（<210dp）下隐藏「实时」胶囊、副标题省略 @dpi 后缀，避免标题被截断。 */
    public void setCompact(boolean c) {
        if (compact == c) return;
        compact = c;
        if (mode == MODE_EXPANDED) {
            pill.setVisibility(c ? View.GONE : View.VISIBLE);
            quitBtn.setVisibility(c ? View.GONE : View.VISIBLE);
        }
        subtitle.setText(compact ? subtitleCompact : subtitleFull);
    }

    /** 极窄模式（<120dp）：隐藏副标题，顶栏只保留 状态点 + 标题 + 收起 X，让窗口能缩到最小。 */
    public void setNarrow(boolean n) {
        if (narrow == n) return;
        narrow = n;
        subtitle.setVisibility(n ? View.GONE : View.VISIBLE);
    }

    public void setSubtitle(String text) {
        if (subtitle == null) return;
        subtitleFull = text;
        int i = text.indexOf('@');
        subtitleCompact = i > 0 ? text.substring(0, i) : text;
        subtitle.setText(compact ? subtitleCompact : subtitleFull);
    }

    public void setTitle(String text) {
        if (title != null) title.setText(text);
    }

    public void setPill(String text) {
        if (pill != null) pill.setText(text);
    }

    public void showError(String error) {
        errorLabel.setText(error);
        errorLabel.setVisibility(View.VISIBLE);
    }

    private GradientDrawable rounded(int fill, int stroke, int radiusPx, int strokePx) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(radiusPx);
        if (strokePx > 0) g.setStroke(strokePx, stroke);
        return g;
    }

    /** 圆形图标按钮（X / 斜向箭头 / 电源）。 */
    public final class GlyphView extends View {
        public static final int GLYPH_X = 0;
        public static final int GLYPH_ARROW = 1;
        public static final int GLYPH_POWER = 2;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int glyph;

        public GlyphView(Context context, int glyph) {
            this(context, glyph, 0);
        }

        public GlyphView(Context context, int glyph, int sizePx) {
            super(context);
            this.glyph = glyph;
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(glyph == GLYPH_ARROW ? 0xeb1e2026 : CHIP_BG);
            bg.setStroke(Math.max(1, dp(1)), glyph == GLYPH_ARROW ? GLASS_EDGE : CHIP_EDGE);
            setBackground(bg);
            setClickable(true);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(INK);
            if (glyph == GLYPH_X) setContentDescription("收起");
            else if (glyph == GLYPH_POWER) setContentDescription("关闭虚拟屏");
            else setContentDescription("缩放");
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Canvas c = canvas;
            c.save();
            c.translate(getWidth() / 2f, getHeight() / 2f);
            c.scale(density, density);
            paint.setStrokeWidth(glyph == GLYPH_POWER ? 1.5f : (glyph == GLYPH_X ? 1.6f : 1.4f));
            if (glyph == GLYPH_POWER) {
                // 退出图标：门框 + 向右箭头
                c.drawLine(-4.8f, -4.8f, -4.8f, 4.8f, paint);
                c.drawLine(-4.8f, -4.8f, -2.0f, -4.8f, paint);
                c.drawLine(-4.8f, 4.8f, -2.0f, 4.8f, paint);
                c.drawLine(-2.6f, 0f, 5.2f, 0f, paint);
                c.drawLine(2.4f, -2.4f, 5.2f, 0f, paint);
                c.drawLine(2.4f, 2.4f, 5.2f, 0f, paint);
            } else if (glyph == GLYPH_X) {
                float s = 4.6f;
                c.drawLine(-s, -s, s, s, paint);
                c.drawLine(s, -s, -s, s, paint);
            } else {
                c.drawLine(-4.6f, 4.6f, 4.6f, -4.6f, paint);
                c.drawLine(4.6f, -4.6f, 0.6f, -4.6f, paint);
                c.drawLine(4.6f, -4.6f, 4.6f, -0.6f, paint);
                c.drawLine(-4.6f, 4.6f, -0.6f, 4.6f, paint);
                c.drawLine(-4.6f, 4.6f, -4.6f, 0.6f, paint);
            }
            c.restore();
        }
    }
}
