package com.rita.pdftool;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Native View port of Android Liquid Glass 3.0 LiveScene / SceneLens.
 * The floating bar is a sibling. Only the backdrop's display list is replayed,
 * never the navigation icons, the lens itself or a bitmap of the window.
 */
final class LiveGlass extends FrameLayout {
    private final Rect lens = new Rect();
    private final float density;
    private final Drawable wallpaper;
    private Optics optics;
    private boolean pressed;

    LiveGlass(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        wallpaper = Palette.isLiquid(context) ? RoomAmbience.backdrop(context) : null;
    }

    void setLens(View bar) {
        if (bar == null) lens.setEmpty();
        else lens.set(bar.getLeft(), bar.getTop(), bar.getRight(), bar.getBottom());
        invalidate();
    }

    void setPressedLens(boolean down) {
        if (pressed == down) return;
        pressed = down;
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (wallpaper == null || lens.isEmpty() || !canvas.isHardwareAccelerated()
                || Build.VERSION.SDK_INT < 29 || !isAttachedToWindow() || getWidth() == 0 || getHeight() == 0) {
            super.dispatchDraw(canvas);
            return;
        }
        // api-guard: 29
        if (optics == null) optics = new Optics();
        Canvas recording = optics.begin(getWidth(), getHeight());
        try {
            // Match the root gradient continuously across the header and the scrolling page.
            View body = (View) getParent();
            View root = (View) body.getParent();
            wallpaper.setBounds(-body.getLeft(), -body.getTop(),
                    root.getWidth() - body.getLeft(), root.getHeight() - body.getTop());
            wallpaper.draw(recording);
            super.dispatchDraw(recording);
        } finally {
            optics.end();
        }
        optics.draw(canvas, lens, density, pressed);
    }

    @Override protected void onDetachedFromWindow() {
        optics = null;
        super.onDetachedFromWindow();
    }

    // api-guard: 29. This class is created only for hardware canvases on Android 10+.
    private static final class Optics {
        private final android.graphics.RenderNode scene = new android.graphics.RenderNode("ReadingRoomScene");
        private final android.graphics.RenderNode tile = new android.graphics.RenderNode("NavLens");
        private final Path[] rings = {new Path(), new Path(), new Path(), new Path()};
        private final Rect last = new Rect();
        private boolean lastPress, filtered;

        Canvas begin(int width, int height) {
            scene.setPosition(0, 0, width, height);
            return scene.beginRecording();
        }

        void end() { scene.endRecording(); }

        void draw(Canvas canvas, Rect area, float density, boolean pressed) {
            canvas.drawRenderNode(scene);
            float w = area.width(), h = area.height();
            float radius = Math.min(28f * density, Math.min(w, h) / 2f);
            float bend = Math.min(14f * density, Math.min(w, h) * .4f);
            float soft = 1.4f * density;
            int pad = (int) Math.ceil(soft + 9f * density);
            if (!area.equals(last) || pressed != lastPress) {
                last.set(area);
                lastPress = pressed;
                filtered = Build.VERSION.SDK_INT >= 33
                        && filter(w, h, radius, bend, soft, density, pressed, pad);
                float band = Math.min(16f * density, Math.min(w, h) * .33f);
                for (int i = 0; i < rings.length; i++) {
                    Path ring = rings[i];
                    ring.rewind();
                    ring.setFillType(Path.FillType.EVEN_ODD);
                    int end = filtered ? i : Math.min(4, i + 1);
                    for (int j = i; j <= end; j++) {
                        float inset = band * j / 4f;
                        float r = Math.max(0f, radius - inset);
                        ring.addRoundRect(inset, inset, w - inset, h - inset, r, r, Path.Direction.CW);
                    }
                    if (filtered) break;
                }
            }
            int saved = canvas.save();
            canvas.translate(area.left, area.top);
            if (filtered) {
                // Only this small tile needs an offscreen render target, including blur taps.
                tile.setPosition(-pad, -pad, area.width() + pad, area.height() + pad);
                Canvas c = tile.beginRecording();
                try {
                    c.translate(pad - area.left, pad - area.top);
                    c.drawRenderNode(scene);
                } finally {
                    tile.endRecording();
                }
                canvas.clipPath(rings[0]);
                canvas.drawRenderNode(tile);
            } else {
                // Four disjoint magnification bands. The original already fills the centre.
                for (int i = 0; i < 4; i++) {
                    int level = canvas.save();
                    canvas.clipPath(rings[i]);
                    float t = (4 - i) * .25f;
                    float shift = bend * t * t * (pressed ? .52f : 1f);
                    canvas.scale(1 + 2 * shift / w, 1 + 2 * shift / h, w / 2, h / 2);
                    canvas.translate(-area.left, -area.top);
                    canvas.drawRenderNode(scene);
                    canvas.restoreToCount(level);
                }
            }
            canvas.restoreToCount(saved);
        }

