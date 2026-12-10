package com.jake219.quickwiki;

import net.runelite.client.ui.FontManager;

import javax.swing.*;
import javax.swing.text.View;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

/**
 * Shared look-and-feel for the Quick Wiki panel: one palette, one set of fonts, and the small
 * building blocks (cards, pills, wrapping text, vector icons) the panel is assembled from.
 * <p>
 * Fonts are always used at their native size. The RuneScape fonts are pixel fonts, and scaling
 * them (the old panel used 20-25pt names) is what made text look soft.
 */
final class QuickWikiUi
{
    private QuickWikiUi()
    {
    }

    // ---------------------------------------------------------------- palette

    static Color BG = new Color(43, 37, 29);
    static Color HEADER_BG = new Color(34, 29, 23);
    static Color SURFACE = new Color(64, 55, 43);
    static Color SURFACE_ALT = new Color(55, 47, 37);
    static Color SURFACE_HOVER = new Color(82, 70, 53);
    static Color BORDER = new Color(14, 12, 9);
    static final Color HAIRLINE = new Color(255, 255, 255, 22);

    static Color TEXT = new Color(255, 250, 238);
    static Color TEXT_DIM = new Color(219, 203, 166);
    static Color TEXT_FAINT = new Color(200, 182, 144);

    /** The in-game orange used for item names. */
    static final Color ORANGE = new Color(255, 152, 31);
    static final Color GOLD = new Color(255, 214, 72);
    static final Color LINK = new Color(120, 196, 255);
    static final Color LINK_HOVER = new Color(255, 255, 255);
    static final Color GREEN = new Color(80, 230, 80);
    static final Color RED = new Color(255, 76, 56);

    /** In-game menu colours: items orange, NPCs yellow, objects cyan. */
    static final Color KIND_ITEM = ORANGE;
    static final Color KIND_NPC = new Color(255, 236, 92);
    static final Color KIND_OBJECT = new Color(76, 222, 222);

    // Rarity tiers, matching the wiki's drop-table colour scheme, tuned for a dark background.
    static final Color TIER_ALWAYS = new Color(150, 214, 245);
    static final Color TIER_COMMON = new Color(86, 225, 86);
    static final Color TIER_UNCOMMON = new Color(255, 237, 76);
    static final Color TIER_RARE = new Color(255, 134, 60);
    static final Color TIER_VERY_RARE = new Color(255, 98, 98);
    static final Color TIER_OTHER = new Color(190, 178, 152);

    /** Sunken wells (item slots, chart, filter box) and the search field. */
    static Color WELL = new Color(36, 31, 24);
    static Color FIELD = new Color(30, 26, 20);
    /** The description scroll: paper, ink and heading colour. */
    static Color PAPER = new Color(216, 196, 150);
    static Color INK = new Color(52, 33, 14);
    static Color INK_HEAD = new Color(128, 20, 8);
    static boolean dark;

    /**
     * Switches between the warm stone look and dark mode. Colours are read when things are
     * built and painted, so after switching the panel just rebuilds the current page.
     */
    static void applyTheme(boolean darkMode)
    {
        dark = darkMode;
        if (darkMode)
        {
            BG = new Color(22, 22, 25);
            HEADER_BG = new Color(15, 15, 17);
            SURFACE = new Color(36, 36, 41);
            SURFACE_ALT = new Color(30, 30, 34);
            SURFACE_HOVER = new Color(52, 52, 59);
            BORDER = new Color(6, 6, 7);
            OUTLINE = new Color(6, 6, 7);
            TEXT = new Color(238, 238, 240);
            TEXT_DIM = new Color(178, 178, 186);
            TEXT_FAINT = new Color(160, 160, 170);
            BRONZE = new Color(112, 112, 124);
            WELL = new Color(18, 18, 21);
            FIELD = new Color(12, 12, 14);
            PAPER = new Color(36, 36, 41);
            INK = new Color(232, 232, 236);
            INK_HEAD = ORANGE;
        }
        else
        {
            BG = new Color(43, 37, 29);
            HEADER_BG = new Color(34, 29, 23);
            SURFACE = new Color(64, 55, 43);
            SURFACE_ALT = new Color(55, 47, 37);
            SURFACE_HOVER = new Color(82, 70, 53);
            BORDER = new Color(14, 12, 9);
            OUTLINE = new Color(12, 10, 8);
            TEXT = new Color(255, 250, 238);
            TEXT_DIM = new Color(219, 203, 166);
            TEXT_FAINT = new Color(200, 182, 144);
            BRONZE = new Color(146, 112, 58);
            WELL = new Color(36, 31, 24);
            FIELD = new Color(30, 26, 20);
            PAPER = new Color(216, 196, 150);
            INK = new Color(52, 33, 14);
            INK_HEAD = new Color(128, 20, 8);
        }
    }

    static final int PAD = 8;
    static final int RADIUS = 3;

    /** OSRS draws every piece of text with a 1px black shadow. */
    static final Color SHADOW = new Color(0, 0, 0);
    /** Bronze trim used for ornaments and the header edge. */
    static Color BRONZE = new Color(146, 112, 58);
    static Color OUTLINE = new Color(12, 10, 8);

    // ---------------------------------------------------------------- fonts

