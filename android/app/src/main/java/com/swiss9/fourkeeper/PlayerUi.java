package com.swiss9.fourkeeper;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * The small visual kit both player layers draw with, so the two stay visually
 * identical without either one knowing the other exists.
 *
 * <p>Palette is the app's own: #09090b background, #ffffff primary, #a1a1aa
 * secondary, #18181b surfaces.
 */
final class PlayerUi {

    static final int BACKGROUND = 0xFF09090B;
    static final int PRIMARY = 0xFFFFFFFF;
    static final int SECONDARY = 0xFFA1A1AA;
    static final int SURFACE = 0xFF18181B;
    /** Surfaces that float over video stay slightly translucent. */
    static final int FLOATING = 0xE618181B;

    private PlayerUi() {
    }

    static int dp(Context context, float value) {
        return (int) TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
    }

    static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radiusPx);
        return shape;
    }

    static GradientDrawable rounded(int color, float radiusPx, int strokeWidthPx, int strokeColor) {
        GradientDrawable shape = rounded(color, radiusPx);
        shape.setStroke(strokeWidthPx, strokeColor);
        return shape;
    }

    /** A legibility scrim over the picture: clear at the top, 50 % black at the bottom. */
    static GradientDrawable scrim() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[] {0x00000000, 0x80000000});
    }

    /** A 44dp touch target holding one icon, with a round ripple. */
    static FrameLayout iconButton(Context context, String icon, float sizeDp, View.OnClickListener click) {
        return iconButton(context, icon, sizeDp, 0, click);
    }

    /** Same touch target with a translucent fill of its own (centre transport). */
    static FrameLayout iconButton(Context context, String icon, float sizeDp, int fill,
                                  View.OnClickListener click) {
        FrameLayout button = new FrameLayout(context);
        int size = dp(context, sizeDp);
        button.setLayoutParams(new FrameLayout.LayoutParams(size, size));
        button.setClickable(true);
        button.setFocusable(true);
        button.setContentDescription(icon);
        IconView glyph = new IconView(context, icon);
        int inset = dp(context, sizeDp * 0.26f);
        FrameLayout.LayoutParams glyphParams =
            new FrameLayout.LayoutParams(size - inset * 2, size - inset * 2);
        glyphParams.gravity = Gravity.CENTER;
        glyph.setLayoutParams(glyphParams);
        button.addView(glyph);
        GradientDrawable mask = rounded(Color.WHITE, size / 2f);
        button.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x33FFFFFF),
            fill == 0 ? null : rounded(fill, size / 2f), mask));
        button.setOnClickListener(click);
        return button;
    }

    static TextView text(Context context, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setSingleLine(true);
        if (bold) view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        return view;
    }

    /** A stroked icon drawn from the same vocabulary as the site's own glyphs. */
    static final class IconView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF box = new RectF();
        private String icon;

        IconView(Context context, String icon) {
            super(context);
            this.icon = icon;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void setIcon(String next) {
            if (next == null || next.equals(icon)) return;
            icon = next;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float width = getWidth();
            float height = getHeight();
            if (width <= 0 || height <= 0) return;
            float size = Math.min(width, height);
            float stroke = Math.max(2f, size * 0.1f);
            float cx = width / 2f;
            float cy = height / 2f;
            float r = size * 0.34f;
            paint.setStrokeWidth(stroke);
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            path.reset();

            if ("play".equals(icon)) {
                paint.setStyle(Paint.Style.FILL);
                path.moveTo(cx - r * 0.7f, cy - r);
                path.lineTo(cx + r * 0.95f, cy);
                path.lineTo(cx - r * 0.7f, cy + r);
                path.close();
                canvas.drawPath(path, paint);
                return;
            }
            if ("pause".equals(icon)) {
                paint.setStyle(Paint.Style.FILL);
                box.set(cx - r * 0.8f, cy - r, cx - r * 0.15f, cy + r);
                canvas.drawRoundRect(box, stroke, stroke, paint);
                box.set(cx + r * 0.15f, cy - r, cx + r * 0.8f, cy + r);
                canvas.drawRoundRect(box, stroke, stroke, paint);
                return;
            }
            if ("back".equals(icon)) {
                path.moveTo(cx + r * 0.42f, cy - r * 0.85f);
                path.lineTo(cx - r * 0.42f, cy);
                path.lineTo(cx + r * 0.42f, cy + r * 0.85f);
            } else if ("more".equals(icon)) {
                paint.setStyle(Paint.Style.FILL);
                float dot = stroke * 0.95f;
                canvas.drawCircle(cx, cy - r * 0.85f, dot, paint);
                canvas.drawCircle(cx, cy, dot, paint);
                canvas.drawCircle(cx, cy + r * 0.85f, dot, paint);
                return;
            } else if ("rewind".equals(icon) || "forward".equals(icon)) {
                float direction = "forward".equals(icon) ? 1f : -1f;
                paint.setStyle(Paint.Style.FILL);
                for (int i = 0; i < 2; i++) {
                    float start = cx + direction * r * (i == 0 ? -0.9f : 0.02f);
                    path.reset();
                    path.moveTo(start, cy - r * 0.7f);
                    path.lineTo(start + direction * r * 0.82f, cy);
                    path.lineTo(start, cy + r * 0.7f);
                    path.close();
                    canvas.drawPath(path, paint);
                }
                return;
            } else if ("volume".equals(icon) || "mute".equals(icon)) {
                path.moveTo(cx - r * 0.95f, cy - r * 0.3f);
                path.lineTo(cx - r * 0.5f, cy - r * 0.3f);
                path.lineTo(cx - r * 0.05f, cy - r * 0.8f);
                path.lineTo(cx - r * 0.05f, cy + r * 0.8f);
                path.lineTo(cx - r * 0.5f, cy + r * 0.3f);
                path.lineTo(cx - r * 0.95f, cy + r * 0.3f);
                path.close();
                canvas.drawPath(path, paint);
                path.reset();
                if ("volume".equals(icon)) {
                    path.addArc(new RectF(cx - r * 0.1f, cy - r * 0.45f,
                        cx + r * 1.1f, cy + r * 0.45f), -45f, 90f);
                } else {
                    path.moveTo(cx + r * 0.25f, cy - r * 0.3f);
                    path.lineTo(cx + r * 0.95f, cy + r * 0.3f);
                    path.moveTo(cx + r * 0.95f, cy - r * 0.3f);
                    path.lineTo(cx + r * 0.25f, cy + r * 0.3f);
                }
                canvas.drawPath(path, paint);
                return;
            } else if ("close".equals(icon)) {
                path.moveTo(cx - r * 0.75f, cy - r * 0.75f);
                path.lineTo(cx + r * 0.75f, cy + r * 0.75f);
                path.moveTo(cx + r * 0.75f, cy - r * 0.75f);
                path.lineTo(cx - r * 0.75f, cy + r * 0.75f);
            } else if ("pip".equals(icon)) {
                box.set(cx - r, cy - r * 0.75f, cx + r, cy + r * 0.75f);
                canvas.drawRoundRect(box, stroke, stroke, paint);
                paint.setStyle(Paint.Style.FILL);
                box.set(cx + r * 0.08f, cy + r * 0.02f, cx + r * 0.92f, cy + r * 0.62f);
                canvas.drawRoundRect(box, stroke, stroke, paint);
                return;
            } else if ("expand".equals(icon)) {
                float corner = r;
                path.moveTo(cx - corner, cy - corner * 0.35f);
                path.lineTo(cx - corner, cy - corner);
                path.lineTo(cx - corner * 0.35f, cy - corner);
                path.moveTo(cx + corner, cy - corner * 0.35f);
                path.lineTo(cx + corner, cy - corner);
                path.lineTo(cx + corner * 0.35f, cy - corner);
                path.moveTo(cx - corner, cy + corner * 0.35f);
                path.lineTo(cx - corner, cy + corner);
                path.lineTo(cx - corner * 0.35f, cy + corner);
                path.moveTo(cx + corner, cy + corner * 0.35f);
                path.lineTo(cx + corner, cy + corner);
                path.lineTo(cx + corner * 0.35f, cy + corner);
            } else if ("lock".equals(icon) || "unlock".equals(icon)) {
                float top = "lock".equals(icon) ? cy - r * 0.95f : cy - r * 0.55f;
                path.addArc(new RectF(cx - r * 0.62f, top, cx + r * 0.62f, top + r * 1.1f),
                    180f, 180f);
                path.moveTo(cx - r * 0.62f, cy - r * 0.1f);
                path.lineTo(cx - r * 0.62f, cy - r * 0.15f);
                path.moveTo(cx + r * 0.62f, cy - r * 0.1f);
                path.lineTo(cx + r * 0.62f, cy - r * 0.15f);
                canvas.drawPath(path, paint);
                paint.setStyle(Paint.Style.FILL);
                box.set(cx - r * 0.8f, cy - r * 0.1f, cx + r * 0.8f, cy + r * 0.92f);
                canvas.drawRoundRect(box, stroke, stroke, paint);
                return;
            } else if ("speed".equals(icon)) {
                path.moveTo(cx, cy);
                path.lineTo(cx, cy - r * 0.85f);
                path.moveTo(cx, cy);
                path.lineTo(cx + r * 0.62f, cy + r * 0.22f);
            }
            canvas.drawPath(path, paint);
        }
    }
}