        private Object runtime;
        private boolean unavailable;

        private boolean filter(float w, float h, float r, float bend, float soft,
                               float density, boolean down, int pad) {
            if (Build.VERSION.SDK_INT < 33 || unavailable) return false;
            try {
                // api-guard: 33
                if (runtime == null) runtime = new android.graphics.RuntimeShader(OPTICS);
                android.graphics.RuntimeShader shader = (android.graphics.RuntimeShader) runtime;
                shader.setFloatUniform("box", w, h);
                shader.setFloatUniform("optics", r, down ? bend * .48f : bend, soft, density);
                shader.setFloatUniform("paddingPx", (float) pad);
                shader.setFloatUniform("press", down ? 1f : 0f);
                // Diffuse small text from the list before refraction. Never blur the tab labels.
                // api-guard: 33
                android.graphics.RenderEffect frost = android.graphics.RenderEffect.createBlurEffect(
                        5f * density, 5f * density, android.graphics.Shader.TileMode.CLAMP);
                android.graphics.RenderEffect lens =
                        android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "scene");
                tile.setRenderEffect(android.graphics.RenderEffect.createChainEffect(lens, frost));
                return true;
            } catch (RuntimeException | LinkageError error) {
                unavailable = true;
                android.util.Log.w("LiveGlass", "Using layered refraction", error);
                return false;
            }
        }
    }

    // LiquidGlass.kt OPTICS for a fixed rounded capsule. The theme supplies tint and rim
    // in WorkspaceNav, after the five scene samples, so both day and night keep their ink.
    private static final String OPTICS =
            "uniform shader scene;\n"
            + "uniform float2 box;\n"
            + "uniform float4 optics;\n"
            + "uniform float paddingPx;\n"
            + "uniform float press;\n"
            + "half4 main(float2 coordinate) {\n"
            + "    float2 v = coordinate - paddingPx - box * 0.5;\n"
            + "    float2 q = abs(v) - box * 0.5 + optics.x;\n"
            + "    float2 arc = max(q, float2(0.0));\n"
            + "    float d = max(0.0, optics.x - length(arc) - min(max(q.x, q.y), 0.0));\n"
            + "    float2 n = sign(v) * (length(arc) > 0.001 ? arc/max(0.001,length(arc)) :\n"
            + "        (q.x > q.y ? float2(1.0,0.0) : float2(0.0,1.0)));\n"
            + "    float band = max(1.0, min(22.0*optics.w, min(box.x,box.y)*0.46));\n"
            + "    float edge = 1.0 - smoothstep(0.0,band,d);\n"
            + "    float2 uv = coordinate - n * optics.y * edge * edge;\n"
            + "    float2 b = float2(optics.z);\n"
            + "    float3 color = float3(scene.eval(uv).rgb)*0.4;\n"
            + "    color += float3(scene.eval(uv+b).rgb + scene.eval(uv-b).rgb +\n"
            + "        scene.eval(uv+float2(b.x,-b.y)).rgb + scene.eval(uv+float2(-b.x,b.y)).rgb)*0.15;\n"
            + "    float luma = dot(color,float3(0.2126,0.7152,0.0722));\n"
            + "    color = mix(float3(luma),color,1.19);\n"
            + "    float light = dot(n, float2(-0.6,-0.8));\n"
            + "    float gloss = (0.06 + 0.38*pow(abs(light),4.0)) * exp(-d/(1.6*optics.w));\n"
            + "    color += gloss + 0.08 * edge + 0.08 * press;\n"
            + "    return half4(clamp(color,0.0,1.0),1.0);\n"
            + "}\n";
}