    static Font regular()
    {
        return FontManager.getRunescapeFont();
    }

    static Font bold()
    {
        return FontManager.getRunescapeBoldFont();
    }

    static Font small()
    {
        return FontManager.getRunescapeSmallFont();
    }

    // ---------------------------------------------------------------- text helpers

    private static final Map<Character, String> FALLBACKS = new HashMap<>();

    static
    {
        FALLBACKS.put('–', "-");
        FALLBACKS.put('—', "-");
        FALLBACKS.put('−', "-");
        FALLBACKS.put('‘', "'");
        FALLBACKS.put('’', "'");
        FALLBACKS.put('“', "\"");
        FALLBACKS.put('”', "\"");
        FALLBACKS.put('…', "...");
        FALLBACKS.put('×', "x");
        FALLBACKS.put('·', "-");
        FALLBACKS.put(' ', " ");
        FALLBACKS.put('•', "-");
    }

    /**
     * Replaces characters the pixel font can't draw (en dashes, curly quotes, ellipses...) with
     * plain equivalents so nothing ever renders as an empty box.
     */
    static String safe(String text, Font font)
    {
        if (text == null)
        {
            return "";
        }
        StringBuilder sb = null;
        for (int i = 0; i < text.length(); i++)
        {
            char c = text.charAt(i);
            boolean ok = c < 128 || font == null || font.canDisplay(c);
            if (!ok)
            {
                if (sb == null)
                {
                    sb = new StringBuilder(text.length());
                    sb.append(text, 0, i);
                }
                String rep = FALLBACKS.get(c);
                sb.append(rep != null ? rep : "?");
            }
            else if (sb != null)
            {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : text;
    }

    static JLabel label(String text, Font font, Color color)
    {
        JLabel l = new ShadowLabel(safe(text, font));
        l.setFont(font);
        l.setForeground(color);
        return l;
    }

    /** A tiny upper-case section caption, the same style everywhere. */
    static JLabel caption(String text)
    {
        JLabel l = label(text.toUpperCase(), small(), TEXT_FAINT);
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    static String formatGp(long value)
    {
        return String.format("%,d", value);
    }

    /** "1.51M", "45.3K", "980" - for tight spaces. */
    static String compactGp(long value)
    {
        long abs = Math.abs(value);
        if (abs >= 1_000_000_000L)
        {
            return trimZero(String.format(java.util.Locale.ROOT, abs >= 10_000_000_000L ? "%.1f" : "%.2f", value / 1_000_000_000d)) + "B";
        }
        if (abs >= 1_000_000)
        {
            return trimZero(String.format(java.util.Locale.ROOT, abs >= 10_000_000 ? "%.1f" : "%.2f", value / 1_000_000d)) + "M";
        }
        if (abs >= 100_000)
        {
            return trimZero(String.format(java.util.Locale.ROOT, "%.1f", value / 1_000d)) + "K";
        }
        return String.format(java.util.Locale.ROOT, "%,d", value);
    }

    private static String trimZero(String s)
    {
        if (s.contains("."))
        {
            s = s.replaceAll("0+$", "");
            if (s.endsWith("."))
            {
                s = s.substring(0, s.length() - 1);
            }
        }
        return s;
    }

    // ---------------------------------------------------------------- OSRS look

    /** Draws text the way the game does: a black copy one pixel down-right, then the text. */
    static void shadowText(Graphics2D g, String text, int x, int y, Color color)
    {
        crisp(g);
        g.setColor(SHADOW);
        g.drawString(text, x + 1, y + 1);
        g.setColor(color);
        g.drawString(text, x, y);
    }

    /**
     * The RuneScape fonts are pixel fonts: they're only sharp with text smoothing off, the
     * way the game draws them.
     */
    static void crisp(Graphics2D g)
    {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    }

    /** JLabel whose text gets the in-game drop shadow. */
    static class ShadowLabel extends JLabel
    {
        ShadowLabel(String text)
        {
            super(text);
        }

        ShadowLabel()
        {
            super();
        }

        @Override
        public void updateUI()
        {
            setUI(ShadowLabelUI.INSTANCE);
        }
    }

    static final class ShadowLabelUI extends javax.swing.plaf.basic.BasicLabelUI
    {
        static final ShadowLabelUI INSTANCE = new ShadowLabelUI();

        @Override
        protected void paintEnabledText(JLabel l, Graphics g, String s, int textX, int textY)
        {
            if (g instanceof Graphics2D)
            {
                crisp((Graphics2D) g);
            }
            g.setColor(SHADOW);
            g.drawString(s, textX + 1, textY + 1);
            g.setColor(l.getForeground());
            g.drawString(s, textX, textY);
        }
    }

    private static final Map<Integer, TexturePaint> TEXTURES = new HashMap<>();

    /**
     * A tileable stone texture in the given base colour: fine grain plus soft mottling, like
     * the game's interface panels. Generated once per colour and cached.
     */
    static TexturePaint stone(Color base)
    {
        return TEXTURES.computeIfAbsent(base.getRGB(), k ->
        {
            final int size = 192;
            java.util.Random rnd = new java.util.Random(219L);
            float[][] blot = new float[size][size];
            // Soft mottling: a few blurred random blobs, wrapped so the tile repeats seamlessly.
            for (int b = 0; b < 90; b++)
            {
                int cx = rnd.nextInt(size);
                int cy = rnd.nextInt(size);
                int r = 5 + rnd.nextInt(22);
                float amp = (rnd.nextFloat() - 0.5f) * 5f;
                for (int y = -r; y <= r; y++)
                {
                    for (int x = -r; x <= r; x++)
                    {
                        double d = Math.sqrt(x * x + y * y) / r;
                        if (d < 1)
                        {
                            double fall = 1 - d * d;
                            blot[(cy + y + size) % size][(cx + x + size) % size] += (float) (amp * fall * fall);
                        }
                    }
                }
            }
            BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < size; y++)
            {
                for (int x = 0; x < size; x++)
                {
                    float n = blot[y][x] + (rnd.nextFloat() - 0.5f) * 6f;
                    int r = clamp(base.getRed() + Math.round(n));
                    int gr = clamp(base.getGreen() + Math.round(n * 0.92f));
                    int bl = clamp(base.getBlue() + Math.round(n * 0.8f));
                    img.setRGB(x, y, (r << 16) | (gr << 8) | bl);
                }
            }
            return new TexturePaint(img, new Rectangle(0, 0, size, size));
        });
    }

    private static int clamp(int v)
    {
        return Math.max(0, Math.min(255, v));
    }

    static Color shade(Color c, int delta)
    {
        return new Color(clamp(c.getRed() + delta), clamp(c.getGreen() + delta), clamp(c.getBlue() + delta), c.getAlpha());
    }

    /**
     * An interface panel: textured stone, a black outline and a one-pixel bevel - lit from
     * the top-left when raised, from the bottom-right when sunken (like item slots).
     */
    static void paintStone(Graphics2D g, int w, int h, Color base, boolean sunken, boolean rivets)
    {
        if (w <= 2 || h <= 2)
        {
            return;
        }
        Paint old = g.getPaint();
        g.setPaint(stone(base));
        g.fillRect(0, 0, w, h);
        g.setPaint(old);

        Color light = shade(base, 26);
        Color dark = shade(base, -26);
        g.setColor(sunken ? dark : light);
        g.fillRect(1, 1, w - 2, 1);
        g.fillRect(1, 1, 1, h - 2);
        g.setColor(sunken ? light : dark);
        g.fillRect(1, h - 2, w - 2, 1);
        g.fillRect(w - 2, 1, 1, h - 2);
        g.setColor(OUTLINE);
        g.drawRect(0, 0, w - 1, h - 1);

        if (rivets && w > 24 && h > 24)
        {
            // An in-game window frame: a second, darker inner border and metal corner caps,
            // like the bank and Equipment Stats windows.
            g.setColor(OUTLINE);
            g.drawRect(2, 2, w - 5, h - 5);
            g.setColor(shade(base, 14));
            g.drawRect(3, 3, w - 7, h - 7);
            int cap = 6;
            int[][] corners = {{0, 0}, {w - cap, 0}, {0, h - cap}, {w - cap, h - cap}};
            for (int[] c : corners)
            {
                g.setColor(OUTLINE);
                g.fillRect(c[0], c[1], cap, cap);
                g.setColor(shade(BRONZE, 10));
                g.fillRect(c[0] + 1, c[1] + 1, cap - 2, cap - 2);
                g.setColor(shade(BRONZE, 55));
                g.fillRect(c[0] + 1, c[1] + 1, cap - 3, 1);
                g.fillRect(c[0] + 1, c[1] + 1, 1, cap - 3);
                g.setColor(shade(BRONZE, -40));
                g.fillRect(c[0] + 2, c[1] + cap - 2, cap - 3, 1);
                g.fillRect(c[0] + cap - 2, c[1] + 2, 1, cap - 3);
            }
        }
    }

    /** A horizontal rule with a diamond on one end, for flanking centred titles. */
    static class Ornament extends JComponent
    {
        private final boolean diamondOnRight;

        Ornament(boolean diamondOnRight)
        {
            this.diamondOnRight = diamondOnRight;
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(12, 9);
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int cy = getHeight() / 2;
            int dx = diamondOnRight ? w - 5 : 4;
            int lineFrom = diamondOnRight ? 0 : 9;
            int lineTo = diamondOnRight ? w - 9 : w;
            g2.setColor(OUTLINE);
            g2.fillRect(lineFrom, cy + 1, Math.max(0, lineTo - lineFrom), 1);
            g2.setColor(BRONZE);
            g2.fillRect(lineFrom, cy, Math.max(0, lineTo - lineFrom), 1);
            Path2D d = new Path2D.Float();
            d.moveTo(dx, cy - 3.5);
            d.lineTo(dx + 3.5, cy);
            d.lineTo(dx, cy + 3.5);
            d.lineTo(dx - 3.5, cy);
            d.closePath();
            g2.setColor(OUTLINE);
            g2.translate(1, 1);
            g2.fill(d);
            g2.translate(-1, -1);
            g2.setColor(ORANGE);
            g2.fill(d);
            g2.dispose();
        }
    }

    // ---------------------------------------------------------------- components

    /**
     * Word-wrapping text that sizes itself to the width it is actually given. Used anywhere
     * text can run long (names, descriptions, locations) so nothing is clipped or hand-wrapped
     * to a guessed pixel width.
     */
    static class WrapText extends JTextArea
    {
        private int widthHint = 180;
        private int laidOutWidth = -1;

        WrapText(String text, Font font, Color color)
        {
            super(safe(text, font));
            setFont(font);
            setForeground(color);
            setLineWrap(true);
            setWrapStyleWord(true);
            setEditable(false);
            setFocusable(false);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder());
            setMargin(new Insets(0, 0, 0, 0));
            setHighlighter(null);
            setDragEnabled(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setCursor(Cursor.getDefaultCursor());
        }

        WrapText widthHint(int hint)
        {
            this.widthHint = hint;
            return this;
        }

        void setSafeText(String text)
        {
            setText(safe(text, getFont()));
            revalidate();
        }

        private boolean shadowPass;
        private boolean noShadow;

        /** For dark text on light backgrounds (parchment), where a shadow would smear. */
        WrapText noShadow()
        {
            this.noShadow = true;
            return this;
        }

        @Override
        public Color getForeground()
        {
            return shadowPass ? SHADOW : super.getForeground();
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            if (g instanceof Graphics2D)
            {
                crisp((Graphics2D) g);
            }
            if (noShadow)
            {
                super.paintComponent(g);
                return;
            }
            // Paint the text twice: black, one pixel down-right, then the real colour on top.
            Graphics2D shadow = (Graphics2D) g.create();
            shadow.translate(1, 1);
            shadowPass = true;
            try
            {
                super.paintComponent(shadow);
            }
            finally
            {
                shadowPass = false;
                shadow.dispose();
            }
            super.paintComponent(g);
        }

        @Override
        public Dimension getPreferredSize()
        {
            int w = getWidth() > 0 ? getWidth() : widthHint;
            Insets in = getInsets();
            int inner = Math.max(1, w - in.left - in.right);
            int h;
            try
            {
                View root = getUI().getRootView(this);
                root.setSize(inner, Integer.MAX_VALUE / 2f);
                h = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS));
            }
            catch (Exception e)
            {
                h = getFontMetrics(getFont()).getHeight();
            }
            int textW = Math.min(w, getFontMetrics(getFont()).stringWidth(getText()) + 2);
            return new Dimension(Math.max(1, textW), h + in.top + in.bottom);
        }

        @Override
        public Dimension getMinimumSize()
        {
            return new Dimension(10, getPreferredSize().height);
        }

        @Override
        public Dimension getMaximumSize()
        {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        @Override
        public void setBounds(int x, int y, int width, int height)
        {
            super.setBounds(x, y, width, height);
            if (width > 0 && width != laidOutWidth)
            {
                // Height depends on width: once the real width is known, lay out once more.
                laidOutWidth = width;
                SwingUtilities.invokeLater(this::revalidate);
            }
        }
    }

    /**
     * FlowLayout that wraps onto new lines and reports the height it really needs, so rows of
     * chips (requirements, stock, currencies) never get clipped in the narrow sidebar.
     */
    static class WrapLayout extends FlowLayout
    {
        WrapLayout(int align, int hgap, int vgap)
        {
            super(align, hgap, vgap);
        }

        @Override
        public Dimension preferredLayoutSize(Container target)
        {
            return layoutSize(target, true);
        }

        @Override
        public Dimension minimumLayoutSize(Container target)
        {
            Dimension d = layoutSize(target, false);
            d.width = 10;
            return d;
        }

        private Dimension layoutSize(Container target, boolean preferred)
        {
            synchronized (target.getTreeLock())
            {
                int targetWidth = target.getWidth();
                Container c = target;
                while (targetWidth == 0 && c.getParent() != null)
                {
                    c = c.getParent();
                    targetWidth = c.getWidth();
                }
                if (targetWidth == 0)
                {
                    targetWidth = 200;
                }
                Insets insets = target.getInsets();
                int maxWidth = targetWidth - insets.left - insets.right - getHgap() * 2;
                int width = 0;
                int height = 0;
                int rowWidth = 0;
                int rowHeight = 0;
                for (Component m : target.getComponents())
                {
                    if (!m.isVisible())
                    {
                        continue;
                    }
                    Dimension d = preferred ? m.getPreferredSize() : m.getMinimumSize();
                    if (rowWidth > 0 && rowWidth + getHgap() + d.width > maxWidth)
                    {
                        width = Math.max(width, rowWidth);
                        height += rowHeight + getVgap();
                        rowWidth = 0;
                        rowHeight = 0;
                    }
                    if (rowWidth > 0)
                    {
                        rowWidth += getHgap();
                    }
                    rowWidth += d.width;
                    rowHeight = Math.max(rowHeight, d.height);
                }
                width = Math.max(width, rowWidth);
                height += rowHeight;
                return new Dimension(width + insets.left + insets.right,
                        height + insets.top + insets.bottom);
            }
        }

        @Override
        public void layoutContainer(Container target)
        {
            super.layoutContainer(target);
            // FlowLayout pads the outer edge by the gaps too; pull everything flush to the
            // top-left so chips line up with the text above them.
            for (Component m : target.getComponents())
            {
                Point p = m.getLocation();
                m.setLocation(p.x - getHgap(), p.y - getVgap());
            }
            // The height we need depends on the width we were given. If that turned out
            // different from what the parent planned for, ask for one more layout pass.
            int needed = preferredLayoutSize(target).height;
            if (needed != target.getHeight() && target instanceof JComponent)
            {
                JComponent jc = (JComponent) target;
                Object last = jc.getClientProperty("qw.wrapHeight");
                if (last == null || (Integer) last != needed)
                {
                    jc.putClientProperty("qw.wrapHeight", needed);
                    SwingUtilities.invokeLater(jc::revalidate);
                }
            }
        }
    }

    static JPanel chips(int hgap, int vgap)
    {
        JPanel p = new JPanel(new WrapLayout(FlowLayout.LEFT, hgap, vgap));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    /** A vertically stacked, transparent panel whose children span its full width. */
    static JPanel column()
    {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    static JPanel row(int hgap)
    {
        JPanel p = new JPanel(new BorderLayout(hgap, 0));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    /**
     * Wraps a component so a vertical stack can't stretch it taller than it needs. The height
     * is re-measured on every layout, so content that wraps onto more lines later (once the
     * panel's real width is known) still gets all the room it needs and is never clipped.
     */
    static JComponent noStretch(JComponent c)
    {
        JPanel hug = new JPanel(new BorderLayout())
        {
            @Override
            public Dimension getMaximumSize()
            {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        hug.setOpaque(false);
        hug.setAlignmentX(Component.LEFT_ALIGNMENT);
        hug.add(c, BorderLayout.CENTER);
        return hug;
    }

    static Component vgap(int h)
    {
        return Box.createRigidArea(new Dimension(0, h));
    }

    /** Rounded surface with an optional border - the base of every card, chip and button. */
    static class RoundedPanel extends JPanel
    {
        private Color fill;
        private Color stroke;
        private final int radius;
        private boolean stoneStyle;
        private boolean sunken;
        private boolean rivets;

        RoundedPanel(LayoutManager layout, Color fill, Color stroke, int radius)
        {
            super(layout);
            this.fill = fill;
            this.stroke = stroke;
            this.radius = radius;
            setOpaque(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        /** Paint as a textured, bevelled stone panel instead of a flat rounded box. */
        RoundedPanel stone(boolean withRivets)
        {
            this.stoneStyle = true;
            this.rivets = withRivets;
            return this;
        }

        RoundedPanel sunken()
        {
            this.stoneStyle = true;
            this.sunken = true;
            return this;
        }

        void setFill(Color fill)
        {
            this.fill = fill;
            repaint();
        }

        void setStroke(Color stroke)
        {
            this.stroke = stroke;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            if (stoneStyle && fill != null)
            {
                paintStone(g2, getWidth(), getHeight(), fill, sunken, rivets);
                g2.dispose();
                super.paintComponent(g);
                return;
            }
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (fill != null)
            {
                g2.setColor(fill);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), radius, radius));
            }
            if (stroke != null)
            {
                g2.setColor(stroke);
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, radius, radius));
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    /** A small rounded label: rate badges, counts, stock, members tags. */
    static class Pill extends JComponent
    {
        private String text;
        private final Font font;
        private Color fg;
        private Color bg;
        private Icon icon;

        Pill(String text, Font font, Color fg, Color bg)
        {
            this.font = font;
            this.text = safe(text, font);
            this.fg = fg;
            this.bg = bg;
            setFont(font);
            setAlignmentY(Component.CENTER_ALIGNMENT);
        }

        Pill icon(Icon icon)
        {
            this.icon = icon;
            return this;
        }

        void set(String text, Color fg, Color bg)
        {
            this.text = safe(text, font);
            this.fg = fg;
            this.bg = bg;
            revalidate();
            repaint();
        }

        /** Room the row gives us; a pill wider than that wraps its text onto more lines. */
        private int availableWidth()
        {
            Container p = getParent();
            while (p != null && p.getWidth() <= 0)
            {
                p = p.getParent();
            }
            if (p == null)
            {
                return Integer.MAX_VALUE;
            }
            Insets in = p.getInsets();
            return Math.max(40, p.getWidth() - in.left - in.right);
        }

        private java.util.List<String> lines(FontMetrics fm, int textRoom)
        {
            java.util.List<String> out = new java.util.ArrayList<>();
            if (fm.stringWidth(text) <= textRoom)
            {
                out.add(text);
                return out;
            }
            StringBuilder line = new StringBuilder();
            for (String word : text.split(" "))
            {
                String candidate = line.length() == 0 ? word : line + " " + word;
                if (fm.stringWidth(candidate) <= textRoom || line.length() == 0)
                {
                    line = new StringBuilder(candidate);
                }
                else
                {
                    out.add(line.toString());
                    line = new StringBuilder(word);
                }
            }
            out.add(line.toString());
            return out;
        }

        private int iconRoom()
        {
            return icon != null ? icon.getIconWidth() + 4 : 0;
        }

        @Override
        public Dimension getPreferredSize()
        {
            FontMetrics fm = getFontMetrics(font);
            int natural = fm.stringWidth(text) + 12 + iconRoom();
            int w = Math.min(natural, availableWidth());
            java.util.List<String> ls = lines(fm, w - 12 - iconRoom());
            int widest = 0;
            for (String l : ls)
            {
                widest = Math.max(widest, fm.stringWidth(l));
            }
            w = Math.min(w, widest + 12 + iconRoom());
            int lineH = fm.getAscent() + 2;
            int h = Math.max(fm.getAscent() + 6, 16) + (ls.size() - 1) * lineH;
            if (icon != null)
            {
                h = Math.max(h, icon.getIconHeight() + 4);
            }
            return new Dimension(w, h);
        }

        @Override
        public Dimension getMaximumSize()
        {
            return getPreferredSize();
        }

        @Override
        public Dimension getMinimumSize()
        {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Dimension d = getPreferredSize();
            int y0 = Math.max(0, (getHeight() - d.height) / 2);
            if (bg != null)
            {
                g2.setColor(bg);
                g2.fill(new RoundRectangle2D.Float(0, y0, getWidth(), d.height, 5, 5));
                g2.setColor(new Color(0, 0, 0, 130));
                g2.draw(new RoundRectangle2D.Float(0.5f, y0 + 0.5f, getWidth() - 1, d.height - 1, 5, 5));
            }
            FontMetrics fm = g2.getFontMetrics(font);
            int x = 6;
            java.util.List<String> ls = lines(fm, getWidth() - 12 - iconRoom());
            int lineH = fm.getAscent() + 2;
            int textH = fm.getAscent() + (ls.size() - 1) * lineH;
            if (icon != null)
            {
                icon.paintIcon(this, g2, x, y0 + (d.height - icon.getIconHeight()) / 2);
                x += icon.getIconWidth() + 4;
            }
            g2.setFont(font);
            int baseline = y0 + (d.height - textH) / 2 + fm.getAscent() - 1;
            for (String l : ls)
            {
                shadowText(g2, l, x, baseline, fg);
                baseline += lineH;
            }
            g2.dispose();
        }
    }

    static Color alpha(Color c, int a)
    {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), a);
    }

    static Color mix(Color a, Color b, double t)
    {
        t = Math.max(0, Math.min(1, t));
        return new Color(
                (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }

    /**
     * Makes a whole row behave like one control: hover highlight and click across the row and
     * every child in it (Swing otherwise fires "exit" as soon as the mouse moves onto a child).
     */
    static void interactive(JComponent root, Runnable onEnter, Runnable onExit, Runnable onClick)
    {
        MouseAdapter listener = new MouseAdapter()
        {
            @Override
            public void mouseEntered(MouseEvent e)
            {
                if (onEnter != null)
                {
                    onEnter.run();
                }
            }

            @Override
            public void mouseExited(MouseEvent e)
            {
                Point p = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), root);
                if (!new Rectangle(0, 0, root.getWidth(), root.getHeight()).contains(p) && onExit != null)
                {
                    onExit.run();
                }
            }

            @Override
            public void mouseReleased(MouseEvent e)
            {
                if (onClick == null || !SwingUtilities.isLeftMouseButton(e))
                {
                    return;
                }
                Point p = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), root);
                if (new Rectangle(0, 0, root.getWidth(), root.getHeight()).contains(p))
                {
                    onClick.run();
                }
            }
        };
        install(root, listener, onClick != null);
    }

    private static void install(Component c, MouseAdapter listener, boolean hand)
    {
        c.addMouseListener(listener);
        if (hand)
        {
            c.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }
        if (c instanceof Container)
        {
            for (Component child : ((Container) c).getComponents())
            {
                install(child, listener, hand);
            }
        }
    }

    // ---------------------------------------------------------------- images

    /**
     * Fits an image inside a box. Images that already fit are kept pixel-for-pixel (item sprites
     * stay crisp); larger ones are scaled down with high-quality filtering.
     */
    static BufferedImage fit(BufferedImage src, int maxW, int maxH)
    {
        if (src == null)
        {
            return null;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= maxW && h <= maxH)
        {
            return src;
        }
        double scale = Math.min((double) maxW / w, (double) maxH / h);
        int nw = Math.max(1, (int) Math.round(w * scale));
        int nh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        return out;
    }

    /**
     * The amount in the corner of an item, using the game's own rules: yellow under 100,000,
     * white "K" up to 10 million, green "M" from there.
     */
    static void paintStackText(Graphics2D g, long amount)
    {
        String text;
        Color color;
        if (amount < 100_000)
        {
            text = String.valueOf(amount);
            color = new Color(255, 255, 0);
        }
        else if (amount < 10_000_000)
        {
            text = (amount / 1000) + "K";
            color = Color.WHITE;
        }
        else
        {
            text = (amount / 1_000_000) + "M";
            color = new Color(0, 255, 128);
        }
        Font f = FontManager.getRunescapeSmallFont();
        g.setFont(f);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
        int base = g.getFontMetrics().getAscent() - 1;
        g.setColor(Color.BLACK);
        g.drawString(text, 1, base + 1);
        g.setColor(color);
        g.drawString(text, 0, base);
    }

    /**
     * Crops the empty border off a sprite and, if what's left would still fit at double
     * size within {@code box}, doubles it with hard pixel edges (no blur).
     */
    static BufferedImage enlargeSmall(BufferedImage src, int box)
    {
        if (src == null)
        {
            return null;
        }
        int minX = src.getWidth();
        int minY = src.getHeight();
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < src.getHeight(); y++)
        {
            for (int x = 0; x < src.getWidth(); x++)
            {
                if ((src.getRGB(x, y) >>> 24) > 16)
                {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0)
        {
            return src;
        }
        int w = maxX - minX + 1;
        int h = maxY - minY + 1;
        if (w * 2 > box || h * 2 > box)
        {
            return src;
        }
        BufferedImage out = new BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(src, 0, 0, w * 2, h * 2, minX, minY, maxX + 1, maxY + 1, null);
        g.dispose();
        return out;
    }

    /** Crops the empty border and scales the sprite up with hard pixel edges to fill {@code box}. */
    static BufferedImage enlargeToFill(BufferedImage src, int box)
    {
        BufferedImage cropped = cropTransparent(src);
        if (cropped == null)
        {
            return src;
        }
        double scale = Math.min((double) box / cropped.getWidth(), (double) box / cropped.getHeight());
        if (scale <= 1)
        {
            return cropped;
        }
        int w = Math.max(1, (int) Math.round(cropped.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(cropped.getHeight() * scale));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(cropped, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /** The sprite without its transparent border, or null if it's empty. */
    static BufferedImage cropTransparent(BufferedImage src)
    {
        if (src == null)
        {
            return null;
        }
        int minX = src.getWidth();
        int minY = src.getHeight();
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < src.getHeight(); y++)
        {
            for (int x = 0; x < src.getWidth(); x++)
            {
                if ((src.getRGB(x, y) >>> 24) > 16)
                {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0)
        {
            return null;
        }
        return src.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    static Icon fitIcon(BufferedImage src, int maxW, int maxH)
    {
        BufferedImage img = fit(src, maxW, maxH);
        return img != null ? new ImageIcon(img) : null;
    }

    /** Centers an icon in a fixed-size box so rows with and without icons line up. */
    static Icon boxed(Icon icon, int w, int h)
    {
        return new Icon()
        {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y)
            {
                if (icon != null)
                {
                    icon.paintIcon(c, g, x + (w - icon.getIconWidth()) / 2, y + (h - icon.getIconHeight()) / 2);
                }
            }

            @Override
            public int getIconWidth()
            {
                return w;
            }

            @Override
            public int getIconHeight()
            {
                return h;
            }
        };
    }

    /**
     * An inventory-style slot: a dark recessed square with the item sprite centred in it,
     * like the bank and inventory interfaces.
     */
    static class Slot extends JComponent
    {
        private final int size;
        private BufferedImage image;
        private boolean loading;
        private boolean fill;
        private boolean inventory;
        private long stack = -1;

        /**
         * Draw like the in-game inventory: the item straight on the background with no box,
         * and its amount in the top-left corner.
         */
        Slot inventoryStyle()
        {
            this.inventory = true;
            return this;
        }

        /** The amount to print in the corner, as the inventory does; 1 or less shows nothing. */
        void setStack(long amount)
        {
            this.stack = amount;
            repaint();
        }

        /** Scale the picture up to fill the slot (for the big picture at the top of a page). */
        Slot fillSlot()
        {
            this.fill = true;
            return this;
        }

        Slot(int size)
        {
            this.size = size;
            setAlignmentY(Component.TOP_ALIGNMENT);
        }

        void setImage(BufferedImage image)
        {
            // Item sprites are 36x32 with empty space around them. Tiny items (rings, runes,
            // seeds) are cropped and doubled so they're easy to see; everything else keeps
            // its pixel-for-pixel look.
            this.image = fill ? fit(enlargeToFill(image, size - 6), size, size) : fit(enlargeSmall(image, size - 4), size, size);
            this.loading = false;
            repaint();
        }

        void setLoading(boolean loading)
        {
            this.loading = loading;
            repaint();
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(size, size);
        }

        @Override
        public Dimension getMinimumSize()
        {
            return getPreferredSize();
        }

        @Override
        public Dimension getMaximumSize()
        {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            if (!inventory)
            {
                paintStone(g2, size, size, WELL, true, false);
            }
            if (image != null)
            {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
                g2.drawImage(image, (size - image.getWidth()) / 2, (size - image.getHeight()) / 2, null);
            }
            if (stack > 1)
            {
                paintStackText(g2, stack);
            }
            else if (loading)
            {
                g2.setColor(new Color(255, 255, 255, 40));
                int d = 3;
                int cy = size / 2 - 1;
                for (int i = -1; i <= 1; i++)
                {
                    g2.fillOval(size / 2 + i * 6 - 1, cy, d, d);
                }
            }
            g2.dispose();
        }
    }

    // ---------------------------------------------------------------- vector icons

    /** Simple painted icons, drawn crisply at any colour instead of relying on font glyphs. */
    enum Glyph
    {
        BACK, HOME, EXTERNAL, CHEVRON_DOWN, CHEVRON_RIGHT, CHECK, CROSS, SEARCH,
        TRIANGLE_UP, TRIANGLE_DOWN, COIN, INFO, CLOSE
    }

    static Icon glyph(Glyph glyph, int size, Color color)
    {
        return new Icon()
        {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y)
            {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.translate(x, y);
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(Math.max(1.4f, size / 9f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                paintGlyph(g2, glyph, size, color);
                g2.dispose();
            }

            @Override
            public int getIconWidth()
            {
                return size;
            }

            @Override
            public int getIconHeight()
            {
                return size;
            }
        };
    }

    private static void paintGlyph(Graphics2D g, Glyph glyph, int s, Color color)
    {
        float u = s / 16f;
        switch (glyph)
        {
            case BACK:
            {
                Path2D p = new Path2D.Float();
                p.moveTo(10 * u, 3 * u);
                p.lineTo(5 * u, 8 * u);
                p.lineTo(10 * u, 13 * u);
                g.draw(p);
                break;
            }
            case HOME:
            {
                Path2D roof = new Path2D.Float();
                roof.moveTo(2.5 * u, 8 * u);
                roof.lineTo(8 * u, 3 * u);
                roof.lineTo(13.5 * u, 8 * u);
                g.draw(roof);
                Path2D body = new Path2D.Float();
                body.moveTo(4.5 * u, 7 * u);
                body.lineTo(4.5 * u, 13 * u);
                body.lineTo(11.5 * u, 13 * u);
                body.lineTo(11.5 * u, 7 * u);
                g.draw(body);
                break;
            }
            case EXTERNAL:
            {
                Path2D box = new Path2D.Float();
                box.moveTo(7 * u, 3.5 * u);
                box.lineTo(3.5 * u, 3.5 * u);
                box.lineTo(3.5 * u, 12.5 * u);
                box.lineTo(12.5 * u, 12.5 * u);
                box.lineTo(12.5 * u, 9 * u);
                g.draw(box);
                Path2D arrow = new Path2D.Float();
                arrow.moveTo(8 * u, 8 * u);
                arrow.lineTo(13 * u, 3 * u);
                arrow.moveTo(9.5 * u, 3 * u);
                arrow.lineTo(13 * u, 3 * u);
                arrow.lineTo(13 * u, 6.5 * u);
                g.draw(arrow);
                break;
            }
            case CHEVRON_DOWN:
            {
                Path2D p = new Path2D.Float();
                p.moveTo(4 * u, 6 * u);
                p.lineTo(8 * u, 10 * u);
                p.lineTo(12 * u, 6 * u);
                g.draw(p);
                break;
            }
            case CHEVRON_RIGHT:
            {
                Path2D p = new Path2D.Float();
                p.moveTo(6 * u, 4 * u);
                p.lineTo(10 * u, 8 * u);
                p.lineTo(6 * u, 12 * u);
                g.draw(p);
                break;
            }
            case CHECK:
            {
                Path2D p = new Path2D.Float();
                p.moveTo(3.5 * u, 8.5 * u);
                p.lineTo(6.5 * u, 11.5 * u);
                p.lineTo(12.5 * u, 4.5 * u);
                g.draw(p);
                break;
            }
            case CROSS:
            case CLOSE:
            {
                g.drawLine(Math.round(4.5f * u), Math.round(4.5f * u), Math.round(11.5f * u), Math.round(11.5f * u));
                g.drawLine(Math.round(11.5f * u), Math.round(4.5f * u), Math.round(4.5f * u), Math.round(11.5f * u));
                break;
            }
            case SEARCH:
            {
                g.drawOval(Math.round(3 * u), Math.round(3 * u), Math.round(7 * u), Math.round(7 * u));
                g.drawLine(Math.round(9.2f * u), Math.round(9.2f * u), Math.round(13 * u), Math.round(13 * u));
                break;
            }
            case TRIANGLE_UP:
            {
                Path2D p = new Path2D.Float();
                p.moveTo(8 * u, 4 * u);
                p.lineTo(13 * u, 11 * u);
                p.lineTo(3 * u, 11 * u);
                p.closePath();
                g.fill(p);
                break;
            }
            case TRIANGLE_DOWN:
            {
                Path2D p = new Path2D.Float();
                p.moveTo(3 * u, 5 * u);
                p.lineTo(13 * u, 5 * u);
                p.lineTo(8 * u, 12 * u);
                p.closePath();
                g.fill(p);
                break;
            }
            case COIN:
            {
                g.setColor(new Color(214, 160, 40));
                g.fillOval(Math.round(2 * u), Math.round(4 * u), Math.round(10 * u), Math.round(9 * u));
                g.setColor(new Color(255, 214, 90));
                g.fillOval(Math.round(4 * u), Math.round(2 * u), Math.round(10 * u), Math.round(9 * u));
                g.setColor(new Color(170, 120, 20));
                g.setStroke(new BasicStroke(1f));
                g.drawOval(Math.round(4 * u), Math.round(2 * u), Math.round(10 * u), Math.round(9 * u));
                break;
            }
            case INFO:
            {
                g.drawOval(Math.round(2 * u), Math.round(2 * u), Math.round(12 * u), Math.round(12 * u));
                g.drawLine(Math.round(8 * u), Math.round(7.5f * u), Math.round(8 * u), Math.round(11 * u));
                g.fillOval(Math.round(7.2f * u), Math.round(4.3f * u), 2, 2);
                break;
            }
            default:
                break;
        }
    }
}
