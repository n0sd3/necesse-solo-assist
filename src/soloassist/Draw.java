package soloassist;

import java.awt.Color;
import java.awt.Rectangle;
import java.util.HashMap;
import java.util.function.Consumer;
import necesse.gfx.GameBackground;
import necesse.gfx.Renderer;
import necesse.gfx.drawOptions.texture.SharedTextureDrawOptions;
import necesse.gfx.gameFont.FontManager;
import necesse.gfx.gameFont.FontOptions;

/** Thin drawing helpers. Coordinates are in whatever space the current hook draws in (scene or HUD). */
public final class Draw {
    // FontOptions per size and colour, so the per-frame text calls do not allocate. Client thread only.
    private static final int MAX_FONT_SIZE = 64;
    @SuppressWarnings("unchecked")
    private static final HashMap<Color, FontOptions>[] FONTS = new HashMap[MAX_FONT_SIZE + 1];
    private static final FontOptions[] MEASURE = new FontOptions[MAX_FONT_SIZE + 1];
    @SuppressWarnings("unchecked")
    private static final HashMap<Color, FontOptions>[] PLAIN = new HashMap[MAX_FONT_SIZE + 1];

    private static final Color BAR_BACK = new Color(0, 0, 0, 160), SLIM_BACK = new Color(0, 0, 0, 170);

    /** Reused alpha multiplier for background(): no allocation per panel per frame. Client thread only. */
    private static final class Fade implements Consumer<SharedTextureDrawOptions.Wrapper> {
        float alpha = 1f;
        public void accept(SharedTextureDrawOptions.Wrapper d) { d.alphaMult(alpha); }
    }
    private static final Fade FADE = new Fade();

    private Draw() {}

    private static FontOptions font(int size, Color c) {
        if (size < 0 || size > MAX_FONT_SIZE) return new FontOptions(size).color(c).outline();
        HashMap<Color, FontOptions> m = FONTS[size];
        if (m == null) FONTS[size] = m = new HashMap<Color, FontOptions>();
        FontOptions fo = m.get(c);
        if (fo == null) {
            if (m.size() >= 128) m.clear();
            fo = new FontOptions(size).color(c).outline();
            m.put(c, fo);
        }
        return fo;
    }

    public static void line(int x1, int y1, int x2, int y2, float width, Color c) {
        Renderer.drawLine(x1, y1, x2, y2, width, c);
    }

    private static final Rectangle OUTLINE = new Rectangle();

    public static void rectOutline(int x, int y, int w, int h, Color c) {
        OUTLINE.setBounds(x, y, w, h);
        Renderer.drawRectangleLines(OUTLINE,
                c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f, c.getAlpha() / 255f);
    }

    public static void fill(int x, int y, int w, int h, Color c) {
        if (w <= 0 || h <= 0) return;
        Renderer.initQuadDraw(w, h)
                .color(c.getRed() / 255f, c.getGreen() / 255f, c.getBlue() / 255f, c.getAlpha() / 255f)
                .draw(x, y);
    }

    public static void circle(int x, int y, int radius, Color c, boolean filled) {
        Renderer.drawCircle(x, y, radius, Math.max(8, radius * 2), c, filled);
    }

    public static void text(String s, int x, int y, int size, Color c) {
        FontManager.bit.drawString(x, y, s, font(size, c));
    }

    public static int textWidth(String s, int size) {
        if (size < 0 || size > MAX_FONT_SIZE) return FontManager.bit.getWidthCeil(s, new FontOptions(size).outline());
        FontOptions fo = MEASURE[size];
        if (fo == null) MEASURE[size] = fo = new FontOptions(size).outline();
        return FontManager.bit.getWidthCeil(s, fo);
    }

    /** Horizontal bar: dark background plus a filled fraction. */
    public static void bar(int x, int y, int w, int h, float fraction, Color c) {
        fill(x, y, w, h, BAR_BACK);
        int fw = Math.round(w * Math.max(0f, Math.min(1f, fraction)));
        fill(x, y, fw, h, c);
    }

    /** Text without the dark outline: for text on a light game-styled background. */
    public static void textPlain(String s, int x, int y, int size, Color c) {
        FontOptions fo;
        if (size < 0 || size > MAX_FONT_SIZE) {
            fo = new FontOptions(size).color(c);
        } else {
            HashMap<Color, FontOptions> m = PLAIN[size];
            if (m == null) PLAIN[size] = m = new HashMap<Color, FontOptions>();
            fo = m.get(c);
            if (fo == null) {
                if (m.size() >= 128) m.clear();
                fo = new FontOptions(size).color(c);
                m.put(c, fo);
            }
        }
        FontManager.bit.drawString(x, y, s, fo);
    }

    /**
     * Game-styled 9-slice background in HUD coordinates, following the user's interface style.
     * style: Config.STYLE_GAME (light form), STYLE_DARK (tooltip box), STYLE_NONE (nothing). alpha 0..1.
     */
    public static void background(int style, int x, int y, int w, int h, float alpha) {
        if (style == Config.STYLE_NONE || w <= 0 || h <= 0) return;
        GameBackground bg = style == Config.STYLE_GAME ? GameBackground.form : GameBackground.itemTooltip;
        alpha = Math.max(0f, Math.min(1f, alpha));
        if (bg == null) { fill(x, y, w, h, new Color(0, 0, 0, Math.round(150 * alpha))); return; }
        Fade fade = alpha >= 1f ? null : FADE;
        if (fade != null) fade.alpha = alpha;
        SharedTextureDrawOptions o = bg.getDrawOptions(x, y, w, h);
        if (fade != null) o.forEachDraw(fade);
        o.draw();
        SharedTextureDrawOptions e = bg.getEdgeDrawOptions(x, y, w, h);
        if (fade != null) e.forEachDraw(fade);
        e.draw();
    }

    /** Four corner brackets around a rectangle (discreet alternative to a full box). */
    public static void brackets(int x, int y, int w, int h, int len, int thick, Color c) {
        len = Math.max(2, Math.min(len, Math.min(w, h) / 2));
        fill(x, y, len, thick, c);
        fill(x, y, thick, len, c);
        fill(x + w - len, y, len, thick, c);
        fill(x + w - thick, y, thick, len, c);
        fill(x, y + h - thick, len, thick, c);
        fill(x, y + h - len, thick, len, c);
        fill(x + w - len, y + h - thick, len, thick, c);
        fill(x + w - thick, y + h - len, thick, len, c);
    }

    /** Slim bar with a 1 px dark frame; fraction 0..1. */
    public static void slimBar(int x, int y, int w, int h, float fraction, Color c) {
        fill(x - 1, y - 1, w + 2, h + 2, SLIM_BACK);
        int fw = Math.round(w * Math.max(0f, Math.min(1f, fraction)));
        fill(x, y, fw, h, c);
    }
}
