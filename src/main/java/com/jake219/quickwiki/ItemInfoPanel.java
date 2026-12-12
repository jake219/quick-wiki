package com.jake219.quickwiki;

import com.jake219.quickwiki.QuickWikiUi.Glyph;
import com.jake219.quickwiki.QuickWikiUi.Pill;
import com.jake219.quickwiki.QuickWikiUi.RoundedPanel;
import com.jake219.quickwiki.QuickWikiUi.Slot;
import com.jake219.quickwiki.QuickWikiUi.WrapText;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.LinkBrowser;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.jake219.quickwiki.QuickWikiUi.*;

/**
 * The Quick Wiki side panel.
 * <p>
 * Layout: a fixed header (navigation, the looked-up thing, tabs) over a single scrolling
 * content area. Three tabs:
 * <ul>
 *   <li><b>Overview</b> - price and chart, value, key facts, properties, description</li>
 *   <li><b>Sources</b> - every way to get it: contents, creation, drops, shops</li>
 *   <li><b>Stats</b> - equipment bonuses or monster combat stats</li>
 * </ul>
 * All methods must be called on the Swing thread.
 */
@Slf4j
public class ItemInfoPanel extends PluginPanel
{
    enum Kind
    {
        ITEM, NPC, OBJECT
    }

    static final String TAB_OVERVIEW = "OVERVIEW";
    static final String TAB_SOURCES = "SOURCES";
    static final String TAB_STATS = "STATS";

    private static final String PLUGIN_VERSION = "3.0.0";
    private static final String ISSUES_URL = "https://github.com/jake219/quick-wiki/issues";
    private static final String SUPPORT_URL = "https://buymeacoffee.com/jacob6444";
    private static final String WIKI_HOME = "https://oldschool.runescape.wiki/";
    private static final String[] GRAPH_RANGES = {"1D", "1W", "1M", "1Y"};
    private static final int FILTER_THRESHOLD = 10;
    private static final int ROW_CHUNK = 16;
    /** Rows shown before a "Show more" button. Keeps huge source lists (Law rune) light. */
    private static final int ROW_PAGE = 60;
    private static final Color ROW_SHADE = new Color(0, 0, 0, 42);
    private static final Color LOOT_CARD = new Color(255, 255, 255, 11);
    private static final Color LOOT_CARD_EDGE = new Color(0, 0, 0, 80);
    private static final Color LOOT_CARD_HOVER = new Color(255, 214, 140, 34);
    private static final Color ROW_HOVER = new Color(255, 214, 140, 30);
    private static final Color TAB_ACTIVE = new Color(112, 42, 26);

    // ---------------------------------------------------------------- listeners

    private Runnable backListener;
    private Runnable homeListener;
    private Runnable graphRangeListener;
    private Runnable retryListener;
    private ItemInfoClient.ItemSourcesData lastItemSources;
    private boolean sourcesNeedBuild;
    private BiConsumer<String, String> sourceClickListener;
    private Consumer<String> itemClickListener;

    // ---------------------------------------------------------------- settings & state

    private boolean showTooltips = true;
    private boolean showTrends = true;
    private int playerCombatLevel = -1;
    private String graphRange = "1M";

    private Kind kind = Kind.ITEM;
    private String displayName = "";
    private String wikiPageName;
    private long gePrice;
    private int highAlch;
    private int lowAlch;
    private ItemInfoClient.Market market;
    private ItemInfoClient.InfoboxData itemInfo;
    private ItemInfoClient.NpcInfoboxData npcInfo;
    private ItemInfoClient.ObjectInfoboxData objectInfo;
    private String description;
    private boolean descriptionExpanded;

    private String currentTab = TAB_OVERVIEW;
    private String pendingTab;
    private boolean statsTabVisible;
    private boolean sourcesLoading;
    private int sourcesCount = -1;
    private int pendingSourceTables;

    /** Bumped whenever the page changes, so slow background row building can tell it's stale. */
    private int pageGeneration;
    /** Bumped when item-source rendering is replaced or no longer visible. */
    private int sourceBuildGeneration;

    /** Item sprites already resolved for this page, by item name. */
    private final Map<String, BufferedImage> itemIcons = new HashMap<>();
    /** Slots on screen waiting for (or showing) a sprite, by item name. */
    private final Map<String, List<Slot>> itemSlots = new HashMap<>();
    /** Collapsed state of source sections, remembered for the session. */
    private static final Map<String, Boolean> collapsed = new HashMap<>();

    static
    {
        // Shared tables (rare drop table, gem table) are the same on every monster; start closed.
        collapsed.put("shared-tables", true);
    }

    /** Value shown on drop rows: Grand Exchange or high alchemy. Remembered for the session. */
    private static boolean valueByAlch = false;
    /** Unit prices for items on this page, by name: {ge, highAlch}. */
    private final Map<String, long[]> itemValues = new HashMap<>();
    /** Items whose price couldn't be found (untradeable, unresolved). */
    private final java.util.Set<String> unpricedItems = new java.util.HashSet<>();
    /** Value labels on screen, by item name, refreshed as prices arrive. */
    private final Map<String, List<Runnable>> valueRefreshers = new HashMap<>();
    /** "Average per kill" read-outs on screen, recomputed as prices arrive. */
    private final List<Runnable> averageRefreshers = new ArrayList<>();

    // sprite icons handed in by the plugin (with drawn fallbacks)
    private Icon coinIcon;
    private Icon highAlchIcon;
    private Icon lowAlchIcon;
    private Icon maxHitIcon;
    private Icon poisonIcon;
    private Icon questIcon;
    private Icon noteIcon;
    private Icon aggressiveIcon;
    private Icon memberIcon;
    private Icon f2pIcon;
    private Icon tradeableIcon;
    private Icon equipableIcon;
    private Icon yesIcon;
    private Icon noIcon;
    private BufferedImage pluginIcon;

    // ---------------------------------------------------------------- components

    private final JPanel header = new JPanel(new BorderLayout())
    {
        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setPaint(stone(HEADER_BG));
            g2.fillRect(0, 0, getWidth(), getHeight());
            g2.setColor(BRONZE);
            g2.fillRect(0, getHeight() - 3, getWidth(), 1);
            g2.setColor(OUTLINE);
            g2.fillRect(0, getHeight() - 2, getWidth(), 2);
            g2.dispose();
        }
    };
    private final NavButton backButton = new NavButton(Glyph.BACK, "Back");
    private final NavButton homeButton = new NavButton(Glyph.HOME, "Home");
    private final NavButton wikiButton = new NavButton(Glyph.EXTERNAL, "Open on the OSRS Wiki");
    private final Slot heroSlot = new Slot(56).fillSlot();
    private final WrapText heroName = new WrapText("", bold(), KIND_ITEM).widthHint(160);
    private final JPanel heroMeta = chips(4, 3);
    private final TabStrip tabs = new TabStrip();
    private final JPanel pageHeader = column();
    private boolean pageShown;

    // ---------------------------------------------------------------- search state

    /** What the search box looks for. Picked by the user so results stay on-topic. */
    public enum SearchType
    {
        ITEM("Item", "Search items..."),
        NPC("NPC", "Search NPCs & monsters..."),
        OBJECT("Object", "Search objects...");

        final String label;
        final String placeholder;

        SearchType(String label, String placeholder)
        {
            this.label = label;
            this.placeholder = placeholder;
        }
    }

    /** One search result. */
    public static final class SearchResult
    {
        public String name;
        public SearchType type;
        public int gameId = -1;
        public String subtitle;
    }

    /** Shown before the box is clicked, when no type has been picked for this search yet. */
    private static final String IDLE_PLACEHOLDER = "Search the wiki...";
    /** Remembered for the session, so the type you used last is already selected. */
    private static SearchType searchType = SearchType.ITEM;
    private final SearchField searchField = new SearchField();
    private final JPanel typePicker = new JPanel(new GridLayout(1, 3, 3, 0));
    private final Map<SearchType, TypeButton> typeButtons = new EnumMap<>(SearchType.class);
    private final JPanel resultsView = column();
    private javax.swing.Timer searchDebounce;
    private BiConsumer<SearchType, String> searchListener;
    private Consumer<SearchResult> searchSelectListener;
    private boolean searching;
    private boolean suppressSearchEvents;
    private List<SearchResult> shownResults = new ArrayList<>();
    private final List<RoundedPanel> resultRows = new ArrayList<>();
    private int selectedResult = -1;
    private final Map<String, List<Slot>> searchSlots = new HashMap<>();
    private final Map<String, BufferedImage> searchIcons = new HashMap<>();
    private final Map<String, BufferedImage> skillIcons = new HashMap<>();
    /** Real item sprites used as icons (bond for members, hammer for creation...). */
    private final Map<String, BufferedImage> themeIcons = new HashMap<>();

    private final ScrollColumn body = new ScrollColumn();
    private final JScrollPane scroll = new JScrollPane(body);
    private final CardLayout bodyCardLayout = new CardLayout();
    private final Map<JComponent, String> bodyCards = new IdentityHashMap<>();
    private JComponent activeBodyView;
    private int bodyCardSequence;
    // Hidden cards may be taller; only the selected page should determine the scroll range.
    private final JPanel bodyViews = new JPanel(bodyCardLayout)
    {
        @Override
        public Dimension getPreferredSize()
        {
            if (activeBodyView == null)
            {
                return super.getPreferredSize();
            }
            Dimension preferred = activeBodyView.getPreferredSize();
            Insets insets = getInsets();
            return new Dimension(preferred.width + insets.left + insets.right,
                    preferred.height + insets.top + insets.bottom);
        }
    };

    private final JPanel overviewView = column();
    private JPanel sourcesView = column();
    private JPanel sourcesBuildingView;
    private final JPanel statsView = column();
    private JPanel homeView;

    // overview slots, filled as data arrives
    private final JPanel priceSlot = column();
    private final JPanel glanceSlot = column();
    private final JPanel propertiesSlot = column();
    private final JPanel descriptionSlot = column();

    private PriceChart chart;

    public ItemInfoPanel()
    {
        super(false);
        setLayout(new BorderLayout());
        setBackground(BG);
        setBorder(BorderFactory.createEmptyBorder());

        buildHeader();

        body.setLayout(new BorderLayout());
        body.setBackground(BG);
        body.setOpaque(true);
        body.setBorder(BorderFactory.createEmptyBorder(PAD, PAD, PAD + 4, PAD));
        bodyViews.setOpaque(false);
        body.add(bodyViews, BorderLayout.NORTH);

        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        scroll.getVerticalScrollBar().setPreferredSize(new Dimension(7, 0));
        scroll.getViewport().setBackground(BG);
        scroll.setBackground(BG);
        scroll.setPreferredSize(new Dimension(10, 300));

        for (JPanel view : new JPanel[]{overviewView, sourcesView, statsView})
        {
            view.setOpaque(false);
        }
        arrangeOverview();

        add(header, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        showHome();
    }

    // =====================================================================================
    // Header
    // =====================================================================================

    private void buildHeader()
    {
        header.setBackground(HEADER_BG);
        header.setOpaque(true);
        header.setBorder(BorderFactory.createEmptyBorder(6, PAD, 9, PAD));

        backButton.onClick(() ->
        {
            if (backListener != null)
            {
                backListener.run();
            }
        });
        homeButton.onClick(() ->
        {
            if (homeListener != null)
            {
                homeListener.run();
            }
            else
            {
                showHome();
            }
        });
        wikiButton.setLabel("Wiki");
        wikiButton.onClick(() ->
        {
            if (wikiPageName != null)
            {
                LinkBrowser.browse(wikiUrl(wikiPageName));
            }
        });

        JPanel navLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        navLeft.setOpaque(false);
        navLeft.add(backButton);
        navLeft.add(Box.createHorizontalStrut(3));
        navLeft.add(homeButton);

        JPanel nav = row(0);
        nav.add(navLeft, BorderLayout.WEST);
        nav.add(wikiButton, BorderLayout.EAST);

        heroSlot.setAlignmentY(Component.TOP_ALIGNMENT);
        JPanel heroText = column();
        heroText.add(heroName);
        heroText.add(vgap(3));
        heroText.add(heroMeta);

        JPanel hero = row(10);
        hero.setBorder(BorderFactory.createEmptyBorder(8, 0, 8, 0));
        JPanel slotHolder = new JPanel(new BorderLayout());
        slotHolder.setOpaque(false);
        slotHolder.add(heroSlot, BorderLayout.NORTH);
        hero.add(slotHolder, BorderLayout.WEST);
        hero.add(heroText, BorderLayout.CENTER);

        JPanel stack = column();
        stack.add(nav);
        stack.add(vgap(7));
        stack.add(noStretch(searchField));
        typePicker.setVisible(false);
        stack.add(typePicker);

        pageHeader.add(hero);
        pageHeader.add(tabs);
        pageHeader.add(vgap(2));
        stack.add(pageHeader);

        header.add(stack, BorderLayout.CENTER);
        buildSearch();
    }

    private void updateNavButtons()
    {
        wikiButton.setEnabledLook(wikiPageName != null);
    }

    public void setBackEnabled(boolean enabled)
    {
        backButton.setEnabledLook(enabled);
        backButton.setVisible(true);
    }

    private void updateHeroMeta()
    {
        heroMeta.removeAll();
        switch (kind)
        {
            case NPC:
            {
                boolean monster = npcInfo != null && npcInfo.combatLevel != null
                        && !npcInfo.combatLevel.trim().isEmpty() && !"0".equals(npcInfo.combatLevel.trim());
                heroMeta.add(kindPill(monster ? "Monster" : "NPC", KIND_NPC));
                if (monster)
                {
                    String lvl = npcInfo.combatLevel.trim();
                    Color c = combatLevelColor(lvl);
                    heroMeta.add(new Pill("Lvl " + lvl, small(), c, alpha(c, 34)).icon(combatIcon(13)));
                }
                addMembersPill(npcInfo != null ? npcInfo.members : null);
                break;
            }
            case OBJECT:
                heroMeta.add(kindPill("Object", KIND_OBJECT));
                addMembersPill(objectInfo != null ? objectInfo.members : null);
                break;
            case ITEM:
            default:
            {
                heroMeta.add(kindPill("Item", KIND_ITEM));
                addMembersPill(itemInfo != null ? itemInfo.members : null);
                long price = currentPrice();
                if (price > 0)
                {
                    heroMeta.add(new Pill(compactGp(price) + " gp", small(), GOLD, alpha(GOLD, 26))
                            .icon(fitIconOrNull(coinIcon(), 12)));
                }
                break;
            }
        }
        heroMeta.revalidate();
        heroMeta.repaint();
    }

    /** Small skill icon (attack, slayer, ...) as provided by the client, sized for rows. */
    private Icon skill(String key)
    {
        BufferedImage img = skillIcons.get(key);
        return img != null ? fitIcon(img, 16, 16) : null;
    }

    /** The icon for an attack style: melee styles use Attack, magic and ranged their own. */
    private Icon styleIcon(String style)
    {
        String s = style != null ? style.toLowerCase(Locale.ROOT) : "";
        if (s.contains("magic") || s.contains("mage"))
        {
            return theme("magic", 16, skill("magic"));
        }
        if (s.contains("range"))
        {
            return theme("ranged", 16, skill("ranged"));
        }
        return theme("melee", 16, skill("attack"));
    }

    private static BufferedImage toImage(Icon icon)
    {
        if (icon == null)
        {
            return null;
        }
        BufferedImage img = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        icon.paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }

    /** Hands the panel an item sprite to use as an icon for {@code key}. */
    public void setThemeIcon(String key, BufferedImage image)
    {
        if (image != null && !isBlank(image))
        {
            themeIcons.put(key, trim(image));
            if ("ge-search".equals(key))
            {
                searchIcon = fitIcon(trim(image), 14, 14);
                repaint();
            }
        }
    }

    /** The item sprite for {@code key} at icon size, or {@code fallback} if it isn't loaded. */
    private Icon theme(String key, int size, Icon fallback)
    {
        BufferedImage img = themeIcons.get(key);
        return img != null ? fitIcon(img, size, size) : fallback;
    }

    /**
     * Item sprites sit in a 36x32 canvas with empty space around them. Cropping to the
     * visible pixels first makes them fill the icon box instead of looking tiny.
     */
    private static BufferedImage trim(BufferedImage img)
    {
        int minX = img.getWidth();
        int minY = img.getHeight();
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < img.getHeight(); y++)
        {
            for (int x = 0; x < img.getWidth(); x++)
            {
                if ((img.getRGB(x, y) >>> 24) > 0)
                {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < minX || maxY < minY)
        {
            return img;
        }
        int w = maxX - minX + 1;
        int h = maxY - minY + 1;
        int side = Math.max(w, h);
        BufferedImage out = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(img.getSubimage(minX, minY, w, h), (side - w) / 2, (side - h) / 2, null);
        g.dispose();
        return out;
    }

    public void setSkillIcon(String key, BufferedImage image)
    {
        if (image != null)
        {
            skillIcons.put(key, image);
        }
    }

    private Icon skillSmall(String key)
    {
        BufferedImage img = skillIcons.get(key);
        return img != null ? fitIcon(img, 12, 12) : null;
    }

    private Icon membersIcon(String members)
    {
        if (members != null && "No".equalsIgnoreCase(members.trim()))
        {
            return f2pIcon;
        }
        return theme("members", 16, memberIcon);
    }

    /** The GE's magnifier sprite, shared by the search and filter boxes. */
    private static Icon searchIcon;

    private Pill kindPill(String text, Color color)
    {
        return new Pill(text, small(), color, alpha(color, 30));
    }

    private void addMembersPill(String members)
    {
        if (members == null)
        {
            return;
        }
        String m = members.trim();
        if ("Yes".equalsIgnoreCase(m))
        {
            heroMeta.add(new Pill("Members", small(), GOLD, alpha(GOLD, 24)).icon(theme("members", 13, fitIconOrNull(memberIcon, 12))));
        }
        else if ("No".equalsIgnoreCase(m))
        {
            heroMeta.add(new Pill("Free", small(), TEXT_DIM, alpha(TEXT_DIM, 24)).icon(fitIconOrNull(f2pIcon, 12)));
        }
    }

    private Icon fitIconOrNull(Icon icon, int size)
    {
        if (icon == null)
        {
            return null;
        }
        if (icon.getIconWidth() <= size && icon.getIconHeight() <= size)
        {
            return icon;
        }
        if (icon instanceof ImageIcon && ((ImageIcon) icon).getImage() instanceof BufferedImage)
        {
            return fitIcon((BufferedImage) ((ImageIcon) icon).getImage(), size, size);
        }
        BufferedImage img = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        icon.paintIcon(null, g, 0, 0);
        g.dispose();
        return fitIcon(img, size, size);
    }

    // =====================================================================================
    // Search
    // =====================================================================================

    private void buildSearch()
    {
        typePicker.setOpaque(false);
        typePicker.setAlignmentX(Component.LEFT_ALIGNMENT);
        typePicker.setBorder(BorderFactory.createEmptyBorder(5, 0, 0, 0));
        for (SearchType t : SearchType.values())
        {
            TypeButton b = new TypeButton(t);
            typeButtons.put(t, b);
            typePicker.add(b);
        }
        typePicker.setMaximumSize(new Dimension(Integer.MAX_VALUE, 27));
        searchField.setPlaceholder(IDLE_PLACEHOLDER);

        searchDebounce = new javax.swing.Timer(220, e -> runSearch());
        searchDebounce.setRepeats(false);

        searchField.getDocument().addDocumentListener(new DocumentListener()
        {
            @Override
            public void insertUpdate(DocumentEvent e)
            {
                onSearchTextChanged();
            }

            @Override
            public void removeUpdate(DocumentEvent e)
            {
                onSearchTextChanged();
            }

            @Override
            public void changedUpdate(DocumentEvent e)
            {
                onSearchTextChanged();
            }
        });

        searchField.addFocusListener(new java.awt.event.FocusAdapter()
        {
            @Override
            public void focusGained(java.awt.event.FocusEvent e)
            {
                searchField.setPlaceholder(searchType.placeholder);
                showTypePicker(true);
            }

            @Override
            public void focusLost(java.awt.event.FocusEvent e)
            {
                if (searchField.getText().trim().isEmpty())
                {
                    searchField.setPlaceholder(IDLE_PLACEHOLDER);
                    showTypePicker(false);
                }
            }
        });

        searchField.addKeyListener(new java.awt.event.KeyAdapter()
        {
            @Override
            public void keyPressed(java.awt.event.KeyEvent e)
            {
                switch (e.getKeyCode())
                {
                    case java.awt.event.KeyEvent.VK_DOWN:
                        moveSelection(1);
                        e.consume();
                        break;
                    case java.awt.event.KeyEvent.VK_UP:
                        moveSelection(-1);
                        e.consume();
                        break;
                    case java.awt.event.KeyEvent.VK_ENTER:
                        if (!shownResults.isEmpty())
                        {
                            openResult(shownResults.get(Math.max(0, selectedResult)));
                        }
                        e.consume();
                        break;
                    case java.awt.event.KeyEvent.VK_ESCAPE:
                        clearSearch();
                        e.consume();
                        break;
                    default:
                        break;
                }
            }
        });
        searchField.onClear(this::clearSearch);
    }

    private void showTypePicker(boolean show)
    {
        if (typePicker.isVisible() != show)
        {
            typePicker.setVisible(show);
            header.revalidate();
            header.repaint();
        }
    }

    private void setSearchType(SearchType type)
    {
        searchType = type;
        for (TypeButton b : typeButtons.values())
        {
            b.repaint();
        }
        searchField.setPlaceholder(type.placeholder);
        searchField.requestFocusInWindow();
        if (searching)
        {
            showSearchStatus("Searching...", true);
            searchDebounce.restart();
        }
    }

    private void onSearchTextChanged()
    {
        if (suppressSearchEvents)
        {
            return;
        }
        String text = searchField.getText().trim();
        if (text.isEmpty())
        {
            exitSearch();
            return;
        }
        if (!searching)
        {
            searching = true;
            pageHeader.setVisible(false);
            showTypePicker(true);
            setBody(resultsView);
        }
        if (text.length() < 2)
        {
            searchDebounce.stop();
            showSearchStatus("Keep typing...", false);
            return;
        }
        showSearchStatus("Searching...", true);
        searchDebounce.restart();
    }

    private void runSearch()
    {
        String text = searchField.getText().trim();
        if (text.length() >= 2 && searchListener != null)
        {
            searchListener.accept(searchType, text);
        }
    }

    /** Results for a search. Ignored if the box has changed since it was asked. */
    public void setSearchResults(SearchType type, String query, List<SearchResult> results)
    {
        if (!searching || type != searchType || !query.equalsIgnoreCase(searchField.getText().trim()))
        {
            return;
        }
        shownResults = results != null ? results : new ArrayList<>();
        resultRows.clear();
        searchSlots.clear();
        resultsView.removeAll();

        if (shownResults.isEmpty())
        {
            JPanel content = column();
            content.add(noticeRow(Glyph.SEARCH, ORANGE, "No " + typeNoun(type) + " found"));
            content.add(vgap(6));
            content.add(new WrapText("Nothing matches \"" + query + "\". Check the spelling, try fewer letters, "
                    + "or switch the type above.", regular(), TEXT_DIM));
            resultsView.add(card("Search " + typeNoun(type), null, content));
        }
        else
        {
            JPanel list = column();
            for (int i = 0; i < shownResults.size(); i++)
            {
                RoundedPanel row = resultRow(shownResults.get(i), i);
                resultRows.add(row);
                list.add(row);
            }
            String title = shownResults.size() + " " + typeNoun(type);
            resultsView.add(card(title, null, list));
            resultsView.add(vgap(6));
            WrapText hint = new WrapText("Arrows to pick, Enter opens, Esc closes", regular(), TEXT_DIM);
            hint.setBorder(BorderFactory.createEmptyBorder(0, 4, 0, 0));
            resultsView.add(hint);
        }
        selectedResult = shownResults.isEmpty() ? -1 : 0;
        paintSelection();
        resultsView.revalidate();
        resultsView.repaint();
    }

    private static String typeNoun(SearchType t)
    {
        return t == SearchType.NPC ? "NPCs & monsters" : t == SearchType.OBJECT ? "objects" : "items";
    }

    private RoundedPanel resultRow(SearchResult r, int index)
    {
        RoundedPanel row = new RoundedPanel(new BorderLayout(8, 0), null, null, 4);
        row.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 6));
        Slot slot = new Slot(36);
        BufferedImage known = searchIcons.get(r.name);
        if (known != null)
        {
            slot.setImage(known);
        }
        else
        {
            slot.setLoading(true);
        }
        searchSlots.computeIfAbsent(r.name, k -> new ArrayList<>()).add(slot);
        JPanel slotHolder = new JPanel(new BorderLayout());
        slotHolder.setOpaque(false);
        slotHolder.add(slot, BorderLayout.NORTH);
        row.add(slotHolder, BorderLayout.WEST);

        Color nameColor = r.type == SearchType.NPC ? KIND_NPC : r.type == SearchType.OBJECT ? KIND_OBJECT : KIND_ITEM;
        JPanel text = new JPanel(new GridBagLayout());
        text.setOpaque(false);
        JPanel stack = column();
        WrapText name = new WrapText(r.name, regular(), nameColor).widthHint(130);
        stack.add(name);
        if (r.subtitle != null)
        {
            stack.add(label(r.subtitle, regular(), r.subtitle.endsWith(" gp") ? GOLD : TEXT_FAINT));
        }
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.weightx = 1;
        text.add(stack, gc);
        row.add(text, BorderLayout.CENTER);

        interactive(row, () ->
        {
            selectedResult = index;
            paintSelection();
        }, null, () -> openResult(r));
        row.putClientProperty("name", name);
        row.putClientProperty("color", nameColor);
        return row;
    }

    private void moveSelection(int delta)
    {
        if (shownResults.isEmpty())
        {
            return;
        }
        selectedResult = Math.max(0, Math.min(shownResults.size() - 1, selectedResult + delta));
        paintSelection();
        RoundedPanel row = resultRows.get(selectedResult);
        SwingUtilities.invokeLater(() -> row.scrollRectToVisible(new Rectangle(0, 0, row.getWidth(), row.getHeight())));
    }

    private void paintSelection()
    {
        for (int i = 0; i < resultRows.size(); i++)
        {
            boolean on = i == selectedResult;
            RoundedPanel row = resultRows.get(i);
            row.setFill(on ? ROW_HOVER : (i % 2 == 1 ? ROW_SHADE : null));
            Object name = row.getClientProperty("name");
            Object color = row.getClientProperty("color");
            if (name instanceof WrapText && color instanceof Color)
            {
                ((WrapText) name).setForeground(on ? LINK_HOVER : (Color) color);
            }
        }
    }

    private void openResult(SearchResult r)
    {
        clearSearch();
        if (searchSelectListener != null)
        {
            searchSelectListener.accept(r);
        }
    }

    private void showSearchStatus(String text, boolean spinner)
    {
        resultsView.removeAll();
        shownResults = new ArrayList<>();
        resultRows.clear();
        selectedResult = -1;
        JPanel content = column();
        JLabel l = label(text, regular(), TEXT_DIM);
        if (spinner)
        {
            l.setIcon(new Spinner());
            l.setIconTextGap(8);
        }
        content.add(l);
        resultsView.add(card("Search " + typeNoun(searchType), null, content));
        resultsView.revalidate();
        resultsView.repaint();
    }

    /** Empties the search box and puts back whatever was showing before. */
    private void clearSearch()
    {
        if (searchDebounce != null)
        {
            searchDebounce.stop();
        }
        suppressSearchEvents = true;
        try
        {
            searchField.setText("");
        }
        finally
        {
            suppressSearchEvents = false;
        }
        exitSearch();
        searchIcons.clear();
        searchSlots.clear();
        if (!searchField.isFocusOwner())
        {
            searchField.setPlaceholder(IDLE_PLACEHOLDER);
            showTypePicker(false);
        }
    }

    private void exitSearch()
    {
        if (!searching)
        {
            return;
        }
        searching = false;
        shownResults = new ArrayList<>();
        resultRows.clear();
        if (pageShown)
        {
            pageHeader.setVisible(true);
            selectTab(currentTab);
        }
        else
        {
            if (homeView == null)
            {
                homeView = buildHomeView();
            }
            setBody(homeView);
        }
        revalidate();
        repaint();
    }

    public void updateSearchIcon(String name, BufferedImage icon)
    {
        if (name == null || icon == null)
        {
            return;
        }
        searchIcons.put(name, icon);
        List<Slot> slots = searchSlots.get(name);
        if (slots != null)
        {
            for (Slot s : slots)
            {
                s.setImage(icon);
            }
        }
    }

    public void markSearchIconMissing(String name)
    {
        List<Slot> slots = searchSlots.get(name);
        if (slots != null)
        {
            for (Slot s : slots)
            {
                s.setLoading(false);
            }
        }
    }

    public void setSearchListener(BiConsumer<SearchType, String> listener)
    {
        this.searchListener = listener;
    }

    public void setSearchSelectListener(Consumer<SearchResult> listener)
    {
        this.searchSelectListener = listener;
    }

    /** Item / NPC / Object switch under the search box. */
    private final class TypeButton extends JComponent
    {
        private final SearchType type;
        private boolean hover;

        TypeButton(SearchType type)
        {
            this.type = type;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter()
            {
                @Override
                public void mousePressed(MouseEvent e)
                {
                    setSearchType(type);
                }

                @Override
                public void mouseEntered(MouseEvent e)
                {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e)
                {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(50, 22);
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            boolean on = type == searchType;
            paintStone(g2, getWidth(), getHeight(), on ? TAB_ACTIVE : hover ? SURFACE_HOVER : SURFACE, false, false);
            Color c = type == SearchType.NPC ? KIND_NPC : type == SearchType.OBJECT ? KIND_OBJECT : KIND_ITEM;
            g2.setFont(small());
            FontMetrics fm = g2.getFontMetrics();
            int dot = 6;
            int tw = fm.stringWidth(type.label) + dot + 4;
            int x = (getWidth() - tw) / 2;
            int cy = getHeight() / 2;
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(OUTLINE);
            g2.fillOval(x, cy - dot / 2, dot + 1, dot + 1);
            g2.setColor(on ? c : shade(c, -70));
            g2.fillOval(x, cy - dot / 2, dot, dot);
            shadowText(g2, type.label, x + dot + 4, (getHeight() + fm.getAscent() - fm.getDescent()) / 2,
                    on ? ORANGE : hover ? TEXT : TEXT_DIM);
            g2.dispose();
        }
    }

    /** The search box: sunken stone, magnifier, placeholder and a clear button. */
    private static final class SearchField extends JTextField
    {
        private String placeholder = "";
        private Runnable onClear;

        SearchField()
        {
            setFont(regular());
            setForeground(TEXT);
            setCaretColor(ORANGE);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(5, 24, 5, 22));
            addMouseListener(new MouseAdapter()
            {
                @Override
                public void mousePressed(MouseEvent e)
                {
                    if (!getText().isEmpty() && e.getX() > getWidth() - 20 && onClear != null)
                    {
                        onClear.run();
                    }
                }
            });
            addMouseMotionListener(new java.awt.event.MouseMotionAdapter()
            {
                @Override
                public void mouseMoved(MouseEvent e)
                {
                    setCursor(!getText().isEmpty() && e.getX() > getWidth() - 20
                            ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                            : Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
                }
            });
        }

        void setPlaceholder(String placeholder)
        {
            this.placeholder = placeholder;
            repaint();
        }

        void onClear(Runnable r)
        {
            this.onClear = r;
        }

        @Override
        public Dimension getPreferredSize()
        {
            Dimension d = super.getPreferredSize();
            return new Dimension(d.width, Math.max(d.height, 26));
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            paintStone(g2, getWidth(), getHeight(), FIELD, true, false);
            if (isFocusOwner())
            {
                g2.setColor(alpha(ORANGE, 120));
                g2.drawRect(1, 1, getWidth() - 3, getHeight() - 3);
            }
            Icon mag = searchIcon != null ? searchIcon : glyph(Glyph.SEARCH, 14, isFocusOwner() ? ORANGE : TEXT_DIM);
            mag.paintIcon(this, g2, 5 + (14 - mag.getIconWidth()) / 2, (getHeight() - mag.getIconHeight()) / 2);
            if (!getText().isEmpty())
            {
                glyph(Glyph.CLOSE, 12, TEXT_DIM).paintIcon(this, g2, getWidth() - 17, (getHeight() - 12) / 2);
            }
            g2.dispose();
            Graphics2D g3 = (Graphics2D) g.create();
            crisp(g3);
            super.paintComponent(g3);
            g3.dispose();
            if (getText().isEmpty())
            {
                Graphics2D g4 = (Graphics2D) g.create();
                g4.setFont(getFont());
                FontMetrics fm = g4.getFontMetrics();
                shadowText(g4, placeholder, 24, (getHeight() + fm.getAscent() - fm.getDescent()) / 2, TEXT_FAINT);
                g4.dispose();
            }
        }
    }

    // =====================================================================================
    // Page lifecycle
    // =====================================================================================

    /** The start screen. */
    public void showHome()
    {
        pageGeneration++;
        pageShown = false;
        pageHeader.setVisible(false);
        clearSearch();
        if (homeView == null)
        {
            homeView = buildHomeView();
        }
        setBody(homeView);
        revalidate();
        repaint();
    }

    /**
     * Starts a fresh page. Everything from the previous page is cleared and each section shows
     * a placeholder until its data arrives.
     */
    public void showLoading(Kind kind, String name)
    {
        pageGeneration++;
        this.kind = kind;
        this.displayName = name != null ? name : "";
        this.wikiPageName = null;
        this.gePrice = 0;
        this.highAlch = 0;
        this.lowAlch = 0;
        this.market = null;
        this.itemInfo = null;
        this.npcInfo = null;
        this.objectInfo = null;
        this.description = null;
        this.descriptionExpanded = false;
        this.statsTabVisible = false;
        this.sourcesLoading = true;
        this.sourcesCount = -1;
        this.pendingTab = null;
        this.lastItemSources = null;
        itemIcons.clear();
        itemSlots.clear();
        itemValues.clear();
        unpricedItems.clear();
        valueRefreshers.clear();
        averageRefreshers.clear();

        pageShown = true;
        clearSearch();
        pageHeader.setVisible(true);

        heroName.setForeground(kind == Kind.NPC ? KIND_NPC : kind == Kind.OBJECT ? KIND_OBJECT : KIND_ITEM);
        heroName.setSafeText(displayName);
        heroSlot.setImage(null);
        heroSlot.setLoading(true);
        updateHeroMeta();
        updateNavButtons();

        arrangeOverview();
        priceSlot.removeAll();
        glanceSlot.removeAll();
        propertiesSlot.removeAll();
        descriptionSlot.removeAll();
        propertiesSlot.add(skeletonCard("Properties", 5));
        descriptionSlot.add(skeletonCard("Description", 3));

        statsView.removeAll();
        statsView.add(loadingCard("Loading stats..."));

        refreshTabs();
        selectTab(TAB_OVERVIEW);
        resetSourcesViewForLoading();
        revalidate();
        repaint();
    }

    /**
     * Overview order. Items: what it is (properties), then what it's worth, then the write-up.
     * NPCs and objects: key combat facts first, then properties, then the write-up.
     */
    private void arrangeOverview()
    {
        overviewView.removeAll();
        if (kind == Kind.ITEM)
        {
            overviewView.add(propertiesSlot);
            overviewView.add(priceSlot);
            overviewView.add(glanceSlot);
        }
        else
        {
            overviewView.add(glanceSlot);
            overviewView.add(propertiesSlot);
            overviewView.add(priceSlot);
        }
        overviewView.add(descriptionSlot);
    }

    /** Name shown in the header (an item's real in-game name can differ from the menu text). */
    public void setDisplayName(String name)
    {
        if (name != null && !name.isEmpty())
        {
            displayName = name;
            heroName.setSafeText(name);
        }
    }

    public void setImage(BufferedImage image)
    {
        heroSlot.setImage(image);
        heroSlot.setLoading(false);
    }

    public void setWikiPageName(String pageName)
    {
        this.wikiPageName = pageName;
        updateNavButtons();
    }

    /** Prices known locally from the client: GE guide price and alchemy values. */
    public void setItemBasics(long price, int highAlch, int lowAlch)
    {
        this.gePrice = price;
        this.highAlch = highAlch;
        this.lowAlch = lowAlch;
        updateHeroMeta();
        rebuildPriceCard();
        rebuildGlance();
    }

    // =====================================================================================
    // Tabs
    // =====================================================================================

    public String getSelectedTab()
    {
        return currentTab;
    }

    /**
     * Selects a tab. If it isn't available yet (stats still loading), it's remembered and
     * opened as soon as it appears - used when going Back to a page you left on that tab.
     */
    public void selectTab(String key)
    {
        if (key == null)
        {
            return;
        }
        if (TAB_SOURCES.equals(currentTab) && !TAB_SOURCES.equals(key))
        {
            sourceBuildGeneration++;
            sourcesNeedBuild = lastItemSources != null && pendingSourceTables > 0;
        }
        if (TAB_STATS.equals(key) && !statsTabVisible)
        {
            pendingTab = key;
            key = TAB_OVERVIEW;
        }
        else
        {
            pendingTab = null;
        }
        currentTab = key;
        tabs.setActive(key);
        if (TAB_SOURCES.equals(key) && sourcesNeedBuild && lastItemSources != null)
        {
            setItemSources(lastItemSources);
        }
        if (searching)
        {
            return;
        }
        JPanel view = TAB_SOURCES.equals(key) ? sourcesView : TAB_STATS.equals(key) ? statsView : overviewView;
        if (TAB_SOURCES.equals(key) && pendingSourceTables > 0)
        {
            view = sourcesBuildingView();
        }
        setBody(view);
    }

    private void refreshTabs()
    {
        tabs.setTabs(statsTabVisible);
        tabs.setBadge(TAB_SOURCES, !sourcesLoading && sourcesCount > 0 ? String.valueOf(sourcesCount) : null);
        tabs.setActive(currentTab);
    }

    /**
     * "Back to top" at the very end of a long page, in the page's own button style. It's part
     * of the page, so it never covers anything, and it only shows when the page is long
     * enough to need it.
     */
    private JComponent topFooter;

    private JComponent topFooter()
    {
        if (topFooter == null)
        {
            JPanel holder = new JPanel(new BorderLayout());
            holder.setOpaque(false);
            holder.setBorder(BorderFactory.createEmptyBorder(PAD, 0, 0, 0));
            holder.add(actionButton("Back to top", null, () -> scroll.getVerticalScrollBar().setValue(0)), BorderLayout.CENTER);
            holder.setVisible(false);
            topFooter = holder;
            scroll.getViewport().addChangeListener(e -> updateTopFooter());
            scroll.getVerticalScrollBar().getModel().addChangeListener(e -> updateTopFooter());
        }
        return topFooter;
    }

    private void updateTopFooter()
    {
        if (topFooter == null)
        {
            return;
        }
        int viewport = scroll.getViewport().getHeight();
        int content = body.getPreferredSize().height - (topFooter.isVisible() ? topFooter.getPreferredSize().height : 0);
        boolean show = viewport > 0 && content > viewport * 2;
        if (show != topFooter.isVisible())
        {
            topFooter.setVisible(show);
            body.revalidate();
        }
    }

    private void setBody(JComponent view)
    {
        // Keep inactive pages mounted so switching tabs does not recursively detach large trees.
        String card = bodyCard(view);
        activeBodyView = view;
        bodyCardLayout.show(bodyViews, card);
        if (topFooter().getParent() != body)
        {
            body.add(topFooter(), BorderLayout.SOUTH);
        }
        body.revalidate();
        body.repaint();
        SwingUtilities.invokeLater(() -> resetScrollAfterLayout(view, false));
    }

    private void resetScrollAfterLayout(JComponent view, boolean secondPass)
    {
        if (activeBodyView != view)
        {
            return;
        }

        scroll.getViewport().setViewPosition(new Point(0, 0));
        scroll.getVerticalScrollBar().setValue(0);
        if (secondPass)
        {
            return;
        }

        SwingUtilities.invokeLater(() -> resetScrollAfterLayout(view, true));
    }

    private void sourceTableBuildComplete(int sourceGen)
    {
        if (sourceGen != sourceBuildGeneration || pendingSourceTables <= 0)
        {
            return;
        }
        pendingSourceTables--;
        if (pendingSourceTables == 0 && currentTab.equals(TAB_SOURCES))
        {
            // Show the expanding source tree only after its preferred height has stabilized.
            setBody(sourcesView);
        }
    }

    private JPanel sourcesBuildingView()
    {
        if (sourcesBuildingView == null)
        {
            sourcesBuildingView = column();
            sourcesBuildingView.add(loadingCard("Preparing sources..."));
        }
        return sourcesBuildingView;
    }

    private String bodyCard(JComponent view)
    {
        String card = bodyCards.get(view);
        if (card == null)
        {
            card = "body-" + ++bodyCardSequence;
            bodyCards.put(view, card);
            bodyViews.add(view, card);
        }
        return card;
    }

    private void resetSourcesViewForLoading()
    {
        JPanel oldView = sourcesView;
        sourcesView = column();
        sourcesView.setOpaque(false);
        sourcesView.add(loadingCard("Finding every source..."));
        bodyCard(sourcesView);

        // Avoid a long recursive removeNotify walk when the previous item had a large drop table.
        List<Container> containers = new ArrayList<>();
        collectContainersBottomUp(oldView, containers);
        clearSourceViewChunk(containers, 0, oldView);
    }

    private void collectContainersBottomUp(Container container, List<Container> containers)
    {
        for (Component child : container.getComponents())
        {
            if (child instanceof Container)
            {
                collectContainersBottomUp((Container) child, containers);
            }
        }
        containers.add(container);
    }

    private void clearSourceViewChunk(List<Container> containers, int index, JPanel oldView)
    {
        int removed = 0;
        while (index < containers.size() && removed < ROW_CHUNK)
        {
            Container container = containers.get(index);
            if (container.getComponentCount() == 0)
            {
                index++;
            }
            else
            {
                container.remove(container.getComponentCount() - 1);
                removed++;
            }
        }

        if (index < containers.size())
        {
            final int nextIndex = index;
            SwingUtilities.invokeLater(() -> clearSourceViewChunk(containers, nextIndex, oldView));
            return;
        }

        removeBodyView(oldView);
        bodyViews.revalidate();
        bodyViews.repaint();
    }

    private void removeBodyView(JComponent view)
    {
        String card = bodyCards.remove(view);
        if (card != null)
        {
            bodyViews.remove(view);
        }
    }

    // =====================================================================================
    // Overview
    // =====================================================================================

    public void setMarket(ItemInfoClient.Market m)
    {
        this.market = m;
        updateHeroMeta();
        rebuildPriceCard();
    }

    private long currentPrice()
    {
        if (gePrice > 0)
        {
            return gePrice;
        }
        if (market != null)
        {
            if (market.instaBuy != null && market.instaSell != null)
            {
                return (market.instaBuy + market.instaSell) / 2;
            }
            if (market.instaBuy != null)
            {
                return market.instaBuy;
            }
            if (market.instaSell != null)
            {
                return market.instaSell;
            }
        }
        return 0;
    }

    private Double changeFor(String range)
    {
        if (market == null)
        {
            return null;
        }
        switch (range)
        {
            case "1D":
                return market.change1D;
            case "1W":
                return market.change1W;
            case "1Y":
                return market.change1Y;
            case "1M":
            default:
                return market.change1M;
        }
    }

    private void rebuildPriceCard()
    {
        priceSlot.removeAll();
        if (kind != Kind.ITEM)
        {
            priceSlot.revalidate();
            return;
        }

        long price = currentPrice();
        boolean hasGraph = market != null && market.prices != null && market.prices.size() >= 2;
        if (price <= 0 && !hasGraph && highAlch <= 0)
        {
            priceSlot.revalidate();
            return;
        }

        JPanel content = column();

        if (price > 0 || hasGraph)
        {
            JPanel priceRow = row(6);
            JLabel coin = new JLabel(coinIcon());
            coin.setVerticalAlignment(SwingConstants.TOP);
            priceRow.add(coin, BorderLayout.WEST);
            priceRow.add(new FitText(formatGp(price) + " gp", compactGp(price) + " gp", bold(), GOLD), BorderLayout.CENTER);
            Double change = showTrends ? changeFor(graphRange) : null;
            if (change != null)
            {
                JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
                right.setOpaque(false);
                right.add(changePill(change));
                priceRow.add(right, BorderLayout.EAST);
            }
            content.add(noStretch(priceRow));

            if (showTrends && hasGraph)
            {
                content.add(vgap(8));
                // Range buttons sit right above the chart they control.
                JPanel rangeRow = row(6);
                rangeRow.add(label("Price history", regular(), TEXT_DIM), BorderLayout.WEST);
                rangeRow.add(new Segmented(GRAPH_RANGES, graphRange, r ->
                {
                    graphRange = r;
                    rebuildPriceCard();
                    if (graphRangeListener != null)
                    {
                        graphRangeListener.run();
                    }
                }), BorderLayout.EAST);
                content.add(noStretch(rangeRow));
                content.add(vgap(4));
                if (chart == null)
                {
                    chart = new PriceChart();
                }
                chart.setData(market.prices, market.timestamps, market.volumes);
                content.add(chart);
            }

            if (showTrends && market != null && hasAnyChange())
            {
                content.add(vgap(8));
                content.add(new ChangeStrip(market));
            }
        }

        // Market facts and alchemy values as compact tiles.
        List<String[]> tiles = new ArrayList<>();
        List<Icon> tileIcons = new ArrayList<>();
        List<Color> tileColors = new ArrayList<>();
        if (market != null && market.instaBuy != null)
        {
            tiles.add(new String[]{"Buy", compactGp(market.instaBuy)});
            tileIcons.add(theme("ge-buy", 18, null));
            tileColors.add(GOLD);
        }
        if (market != null && market.instaSell != null)
        {
            tiles.add(new String[]{"Sell", compactGp(market.instaSell)});
            tileIcons.add(theme("ge-sell", 18, null));
            tileColors.add(GOLD);
        }
        if (market != null && market.buyLimit != null && market.buyLimit > 0)
        {
            tiles.add(new String[]{"Buy limit", formatGp(market.buyLimit)});
            tileIcons.add(tradeableIcon);
            tileColors.add(TEXT);
        }
        if (market != null && market.avgVolume > 0)
        {
            tiles.add(new String[]{"Volume " + volumePeriod(), compactGp(market.avgVolume)});
            tileIcons.add(theme("map-ge", 16, null));
            tileColors.add(TEXT);
        }
        if (highAlch > 0)
        {
            tiles.add(new String[]{"High alch", compactGp(highAlch)});
            tileIcons.add(highAlchIcon);
            tileColors.add(GOLD);
        }
        if (lowAlch > 0)
        {
            tiles.add(new String[]{"Low alch", compactGp(lowAlch)});
            tileIcons.add(lowAlchIcon);
            tileColors.add(GOLD);
        }
        if (!tiles.isEmpty())
        {
            if (content.getComponentCount() > 0)
            {
                content.add(vgap(8));
            }
            JPanel grid = new JPanel(new GridLayout(0, 2, 4, 4));
            grid.setOpaque(false);
            grid.setAlignmentX(Component.LEFT_ALIGNMENT);
            for (int i = 0; i < tiles.size(); i++)
            {
                grid.add(statTile(tiles.get(i)[0], tiles.get(i)[1], tileIcons.get(i), tileColors.get(i), null));
            }
            content.add(noStretch(grid));
        }

        JComponent accessory = null;
        priceSlot.add(foldCard(hasGraph || price > 0 ? "Grand Exchange" : "Value", accessory, content));
        priceSlot.add(vgap(PAD));
        priceSlot.revalidate();
        priceSlot.repaint();
    }

    /** "/ day", "/ hour" or "/ 5 min": the period each chart point (and the volume) covers. */
    private String volumePeriod()
    {
        if (market == null || market.timestamps == null || market.timestamps.size() < 2)
        {
            return "/ day";
        }
        long step = market.timestamps.get(1) - market.timestamps.get(0);
        if (step >= 20 * 3600)
        {
            return "/ day";
        }
        if (step >= 3000)
        {
            return step >= 5 * 3600 ? "/ 6 hr" : "/ hour";
        }
        return "/ 5 min";
    }

    private boolean hasAnyChange()
    {
        return market.change1D != null || market.change1W != null || market.change1M != null || market.change1Y != null;
    }

    private Pill changePill(double pct)
    {
        Color c = pct > 0.05 ? GREEN : pct < -0.05 ? RED : TEXT_DIM;
        String text = String.format(Locale.ROOT, "%+.1f%%", pct);
        return new Pill(text, small(), c, alpha(c, 30))
                .icon(glyph(pct >= 0 ? Glyph.TRIANGLE_UP : Glyph.TRIANGLE_DOWN, 9, c));
    }

    private JComponent statTile(String caption, String value, Icon icon, Color valueColor, String tooltip)
    {
        return statTile(caption, value, null, icon, valueColor, tooltip);
    }

    /**
     * A small sunken tile: icon on the left, centred against the text, then the caption,
     * the value and an optional note under it ("2.4 seconds", "Yours is 95").
     */
    private JComponent statTile(String caption, String value, String note, Icon icon, Color valueColor, String tooltip)
    {
        RoundedPanel tile = new RoundedPanel(new BorderLayout(5, 0), SURFACE_ALT, null, 3).sunken();
        tile.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 4));
        JPanel text = column();
        FitText cap = new FitText(caption, null, small(), TEXT_FAINT);
        FitText val = new FitText(value, compactForm(value), bold(), valueColor);
        text.add(cap);
        text.add(val);
        FitText noteText = null;
        if (note != null && !note.trim().isEmpty())
        {
            noteText = new FitText(note, null, small(), TEXT_DIM);
            text.add(noteText);
        }
        // Every tile reserves the same icon slot, so captions and values line up across tiles.
        JLabel ic = new JLabel(boxed(fitIconOrNull(icon, 18), 18, 20));
        ic.setVerticalAlignment(SwingConstants.CENTER);
        JPanel icHolder = new JPanel(new GridBagLayout());
        icHolder.setOpaque(false);
        icHolder.add(ic);
        tile.add(icHolder, BorderLayout.WEST);
        // Glue above and below keeps the text block centred when the tile is taller than it.
        JPanel middle = column();
        middle.add(Box.createVerticalGlue());
        middle.add(text);
        middle.add(Box.createVerticalGlue());
        tile.add(middle, BorderLayout.CENTER);
        String tip = tooltip != null ? tooltip : caption + ": " + value;
        if (showTooltips)
        {
            tile.setToolTipText(tip);
            cap.setToolTipText(tip);
            val.setToolTipText(tip);
            ic.setToolTipText(tip);
            if (noteText != null)
            {
                noteText.setToolTipText(tip);
            }
        }
        return tile;
    }

    /**
     * Tiles two to a row in an even grid: every tile is the same size and its content is
     * centred, so icons, captions and values line up down both columns.
     */
    private JComponent pairRows(List<JComponent> tiles)
    {
        int even = tiles.size() - tiles.size() % 2;
        JPanel out = column();
        if (even > 0)
        {
            JPanel grid = new JPanel(new GridLayout(0, 2, 4, 4));
            grid.setOpaque(false);
            grid.setAlignmentX(Component.LEFT_ALIGNMENT);
            for (int i = 0; i < even; i++)
            {
                grid.add(tiles.get(i));
            }
            out.add(noStretch(grid));
        }
        if (even < tiles.size())
        {
            // An odd tile out sits centred under the others, at the same width.
            if (even > 0)
            {
                out.add(vgap(4));
            }
            JPanel last = new JPanel(new CenteredHalfLayout(4));
            last.setOpaque(false);
            last.setAlignmentX(Component.LEFT_ALIGNMENT);
            last.add(tiles.get(even));
            out.add(last);
        }
        return out;
    }

    /** Lays out one child at half the width (minus the grid gap), centred. */
    private static final class CenteredHalfLayout implements LayoutManager
    {
        private final int gap;

        CenteredHalfLayout(int gap)
        {
            this.gap = gap;
        }

        private int childWidth(Container parent)
        {
            Insets in = parent.getInsets();
            return Math.max(0, (parent.getWidth() - in.left - in.right - gap) / 2);
        }

        @Override
        public void layoutContainer(Container parent)
        {
            if (parent.getComponentCount() == 0)
            {
                return;
            }
            Component c = parent.getComponent(0);
            Insets in = parent.getInsets();
            int w = childWidth(parent);
            c.setSize(w, Math.max(1, c.getHeight()));
            int h = c.getPreferredSize().height;
            int x = in.left + (parent.getWidth() - in.left - in.right - w) / 2;
            c.setBounds(x, in.top, w, h);
        }

        @Override
        public Dimension preferredLayoutSize(Container parent)
        {
            if (parent.getComponentCount() == 0)
            {
                return new Dimension(0, 0);
            }
            Component c = parent.getComponent(0);
            int w = childWidth(parent);
            if (w > 0)
            {
                c.setSize(w, Math.max(1, c.getHeight()));
            }
            Dimension d = c.getPreferredSize();
            Insets in = parent.getInsets();
            return new Dimension(d.width * 2 + gap + in.left + in.right, d.height + in.top + in.bottom);
        }

        @Override
        public Dimension minimumLayoutSize(Container parent)
        {
            return preferredLayoutSize(parent);
        }

        @Override
        public void addLayoutComponent(String name, Component comp)
        {
        }

        @Override
        public void removeLayoutComponent(Component comp)
        {
        }
    }

    /** A centred caption with centred chips under it: "ATTACKS WITH  [Melee] [Ranged]". */
    private JComponent chipSection(String caption, List<String> items, java.util.function.Function<String, Icon> icons, Color color)
    {
        JPanel out = column();
        out.add(new FitText(caption.toUpperCase(Locale.ROOT), null, small(), TEXT_FAINT).center());
        out.add(vgap(4));
        JPanel row = new JPanel(new WrapLayout(FlowLayout.CENTER, 4, 4));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (String item : items)
        {
            Pill p = new Pill(item, regular(), color, alpha(color, 16));
            Icon ic = icons != null ? fitIconOrNull(icons.apply(item), 14) : null;
            if (ic != null)
            {
                p.icon(ic);
            }
            row.add(p);
        }
        out.add(row);
        return out;
    }

    private static List<String> splitList(String raw)
    {
        List<String> out = new ArrayList<>();
        for (String part : cleanValue(raw).split("\\s*(,|/| and )\\s*"))
        {
            String t = part.trim();
            if (!t.isEmpty())
            {
                out.add(Character.toUpperCase(t.charAt(0)) + t.substring(1));
            }
        }
        return out;
    }

    /**
     * A shorter way to write a value when the full one doesn't fit: "2,147,483,647" ->
     * "2.15B", "120,001 gp" -> "120K gp". Null when the value isn't a number.
     */
    static String compactForm(String value)
    {
        if (value == null)
        {
            return null;
        }
        Matcher d = Pattern.compile("^(-?[0-9][0-9,]*\\.[0-9]+)(\\s*\\D.*)?$").matcher(value.trim());
        if (d.matches())
        {
            try
            {
                double v = Double.parseDouble(d.group(1).replace(",", ""));
                return Math.abs(v) >= 100 ? String.valueOf(Math.round(v)) : String.format(Locale.ROOT, "%.1f", v);
            }
            catch (NumberFormatException e)
            {
                return null;
            }
        }
        Matcher m = Pattern.compile("^(-?[0-9][0-9,]*)(\\s*\\D.*)?$").matcher(value.trim());
        if (!m.matches())
        {
            return null;
        }
        try
        {
            long n = Long.parseLong(m.group(1).replace(",", ""));
            String suffix = m.group(2) != null ? m.group(2) : "";
            String c = Math.abs(n) >= 10_000 ? compactK(n) : String.valueOf(n);
            return c + suffix;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    /** Shortens every number from 10,000 up inside a text: "20,000-50,000" -> "20K-50K". */
    static String compactNumbers(String text)
    {
        Matcher m = Pattern.compile("[0-9][0-9,]*").matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find())
        {
            String num = m.group();
            String rep = num;
            try
            {
                long n = Long.parseLong(num.replace(",", ""));
                if (n >= 10_000)
                {
                    rep = compactK(n);
                }
            }
            catch (NumberFormatException ignored)
            {
                // too big to be a quantity; leave it as written
            }
            m.appendReplacement(out, Matcher.quoteReplacement(rep));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Like compactGp, but shortens from 10K up (tiles are narrow). */
    private static String compactK(long n)
    {
        long abs = Math.abs(n);
        if (abs >= 1_000_000)
        {
            return compactGp(n);
        }
        double k = n / 1000d;
        String t = abs >= 100_000 ? String.format(Locale.ROOT, "%.0f", k) : String.format(Locale.ROOT, "%.1f", k);
        if (t.endsWith(".0"))
        {
            t = t.substring(0, t.length() - 2);
        }
        return t + "K";
    }

    /**
     * Text that is never cut off. With room, it shows the full text; if not, a compact form
     * (for numbers); if even that doesn't fit, it wraps onto more lines. Its height follows
     * the width it is given, so the tile grows instead of clipping.
     */
    static final class FitText extends JComponent
    {
        private final String full;
        private final String compact;
        private Color color;
        private boolean centered;
        private int laidOutWidth = -1;

        FitText center()
        {
            this.centered = true;
            return this;
        }

        FitText(String full, String compact, Font font, Color color)
        {
            this.full = safe(full != null ? full : "", font);
            this.compact = compact != null ? safe(compact, font) : null;
            this.color = color;
            setFont(font);
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        void setColor(Color c)
        {
            this.color = c;
            repaint();
        }

        private List<String> linesFor(int width)
        {
            FontMetrics fm = getFontMetrics(getFont());
            List<String> out = new ArrayList<>();
            if (width <= 0 || fm.stringWidth(full) <= width)
            {
                out.add(full);
                return out;
            }
            if (compact != null && fm.stringWidth(compact) <= width)
            {
                out.add(compact);
                return out;
            }
            StringBuilder line = new StringBuilder();
            for (String word : full.split(" "))
            {
                String candidate = line.length() == 0 ? word : line + " " + word;
                if (fm.stringWidth(candidate) <= width)
                {
                    line = new StringBuilder(candidate);
                    continue;
                }
                if (line.length() > 0)
                {
                    out.add(line.toString());
                    line = new StringBuilder();
                }
                // A single word wider than the box is split across lines, never clipped.
                for (char ch : word.toCharArray())
                {
                    if (line.length() > 0 && fm.stringWidth(line.toString() + ch) > width)
                    {
                        out.add(line.toString());
                        line = new StringBuilder();
                    }
                    line.append(ch);
                }
            }
            if (line.length() > 0)
            {
                out.add(line.toString());
            }
            return out;
        }

        @Override
        public Dimension getPreferredSize()
        {
            FontMetrics fm = getFontMetrics(getFont());
            int w = getWidth();
            String shortest = compact != null ? compact : full;
            int want = Math.min(fm.stringWidth(full), Math.max(fm.stringWidth(shortest), 30));
            int lines = w > 0 ? linesFor(w).size() : 1;
            return new Dimension(want, lines * fm.getHeight());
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
                laidOutWidth = width;
                SwingUtilities.invokeLater(this::revalidate);
            }
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            int y = fm.getAscent();
            for (String line : linesFor(getWidth()))
            {
                int x = centered ? Math.max(0, (getWidth() - fm.stringWidth(line)) / 2) : 0;
                shadowText(g2, line, x, y, color);
                y += fm.getHeight();
            }
            g2.dispose();
        }
    }

    /** Key facts at the top of an NPC page: level, max hit, aggression, slayer. */
    private void rebuildGlance()
    {
        glanceSlot.removeAll();
        boolean monster = npcInfo != null && has(npcInfo.combatLevel) && !"0".equals(npcInfo.combatLevel.trim());
        if (kind == Kind.NPC && monster)
        {
            JComponent glance = buildGlance(npcInfo);
            if (glance != null)
            {
                glanceSlot.add(foldCard("At a glance", null, glance));
                glanceSlot.add(vgap(PAD));
            }
            JComponent slayer = buildSlayer(npcInfo);
            if (slayer != null)
            {
                glanceSlot.add(foldCard("Slayer", null, slayer));
                glanceSlot.add(vgap(PAD));
            }
        }
        glanceSlot.revalidate();
        glanceSlot.repaint();
    }

    private static boolean has(String v)
    {
        return v != null && !v.trim().isEmpty() && !"Unknown".equalsIgnoreCase(v.trim());
    }

    private static boolean yes(String v)
    {
        return v != null && v.trim().toLowerCase(Locale.ROOT).startsWith("yes");
    }

    /** Fight info for a monster: the numbers first, then how it attacks, then the details. */
    private JComponent buildGlance(ItemInfoClient.NpcInfoboxData n)
    {
        List<JComponent> tiles = new ArrayList<>();
        if (has(n.combatLevel) && !"0".equals(n.combatLevel.trim()))
        {
            String lvl = cleanValue(n.combatLevel);
            String note = playerCombatLevel > 0 ? "You: " + playerCombatLevel : null;
            tiles.add(statTile("Combat", lvl, note, combatIcon(18), combatLevelColor(n.combatLevel),
                    "Combat level " + lvl + ", coloured by how it compares to yours"));
        }
        if (has(n.hitpoints))
        {
            String hp = largestNumber(cleanValue(n.hitpoints));
            String shown = hp != null ? formatNumberString(hp) : cleanValue(n.hitpoints);
            tiles.add(statTile("Hitpoints", shown, null, skill("hitpoints"), TEXT, "Hitpoints: " + cleanValue(n.hitpoints)));
        }
        if (has(n.maxHit))
        {
            String hit = cleanValue(n.maxHit);
            String top = largestNumber(hit);
            boolean several = top != null && !hit.replace(",", "").trim().equals(top.replace(",", ""));
            tiles.add(statTile("Max hit", top != null ? top : hit, null, theme("hit-red", 20, maxHitIcon), RED,
                    several ? "Max hit by style: " + hit : "Max hit: " + hit));
        }
        if (has(n.attackSpeed))
        {
            String sp = cleanValue(n.attackSpeed);
            String shown = sp;
            String note = null;
            if (sp.matches("\\d+"))
            {
                int ticks = Integer.parseInt(sp);
                shown = ticks + (ticks == 1 ? " tick" : " ticks");
                note = String.format(Locale.ROOT, "%.1f sec", ticks * 0.6);
            }
            else
            {
                shown = Character.toUpperCase(sp.charAt(0)) + sp.substring(1);
            }
            tiles.add(statTile("Speed", shown, note, theme("hourglass", 18, null), TEXT,
                    "Time between its attacks (1 tick = 0.6 seconds)"));
        }
        if (has(n.aggressive))
        {
            boolean agg = yes(n.aggressive);
            tiles.add(statTile("Aggressive", agg ? "Yes" : "No", agg ? "On sight" : "If attacked",
                    skill("strength"), agg ? RED : GREEN, "Aggressive: " + cleanValue(n.aggressive)));
        }
        if (has(n.poisonous))
        {
            String p = cleanValue(n.poisonous);
            String low = p.toLowerCase(Locale.ROOT);
            String shown;
            String note = null;
            Color c;
            if (low.contains("venom"))
            {
                shown = "Venom";
                c = GREEN;
            }
            else if (low.startsWith("no"))
            {
                shown = "No";
                c = TEXT;
            }
            else
            {
                shown = "Poison";
                c = GREEN;
            }
            tiles.add(statTile("Poison", shown, note, theme(shown.equals("Venom") ? "hit-venom" : "hit-poison", 20, poisonIcon), c, "Poisonous: " + p));
        }
        if (has(n.weaknessType))
        {
            String el = cleanValue(n.weaknessType).toLowerCase(Locale.ROOT);
            String name = Character.toUpperCase(el.charAt(0)) + el.substring(1);
            String pct = has(n.weaknessPercent) ? largestNumber(n.weaknessPercent) : null;
            tiles.add(statTile("Weakness", name, pct != null ? "+" + pct + "% dmg" : null,
                    theme("rune-" + el, 18, skill("magic")), ORANGE, "Weak to " + name + " spells" + (pct != null ? " " + pct + "%" : "")));
        }
        if (has(n.size) && n.size.trim().matches("\\d+"))
        {
            String sz = n.size.trim();
            tiles.add(statTile("Size", sz + "x" + sz, sz.equals("1") ? "1 tile" : (Integer.parseInt(sz) * Integer.parseInt(sz)) + " tiles",
                    theme("map-info", 18, null), TEXT, "Takes up " + sz + "x" + sz + " squares"));
        }

        JPanel out = column();
        if (!tiles.isEmpty())
        {
            out.add(pairRows(tiles));
        }

        // How it attacks, with the game's skill icons.
        if (has(n.attackStyle))
        {
            List<String> styles = splitList(n.attackStyle);
            if (!styles.isEmpty())
            {
                out.add(vgap(10));
                out.add(chipSection("Attacks with", styles, this::styleSkillIcon, TEXT));
            }
        }

        // What it can't be hurt by.
        List<String> immune = new ArrayList<>();
        if ("100".equals(trimOrNull(n.poisonResistance)) || yes(n.poisonResistance))
        {
            immune.add("Poison");
        }
        if ("100".equals(trimOrNull(n.venomResistance)) || yes(n.venomResistance))
        {
            immune.add("Venom");
        }
        else if ("poison".equalsIgnoreCase(trimOrNull(n.venomResistance)) && !immune.contains("Poison"))
        {
            // Venom turns into regular poison on this monster.
            immune.add("Venom (poisons)");
        }
        if (yes(n.immuneCannon))
        {
            immune.add("Cannon");
        }
        if (yes(n.immuneThrall))
        {
            immune.add("Thralls");
        }

        if (!immune.isEmpty())
        {
            out.add(vgap(10));
            out.add(chipSection("Immune to", immune, null, ORANGE));
        }
        if (has(n.attributes))
        {
            out.add(vgap(10));
            out.add(chipSection("Type", splitList(n.attributes), null, TEXT));
        }
        return out.getComponentCount() > 0 ? out : null;
    }

    /** Slayer level, experience, task category and who assigns it. */
    private JComponent buildSlayer(ItemInfoClient.NpcInfoboxData n)
    {
        boolean level = has(n.slayerLevel) && n.slayerLevel.matches(".*\\d.*");
        boolean xp = has(n.slayerXp) && n.slayerXp.matches(".*\\d.*");
        if (!level && !xp && !has(n.slayerCategory) && !has(n.assignedBy))
        {
            return null;
        }
        List<JComponent> tiles = new ArrayList<>();
        String lvl = level ? largestNumber(cleanValue(n.slayerLevel)) : null;
        tiles.add(statTile("Level", lvl != null ? lvl : "None", lvl != null ? null : "Any level",
                skill("slayer"), TEXT, "Slayer level needed: " + (lvl != null ? lvl : "none")));
        if (xp)
        {
            String x = cleanValue(n.slayerXp);
            String num = x.replaceAll("[^0-9.,].*$", "").trim();
            tiles.add(statTile("Slayer XP", num.isEmpty() ? x : formatNumberString(num), "Per kill",
                    theme("slayer", 18, skill("slayer")), GOLD, "Slayer experience per kill: " + x));
        }
        JPanel out = column();
        out.add(pairRows(tiles));
        if (has(n.slayerCategory))
        {
            out.add(vgap(10));
            out.add(chipSection("Task", splitList(n.slayerCategory), null, TEXT));
        }
        if (has(n.assignedBy))
        {
            out.add(vgap(10));
            out.add(chipSection("Given by", splitList(n.assignedBy), null, TEXT));
        }
        return out;
    }

    private static String trimOrNull(String v)
    {
        return v == null ? null : v.trim();
    }

    /** The skill icon for an attack type: Attack for melee, then Ranged and Magic. */
    private Icon styleSkillIcon(String style)
    {
        String s = style.toLowerCase(Locale.ROOT);
        if (s.contains("mag"))
        {
            return skill("magic");
        }
        if (s.contains("rang"))
        {
            return skill("ranged");
        }
        if (s.contains("melee") || s.contains("stab") || s.contains("slash") || s.contains("crush"))
        {
            return skill("attack");
        }
        if (s.contains("dragonfire") || s.contains("fire"))
        {
            return theme("rune-fire", 14, null);
        }
        return theme("map-info", 14, null);
    }

    /** The crossed swords from the game's combat tab. */
    private Icon combatIcon(int size)
    {
        return theme("combat", size, skill("attack"));
    }

    public void setItemProperties(ItemInfoClient.InfoboxData info)
    {
        this.itemInfo = info;
        if (lastItemSources != null && totalSources(lastItemSources) == 0)
        {
            // The "no sources" explanation can say more once we know it's a quest item.
            setItemSources(lastItemSources);
        }
        updateHeroMeta();
        rebuildPriceCard();

        CompactProperties props = new CompactProperties();
        if (info != null)
        {
            props.flag("Members", info.members, membersIcon(info.members));
            props.flag("Tradeable", info.tradeable, tradeableIcon);
            props.flag("Equipable", info.equipable, theme("equipable", 16, equipableIcon));
            props.flag("Stackable", info.stackable, theme("stackable", 16, null));
            props.flag("Noteable", info.noteable, theme("noteable", 16, noteIcon));
            props.flag("Quest item", info.questItem, theme("map-quest", 16, theme("quest", 16, questIcon)));
            if (info.value != null && !"Unknown".equalsIgnoreCase(info.value.trim()))
            {
                props.fact("Shop value", formatNumberString(info.value), theme("map-shop", 16, theme("coins", 16, coinIcon)), GOLD);
            }
            if (info.weight != null && !"Unknown".equalsIgnoreCase(info.weight.trim()))
            {
                props.fact("Weight", cleanValue(info.weight) + " kg", theme("weight", 16, null), TEXT);
            }
            props.line("Released", info.released);
            props.line("Options", info.options);
        }
        setProperties(props.build());
    }

    public void setNpcProperties(ItemInfoClient.NpcInfoboxData data)
    {
        this.npcInfo = data;
        updateHeroMeta();
        rebuildGlance();

        CompactProperties props = new CompactProperties();
        if (data != null)
        {
            props.flag("Members", data.members, membersIcon(data.members));
            questFact(props, data.quest);
            props.line("Race", data.race);
            boolean monster = data.combatLevel != null && !data.combatLevel.trim().isEmpty() && !"0".equals(data.combatLevel.trim());
            if (!monster)
            {
                props.line("Attack style", data.attackStyle);
            }
            props.line("Released", data.released);
        }
        setProperties(props.build());
    }

    public void setObjectProperties(ItemInfoClient.ObjectInfoboxData data)
    {
        this.objectInfo = data;
        updateHeroMeta();

        CompactProperties props = new CompactProperties();
        if (data != null)
        {
            props.flag("Members", data.members, membersIcon(data.members));
            questFact(props, data.quest);
            props.line("Options", data.options);
            props.line("Released", data.released);
        }
        setProperties(props.build());
    }

    private void setProperties(JComponent list)
    {
        propertiesSlot.removeAll();
        if (list != null)
        {
            propertiesSlot.add(foldCard("Properties", null, list));
            propertiesSlot.add(vgap(PAD));
        }
        propertiesSlot.revalidate();
        propertiesSlot.repaint();
    }

    public void setDescription(String text)
    {
        if (text != null && text.trim().equalsIgnoreCase("No description found."))
        {
            text = null;
        }
        this.description = text;
        this.descriptionExpanded = false;
        rebuildDescription();
    }

    private void rebuildDescription()
    {
        descriptionSlot.removeAll();
        String text = description != null ? description.trim() : "";
        if (!text.isEmpty())
        {
            final int limit = 320;
            boolean longText = text.length() > limit;
            String shown = text;
            if (longText && !descriptionExpanded)
            {
                int cut = text.lastIndexOf(". ", limit);
                shown = (cut > 120 ? text.substring(0, cut + 1) : text.substring(0, limit).trim() + "...");
            }

            JPanel content = column();
            WrapText area = new WrapText(shown, regular(), INK);
            if (!dark)
            {
                area.noShadow();
            }
            content.add(area);

            if (longText)
            {
                content.add(vgap(6));
                JLabel more = new JLabel(descriptionExpanded ? "Show less" : "Read more");
                more.setFont(small());
                more.setForeground(INK_HEAD);
                more.setIcon(glyph(descriptionExpanded ? Glyph.TRIANGLE_UP : Glyph.TRIANGLE_DOWN, 10, INK_HEAD));
                more.setHorizontalTextPosition(SwingConstants.LEFT);
                more.setIconTextGap(4);
                more.setAlignmentX(Component.LEFT_ALIGNMENT);
                interactive(more, () -> more.setForeground(INK), () -> more.setForeground(INK_HEAD), () ->
                {
                    descriptionExpanded = !descriptionExpanded;
                    rebuildDescription();
                });
                content.add(more);
            }
            descriptionSlot.add(new Parchment(content));
        }
        descriptionSlot.revalidate();
        descriptionSlot.repaint();
    }


    /** The description, written on a scroll like the quest journal. */
    private static final class Parchment extends JPanel
    {
        Parchment(JComponent content)
        {
            super(new BorderLayout(0, 6));
            setOpaque(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(BorderFactory.createEmptyBorder(16, 14, 16, 14));
            JLabel title = dark ? label("Description", bold(), ORANGE) : new JLabel("Description");
            title.setFont(bold());
            title.setForeground(INK_HEAD);
            final String key = "card-Description";
            boolean startClosed = Boolean.TRUE.equals(collapsed.get(key));
            content.setVisible(!startClosed);
            JLabel chevron = new JLabel(glyph(startClosed ? Glyph.CHEVRON_RIGHT : Glyph.CHEVRON_DOWN, 13, INK_HEAD));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.add(title, BorderLayout.WEST);
            head.add(chevron, BorderLayout.EAST);
            add(head, BorderLayout.NORTH);
            add(content, BorderLayout.CENTER);
            interactive(head, null, null, () ->
            {
                boolean nowClosed = content.isVisible();
                content.setVisible(!nowClosed);
                collapsed.put(key, nowClosed);
                chevron.setIcon(glyph(nowClosed ? Glyph.CHEVRON_RIGHT : Glyph.CHEVRON_DOWN, 13, INK_HEAD));
                revalidate();
                repaint();
            });
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            int w = getWidth();
            int h = getHeight();
            if (dark)
            {
                // Dark mode: a plain riveted panel instead of the paper scroll.
                g2.translate(0, 4);
                paintStone(g2, w, h - 8, SURFACE, false, true);
                g2.dispose();
                return;
            }
            // Paper body with a darker, aged edge.
            g2.setPaint(stone(PAPER));
            g2.fillRect(4, 6, w - 8, h - 12);
            g2.setColor(new Color(120, 84, 40, 60));
            g2.drawRect(5, 7, w - 11, h - 15);
            g2.setColor(new Color(120, 84, 40, 30));
            g2.drawRect(6, 8, w - 13, h - 17);
            g2.setColor(new Color(70, 46, 20));
            g2.drawRect(4, 6, w - 9, h - 13);
            // Rolled ends top and bottom.
            paintRoll(g2, 0, 0, w);
            paintRoll(g2, 0, h - 9, w);
            g2.dispose();
        }

        private void paintRoll(Graphics2D g2, int x, int y, int w)
        {
            g2.setPaint(new GradientPaint(0, y, new Color(236, 218, 176), 0, y + 9, new Color(150, 116, 66)));
            g2.fillRoundRect(x, y, w, 9, 8, 8);
            g2.setColor(new Color(70, 46, 20));
            g2.drawRoundRect(x, y, w - 1, 8, 8, 8);
        }
    }

    /**
     * Properties in a tight layout: yes/no facts as a two-column grid of small tiles (the
     * "no" ones dimmed), number facts as side-by-side tiles, and text facts as short lines.
     */
    private final class CompactProperties
    {
        private final List<JComponent> flags = new ArrayList<>();
        private final List<JComponent> facts = new ArrayList<>();
        private final List<String[]> lines = new ArrayList<>();

        void flag(String name, String value, Icon icon)
        {
            if (value == null || value.trim().isEmpty() || "Unknown".equalsIgnoreCase(value.trim()))
            {
                return;
            }
            String v = cleanValue(value);
            boolean no = "No".equalsIgnoreCase(v);
            RoundedPanel cell = new RoundedPanel(new BorderLayout(4, 0), SURFACE_ALT, null, 3).sunken();
            cell.setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 5));
            Icon ic = fitIconOrNull(icon, 14);
            JLabel iconLabel = new JLabel(boxed(no ? faded(ic) : ic, 15, 14));
            iconLabel.setVerticalAlignment(SwingConstants.TOP);
            JPanel inner = new JPanel(new BorderLayout(4, 0));
            inner.setOpaque(false);
            inner.add(iconLabel, BorderLayout.WEST);
            FitText l = new FitText(name, null, small(), no ? TEXT_FAINT : TEXT);
            inner.add(l, BorderLayout.CENTER);
            cell.add(inner, BorderLayout.CENTER);
            Icon mark = fitIconOrNull(no ? noIcon : yesIcon, 11);
            JLabel m = new JLabel(mark != null ? mark : glyph(no ? Glyph.CROSS : Glyph.CHECK, 10, no ? RED : GREEN));
            m.setVerticalAlignment(SwingConstants.TOP);
            cell.add(m, BorderLayout.EAST);
            if (showTooltips)
            {
                String tip = name + ": " + v;
                cell.setToolTipText(tip);
                l.setToolTipText(tip);
                m.setToolTipText(tip);
                iconLabel.setToolTipText(tip);
            }
            flags.add(cell);
        }

        void fact(String name, String value, Icon icon, Color color)
        {
            String tip = "Shop value".equals(name)
                    ? "Shop value: " + value + " gp. Shop prices and alch values are based on this."
                    : null;
            facts.add(statTile(name, value, icon, color, tip));
        }

        void line(String name, String value)
        {
            if (value == null || value.trim().isEmpty() || "Unknown".equalsIgnoreCase(value.trim()))
            {
                return;
            }
            lines.add(new String[]{name, cleanValue(value)});
        }

        JComponent build()
        {
            if (flags.isEmpty() && facts.isEmpty() && lines.isEmpty())
            {
                return null;
            }
            JPanel out = column();
            if (!flags.isEmpty())
            {
                out.add(pairRows(flags));
            }
            if (!facts.isEmpty())
            {
                if (out.getComponentCount() > 0)
                {
                    out.add(vgap(4));
                }
                out.add(pairRows(facts));
            }
            int keyWidth = 0;
            for (String[] ln : lines)
            {
                keyWidth = Math.max(keyWidth, label(ln[0], small(), TEXT_FAINT).getPreferredSize().width);
            }
            for (String[] ln : lines)
            {
                out.add(vgap(out.getComponentCount() > 0 ? 5 : 0));
                JPanel r = row(8);
                JLabel k = label(ln[0], small(), TEXT_DIM);
                k.setVerticalAlignment(SwingConstants.TOP);
                k.setPreferredSize(new Dimension(keyWidth, k.getPreferredSize().height));
                r.add(k, BorderLayout.WEST);
                r.add(new WrapText(ln[1], regular(), TEXT_DIM).widthHint(130), BorderLayout.CENTER);
                out.add(r);
            }
            return out;
        }
    }

    /** The quest field is either Yes/No (a tile) or the quest's name (a line). */
    private void questFact(CompactProperties props, String quest)
    {
        if (quest == null)
        {
            return;
        }
        if (isYesNo(quest))
        {
            props.flag("Quest", quest, theme("map-quest", 16, theme("quest", 16, questIcon)));
        }
        else
        {
            props.line("Quest", quest);
        }
    }

    /** A dimmed copy of an icon, for facts that are "No". */
    private static Icon faded(Icon icon)
    {
        if (icon == null)
        {
            return null;
        }
        return new Icon()
        {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y)
            {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f));
                icon.paintIcon(c, g2, x, y);
                g2.dispose();
            }

            @Override
            public int getIconWidth()
            {
                return icon.getIconWidth();
            }

            @Override
            public int getIconHeight()
            {
                return icon.getIconHeight();
            }
        };
    }

    // =====================================================================================
    // Sources
    // =====================================================================================

    public void setSourcesLoading()
    {
        sourcesLoading = true;
        sourcesCount = -1;
        sourcesView.removeAll();
        sourcesView.add(loadingCard("Finding every source..."));
        refreshTabs();
        sourcesView.revalidate();
        sourcesView.repaint();
    }

    /** Some items (coins) have far too many sources to list; link out instead. */
    public void setSourcesTooMany(String message, String url)
    {
        sourcesLoading = false;
        sourcesCount = -1;
        sourcesView.removeAll();
        JPanel content = column();
        content.add(new WrapText(message, regular(), TEXT_DIM));
        content.add(vgap(8));
        content.add(linkButton("All sources on the wiki", url));
        sourcesView.add(card("Sources", null, content));
        refreshTabs();
        sourcesView.revalidate();
        sourcesView.repaint();
    }

    /** The wiki couldn't be reached; offer a retry instead of claiming there are no sources. */
    public void setSourcesFailed()
    {
        sourcesLoading = false;
        sourcesCount = -1;
        sourcesView.removeAll();
        JPanel content = column();
        content.add(noticeRow(Glyph.CROSS, RED, "Couldn't reach the wiki"));
        content.add(vgap(6));
        content.add(new WrapText("The wiki didn't answer in time, so this list may be incomplete. "
                + "Your connection may have dropped, or the wiki is busy.", regular(), TEXT_DIM));
        content.add(vgap(10));
        content.add(actionButton("Try again", Glyph.BACK, () ->
        {
            if (retryListener != null)
            {
                retryListener.run();
            }
        }));
        sourcesView.add(card("Sources", null, content));
        refreshTabs();
        sourcesView.revalidate();
        sourcesView.repaint();
    }

    private static int totalSources(ItemInfoClient.ItemSourcesData d)
    {
        return (d.contents != null ? d.contents.size() : 0) + (d.drops != null ? d.drops.size() : 0)
                + (d.shops != null ? d.shops.size() : 0) + (d.recipes != null ? d.recipes.size() : 0);
    }

    /** All the ways to get an item. */
    public void setItemSources(ItemInfoClient.ItemSourcesData data)
    {
        sourcesLoading = false;
        lastItemSources = data;

        List<ItemInfoClient.DropSource> contents = data != null && data.contents != null ? data.contents : new ArrayList<>();
        List<ItemInfoClient.RecipeData> recipes = usableRecipes(data != null ? data.recipes : null);
        List<ItemInfoClient.DropSource> drops = data != null && data.drops != null ? data.drops : new ArrayList<>();
        List<ItemInfoClient.ShopSource> shops = data != null && data.shops != null ? data.shops : new ArrayList<>();

        sourcesCount = contents.size() + recipes.size() + drops.size() + shops.size();

        if (!TAB_SOURCES.equals(currentTab))
        {
            sourceBuildGeneration++;
            sourcesNeedBuild = true;
            refreshTabs();
            return;
        }

        sourcesNeedBuild = false;
        sourcesView.removeAll();
        final int gen = pageGeneration;
        final int sourceGen = ++sourceBuildGeneration;
        pendingSourceTables = 0;

        Map<String, JComponent> sections = new LinkedHashMap<>();
        if (!contents.isEmpty())
        {
            sections.put("Contents", section("contents", "Contents", contents.size(),
                    new DropTable(contents, true, false, gen, sourceGen).build(), theme("casket", 18, null)));
        }
        if (!recipes.isEmpty())
        {
            sections.put("Creation", section("creation", "Creation", recipes.size(), buildCreation(recipes),
                    theme("map-anvil", 16, theme("hammer", 18, null))));
        }
        List<ItemInfoClient.DropSource> killed = new ArrayList<>();
        List<ItemInfoClient.DropSource> pickpocketed = new ArrayList<>();
        for (ItemInfoClient.DropSource d : drops)
        {
            (PICKPOCKET.equals(lootMethod(d.dropType)) ? pickpocketed : killed).add(d);
        }
        if (!killed.isEmpty())
        {
            sections.put("Dropped by", section("droppedby", "Dropped by", killed.size(),
                    new DropTable(killed, false, true, gen, sourceGen).build(), combatIcon(16)));
        }
        if (!pickpocketed.isEmpty())
        {
            sections.put("Pickpocket", section("pickpocket", "Pickpocketed from", pickpocketed.size(),
                    new DropTable(pickpocketed, false, true, gen, sourceGen).build(), skill("thieving")));
        }
        if (!shops.isEmpty())
        {
            sections.put("Shops", section("shops", "Shops", shops.size(), buildShops(shops), theme("map-shop", 16, theme("coins", 18, null))));
        }

        if (sections.isEmpty())
        {
            sourcesView.add(noItemSourcesCard());
        }
        else
        {
            addSections(sections);

            // Say plainly which kinds of source were checked and came up empty, so a missing
            // section reads as "none exist", not "didn't load".
            List<String> none = new ArrayList<>();
            if (drops.isEmpty())
            {
                none.add("no monster or chest drops");
            }
            if (recipes.isEmpty())
            {
                none.add("can't be made");
            }
            if (shops.isEmpty())
            {
                none.add("not sold in shops");
            }
            if (!none.isEmpty())
            {
                sourcesView.add(vgap(PAD));
                JPanel note = column();
                note.add(noticeRow(Glyph.INFO, TEXT_DIM, "Also checked"));
                note.add(vgap(3));
                note.add(new WrapText(capitalize(String.join(", ", none)) + ". Ground spawns and quest or "
                        + "minigame rewards are listed on the wiki page.", regular(), TEXT_DIM));
                if (wikiPageName != null)
                {
                    note.add(vgap(6));
                    note.add(linkButton("Full item page on the wiki", wikiUrl(wikiPageName)));
                }
                RoundedPanel box = new RoundedPanel(new BorderLayout(), SURFACE_ALT, null, 3).sunken();
                box.setBorder(BorderFactory.createEmptyBorder(8, 9, 9, 9));
                box.add(note, BorderLayout.CENTER);
                sourcesView.add(box);
            }
        }

        refreshTabs();
        sourcesView.revalidate();
        sourcesView.repaint();
        if (pendingSourceTables > 0 && currentTab.equals(TAB_SOURCES))
        {
            setBody(sourcesBuildingView());
        }
    }

    /**
     * No drops, shops or recipes: explain why that can happen (quest items, spawns, rewards)
     * and point to where the answer is, instead of a bare "nothing found".
     */
    private JComponent noItemSourcesCard()
    {
        JPanel content = column();
        String quest = itemInfo != null ? itemInfo.questItem : null;
        boolean questItem = quest != null && !quest.trim().isEmpty()
                && !"No".equalsIgnoreCase(quest.trim()) && !"Unknown".equalsIgnoreCase(quest.trim());

        if (questItem)
        {
            String questName = "Yes".equalsIgnoreCase(quest.trim()) ? null : quest.trim();
            content.add(noticeRow(Glyph.INFO, ORANGE, "Quest item"));
            content.add(vgap(6));
            content.add(new WrapText(questName != null
                    ? "You get this during " + questName + ". It isn't dropped, sold or made anywhere."
                    : "You get this during a quest. It isn't dropped, sold or made anywhere.", regular(), TEXT));
            if (questName != null)
            {
                content.add(vgap(10));
                content.add(linkButton("Open the quest guide", wikiUrl(questName)));
            }
        }
        else
        {
            content.add(noticeRow(Glyph.INFO, ORANGE, "No drop, shop or recipe"));
            content.add(vgap(6));
            content.add(new WrapText("Nothing drops this, no shop sells it, and it can't be made with a skill.",
                    regular(), TEXT));
            content.add(vgap(8));
            content.add(caption("It usually comes from"));
            content.add(vgap(3));
            String[] ways = {"A quest or achievement diary reward", "A minigame or activity reward shop",
                    "Spawning on the ground somewhere", "Talking to an NPC or searching scenery"};
            for (String w : ways)
            {
                JPanel r = row(3);
                JLabel bullet = new JLabel(glyph(Glyph.CHEVRON_RIGHT, 10, BRONZE));
                bullet.setVerticalAlignment(SwingConstants.TOP);
                r.add(bullet, BorderLayout.WEST);
                r.add(new WrapText(w, regular(), TEXT_DIM), BorderLayout.CENTER);
                content.add(r);
                content.add(vgap(2));
            }
        }
        if (wikiPageName != null)
        {
            content.add(vgap(10));
            content.add(linkButton("How to get it (wiki)", wikiUrl(wikiPageName)));
        }
        return card("Sources", null, content);
    }

    private JComponent noticeRow(Glyph glyph, Color color, String text)
    {
        Icon icon = glyph == Glyph.CROSS ? fitIconOrNull(noIcon, 15)
                : glyph == Glyph.SEARCH ? theme("ge-search", 16, null)
                : theme("map-info", 16, null);
        JPanel r = row(6);
        JLabel ic = new JLabel(icon);
        ic.setVerticalAlignment(SwingConstants.TOP);
        r.add(ic, BorderLayout.WEST);
        r.add(new WrapText(text, bold(), color), BorderLayout.CENTER);
        return r;
    }

    private JComponent actionButton(String text, Glyph glyph, Runnable onClick)
    {
        RoundedPanel b = new RoundedPanel(new BorderLayout(), SURFACE, BORDER, RADIUS).stone(false);
        b.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        FitText l = new FitText(text, null, bold(), ORANGE).center();
        b.add(l, BorderLayout.CENTER);
        interactive(b, () ->
        {
            b.setFill(SURFACE_HOVER);
            l.setColor(LINK_HOVER);
        }, () ->
        {
            b.setFill(SURFACE);
            l.setColor(ORANGE);
        }, onClick);
        return noStretch(b);
    }

    public void setRetryListener(Runnable listener)
    {
        this.retryListener = listener;
    }

    /** An NPC's or object's drop table. */
    public void setDropTable(List<ItemInfoClient.DropSource> drops, String title)
    {
        sourcesLoading = false;
        sourcesView.removeAll();
        List<ItemInfoClient.DropSource> list = drops != null ? drops : new ArrayList<>();
        sourcesCount = list.size();

        if (list.isEmpty())
        {
            JPanel content = column();
            if (kind == Kind.OBJECT)
            {
                content.add(noticeRow(Glyph.INFO, ORANGE, "Nothing to loot"));
                content.add(vgap(6));
                content.add(new WrapText("You don't get any items from this object. If it's a chest, rock or "
                        + "stall with a reward, the wiki page has the details.", regular(), TEXT));
            }
            else
            {
                boolean monster = npcInfo != null && npcInfo.combatLevel != null
                        && !npcInfo.combatLevel.trim().isEmpty() && !"0".equals(npcInfo.combatLevel.trim());
                content.add(noticeRow(Glyph.INFO, ORANGE, monster ? "No drops" : "Doesn't drop anything"));
                content.add(vgap(6));
                content.add(new WrapText(monster
                        ? "This monster has no drop table on the wiki. Some monsters drop nothing, and some "
                        + "only give rewards through a minigame or chest."
                        : "This NPC can't be killed for loot. If they run a shop or hand out rewards, "
                        + "the wiki page lists them.", regular(), TEXT));
            }
            if (wikiPageName != null)
            {
                content.add(vgap(10));
                content.add(linkButton("Open the wiki page", wikiUrl(wikiPageName)));
            }
            sourcesView.add(card(title, null, content));
        }
        else
        {
            // Monsters with several versions (Wilderness, superior, phases...) get a tab each.
            java.util.LinkedHashSet<String> variants = new java.util.LinkedHashSet<>();
            for (ItemInfoClient.DropSource d : list)
            {
                if (d.variant != null)
                {
                    variants.add(d.variant);
                }
            }
            if (variants.size() > 1)
            {
                JPanel holder = column();
                JPanel tabsRow = chips(4, 4);
                List<String> names = new ArrayList<>(variants);
                final String[] current = {names.get(0)};
                List<Pill> pills = new ArrayList<>();
                Runnable[] show = new Runnable[1];
                for (String v : names)
                {
                    Pill p = new Pill(v, small(), TEXT_DIM, SURFACE);
                    pills.add(p);
                    interactive(p, null, null, () ->
                    {
                        current[0] = v;
                        show[0].run();
                    });
                    tabsRow.add(p);
                }
                show[0] = () ->
                {
                    for (int i = 0; i < names.size(); i++)
                    {
                        boolean on = names.get(i).equals(current[0]);
                        pills.get(i).set(names.get(i), on ? ORANGE : TEXT_DIM, on ? TAB_ACTIVE : SURFACE);
                    }
                    List<ItemInfoClient.DropSource> filtered = new ArrayList<>();
                    for (ItemInfoClient.DropSource d : list)
                    {
                        if (d.variant == null || d.variant.equals(current[0]))
                        {
                            filtered.add(d);
                        }
                    }
                    averageRefreshers.clear();
                    holder.removeAll();
                    addDropSections(holder, filtered, title);
                    sourcesCount = filtered.size();
                    refreshTabs();
                    holder.revalidate();
                    holder.repaint();
                };
                JPanel caption = column();
                caption.add(caption("Version"));
                caption.add(vgap(3));
                caption.add(tabsRow);
                sourcesView.add(caption);
                sourcesView.add(vgap(PAD));
                sourcesView.add(holder);
                show[0].run();
            }
            else
            {
                JPanel holder = column();
                addDropSections(holder, list, title);
                sourcesView.add(holder);
            }
        }

        refreshTabs();
        sourcesView.revalidate();
        sourcesView.repaint();
    }

    /** The monster's own drops, then shared tables (rare/gem drop table) in their own section. */
    private void addDropSections(JPanel target, List<ItemInfoClient.DropSource> list, String title)
    {
        // Loot is split by how you get it: killing it, pickpocketing it, or something else.
        Map<String, List<ItemInfoClient.DropSource>> byMethod = new LinkedHashMap<>();
        List<ItemInfoClient.DropSource> shared = new ArrayList<>();
        for (ItemInfoClient.DropSource d : list)
        {
            if (d.rareTable)
            {
                shared.add(d);
            }
            else
            {
                byMethod.computeIfAbsent(lootMethod(d.dropType), k -> new ArrayList<>()).add(d);
            }
        }
        if (byMethod.isEmpty())
        {
            byMethod.put(KILL, shared);
            shared = new ArrayList<>();
        }
        boolean first = true;
        for (Map.Entry<String, List<ItemInfoClient.DropSource>> e : byMethod.entrySet())
        {
            String method = e.getKey();
            String sectionTitle;
            String average;
            Icon icon;
            if (PICKPOCKET.equals(method))
            {
                sectionTitle = "Pickpocket";
                average = "Average per pickpocket";
                icon = skill("thieving");
            }
            else if (KILL.equals(method))
            {
                sectionTitle = title;
                average = null;
                icon = kind == Kind.OBJECT ? theme("casket", 18, null) : theme("bones", 18, null);
            }
            else
            {
                sectionTitle = capitalize(method);
                Icon sk = skill(method.toLowerCase(Locale.ROOT));
                if (method.contains("reward"))
                {
                    sectionTitle = "Rewards";
                    average = "Average per reward";
                }
                else if (sk != null)
                {
                    // Skilling loot (fishing, mining...): one action at a time.
                    average = "Average per action";
                }
                else
                {
                    average = "Average each time";
                }
                icon = sk != null ? sk : theme("casket", 18, null);
            }
            if (!first)
            {
                target.add(vgap(PAD));
            }
            first = false;
            target.add(section("table-" + method, sectionTitle, e.getValue().size(),
                    new DropTable(e.getValue(), true, false, pageGeneration).caption(average).build(), icon));
        }
        if (!shared.isEmpty())
        {
            target.add(vgap(PAD));
            target.add(section("shared-tables", "Rare & gem drop table", shared.size(),
                    new DropTable(shared, true, false, pageGeneration).build(), theme("map-gem", 16, theme("gem", 18, null))));
        }
    }

    private static final String KILL = "kill";
    private static final String PICKPOCKET = "pickpocket";

    /** Groups the wiki's "Drop type" into kill, pickpocket or another named way. */
    static String lootMethod(String dropType)
    {
        if (dropType == null || dropType.trim().isEmpty())
        {
            return KILL;
        }
        String t = dropType.trim().toLowerCase(Locale.ROOT);
        if (t.contains("pickpocket") || t.contains("thiev"))
        {
            return PICKPOCKET;
        }
        if (t.contains("combat") || t.contains("kill") || t.contains("drop"))
        {
            return KILL;
        }
        return t;
    }

    private void addSections(Map<String, JComponent> sections)
    {
        if (sections.size() > 1)
        {
            // Jump links at the top: one tap to any section, with its count.
            JPanel jump = chips(4, 4);
            for (Map.Entry<String, JComponent> e : sections.entrySet())
            {
                final JComponent target = e.getValue();
                final String text = e.getKey();
                final Pill p = new Pill(text, small(), ORANGE, SURFACE);
                interactive(p, () -> p.set(text, LINK_HOVER, SURFACE_HOVER),
                        () -> p.set(text, ORANGE, SURFACE),
                        () -> SwingUtilities.invokeLater(() ->
                        {
                            Rectangle r = SwingUtilities.convertRectangle(target.getParent(), target.getBounds(), body);
                            scroll.getVerticalScrollBar().setValue(Math.max(0, r.y - PAD));
                        }));
                jump.add(p);
            }
            sourcesView.add(jump);
            sourcesView.add(vgap(PAD));
        }
        boolean first = true;
        for (JComponent s : sections.values())
        {
            if (!first)
            {
                sourcesView.add(vgap(PAD));
            }
            sourcesView.add(s);
            first = false;
        }
    }

    /** A titled, collapsible section card with a count badge. */
    private JComponent section(String key, String title, int count, JComponent content)
    {
        return section(key, title, count, content, null);
    }

    private JComponent section(String key, String title, int count, JComponent content, Icon icon)
    {
        RoundedPanel cardPanel = new RoundedPanel(new BorderLayout(), SURFACE, BORDER, RADIUS).stone(true);
        cardPanel.setBorder(BorderFactory.createEmptyBorder(0, 0, 6, 0));
        cardPanel.putClientProperty("count", count);

        JPanel head = row(6);
        head.setBorder(BorderFactory.createCompoundBorder(
                new DoubleRule(),
                BorderFactory.createEmptyBorder(8, 11, 8, 9)));
        WrapText titleLabel = new WrapText(title, bold(), ORANGE).widthHint(120);
        if (icon != null)
        {
            JLabel ic = new JLabel(icon);
            ic.setVerticalAlignment(SwingConstants.TOP);
            head.add(ic, BorderLayout.WEST);
        }
        JPanel mid = new JPanel(new BorderLayout(6, 0));
        mid.setOpaque(false);
        mid.add(titleLabel, BorderLayout.CENTER);
        head.add(mid, BorderLayout.CENTER);

        boolean isCollapsed = Boolean.TRUE.equals(collapsed.get(key));
        JLabel chevron = new JLabel(glyph(isCollapsed ? Glyph.CHEVRON_RIGHT : Glyph.CHEVRON_DOWN, 14, TEXT_DIM));
        head.add(chevron, BorderLayout.EAST);

        JPanel bodyWrap = new JPanel(new BorderLayout());
        bodyWrap.setOpaque(false);
        bodyWrap.setBorder(BorderFactory.createEmptyBorder(6, 6, 2, 6));
        bodyWrap.add(content, BorderLayout.CENTER);
        bodyWrap.setVisible(!isCollapsed);
        if (isCollapsed)
        {
            head.setBorder(BorderFactory.createEmptyBorder(8, 11, 8, 9));
        }

        interactive(head, () -> titleLabel.setForeground(LINK_HOVER), () -> titleLabel.setForeground(ORANGE), () ->
        {
            boolean nowCollapsed = bodyWrap.isVisible();
            bodyWrap.setVisible(!nowCollapsed);
            head.setBorder(nowCollapsed ? BorderFactory.createEmptyBorder(8, 11, 8, 9)
                    : BorderFactory.createCompoundBorder(new DoubleRule(), BorderFactory.createEmptyBorder(8, 11, 8, 9)));
            collapsed.put(key, nowCollapsed);
            chevron.setIcon(glyph(nowCollapsed ? Glyph.CHEVRON_RIGHT : Glyph.CHEVRON_DOWN, 14, TEXT_DIM));
            cardPanel.revalidate();
            cardPanel.repaint();
        });

        cardPanel.add(head, BorderLayout.NORTH);
        cardPanel.add(bodyWrap, BorderLayout.CENTER);
        return cardPanel;
    }

    // ---------------------------------------------------------------- drop tables

    enum Tier
    {
        ALWAYS("Always", TIER_ALWAYS),
        COMMON("Common", TIER_COMMON),
        UNCOMMON("Uncommon", TIER_UNCOMMON),
        RARE("Rare", TIER_RARE),
        VERY_RARE("Very rare", TIER_VERY_RARE),
        OTHER("Varies", TIER_OTHER);

        final String label;
        final Color color;

        Tier(String label, Color color)
        {
            this.label = label;
            this.color = color;
        }
    }

    private enum Sort
    {
        RARITY("Rarity"), NAME("A-Z"), LEVEL("Level");

        final String label;

        Sort(String label)
        {
            this.label = label;
        }
    }

    private static final Pattern FRACTION = Pattern.compile("([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*/\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)");

    /** "1 in N" for the first fraction in a rarity string, or null if there isn't one. */
    static Double oddsOf(String rarity)
    {
        if (rarity == null)
        {
            return null;
        }
        Matcher m = FRACTION.matcher(rarity);
        if (!m.find())
        {
            return null;
        }
        try
        {
            double num = Double.parseDouble(m.group(1).replace(",", ""));
            double den = Double.parseDouble(m.group(2).replace(",", ""));
            if (num <= 0 || den <= 0)
            {
                return null;
            }
            return den / num;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    static Tier tierOf(String rarity)
    {
        if (rarity == null || rarity.trim().isEmpty())
        {
            return Tier.OTHER;
        }
        String lower = rarity.toLowerCase(Locale.ROOT);
        if (lower.contains("always"))
        {
            return Tier.ALWAYS;
        }
        Double odds = oddsOf(rarity);
        if (odds != null)
        {
            if (odds <= 1.0001)
            {
                return Tier.ALWAYS;
            }
            if (odds <= 25)
            {
                return Tier.COMMON;
            }
            if (odds < 100)
            {
                return Tier.UNCOMMON;
            }
            if (odds < 1000)
            {
                return Tier.RARE;
            }
            return Tier.VERY_RARE;
        }
        if (lower.contains("very rare"))
        {
            return Tier.VERY_RARE;
        }
        if (lower.contains("uncommon"))
        {
            return Tier.UNCOMMON;
        }
        if (lower.contains("common"))
        {
            return Tier.COMMON;
        }
        if (lower.contains("rare"))
        {
            return Tier.RARE;
        }
        return Tier.OTHER;
    }

    /** "1/128", "1/2,500", "1/42.67" - always the reduced 1-in-N form when there's a number. */
    static String rateText(String rarity)
    {
        Double odds = oddsOf(rarity);
        if (odds != null)
        {
            if (odds <= 1.0001)
            {
                return "Always";
            }
            String n = odds >= 100 || Math.abs(odds - Math.rint(odds)) < 0.005
                    ? String.format(Locale.ROOT, "%,d", Math.round(odds))
                    : String.format(Locale.ROOT, "%,.2f", odds).replaceAll("0+$", "").replaceAll("\\.$", "");
            return "1/" + n;
        }
        if (rarity == null || rarity.trim().isEmpty())
        {
            return "?";
        }
        String r = rarity.trim();
        return r.length() > 11 ? tierOf(r).label : capitalize(r);
    }

    static String percentText(String rarity)
    {
        Double odds = oddsOf(rarity);
        if (odds == null || odds <= 1.0001)
        {
            return null;
        }
        double pct = 100.0 / odds;
        if (pct >= 10)
        {
            return String.format(Locale.ROOT, "%.0f%%", pct);
        }
        if (pct >= 1)
        {
            return String.format(Locale.ROOT, "%.1f%%", pct).replace(".0%", "%");
        }
        if (pct >= 0.01)
        {
            return String.format(Locale.ROOT, "%.2f%%", pct);
        }
        return "<0.01%";
    }

    /**
     * A drop table: rows grouped under rarity headers (Always, Common, ...) and sorted by
     * chance inside each group, with a filter box and sort switch once the list gets long.
     */
    private final class DropTable
    {
        private final List<ItemInfoClient.DropSource> all;
        private final boolean itemRows;
        private final boolean allowLevelSort;
        private final int gen;
        private final int sourceGen;
        private final JPanel list = column();
        private Sort sort = Sort.RARITY;
        private String filter = "";
        private int buildToken;
        /** How many matching rows are on screen; grows by ROW_PAGE with each "Show more". */
        private int shownLimit = ROW_PAGE;
        private boolean initialSourceBuildPending;

        /** "Average per kill", "Average per pickpocket"...; null picks one from the page kind. */
        private String averageCaption;

        DropTable caption(String c)
        {
            this.averageCaption = c;
            return this;
        }

        DropTable(List<ItemInfoClient.DropSource> rows, boolean itemRows, boolean allowLevelSort, int gen)
        {
            this(rows, itemRows, allowLevelSort, gen, -1);
        }

        DropTable(List<ItemInfoClient.DropSource> rows, boolean itemRows, boolean allowLevelSort, int gen, int sourceGen)
        {
            this.all = rows;
            this.itemRows = itemRows;
            this.allowLevelSort = allowLevelSort;
            this.gen = gen;
            this.sourceGen = sourceGen;
            this.initialSourceBuildPending = sourceGen >= 0;
            if (initialSourceBuildPending)
            {
                pendingSourceTables++;
            }
        }

        JComponent build()
        {
            JPanel wrap = column();
            if (itemRows)
            {
                wrap.add(valueStrip(all, averageCaption != null ? averageCaption
                        : kind == Kind.NPC ? "Average per kill" : "Average per open"));
                wrap.add(vgap(8));
            }
            if (all.size() > FILTER_THRESHOLD)
            {
                FilterField field = new FilterField(itemRows ? "Filter items..." : "Filter sources...");
                javax.swing.Timer debounce = new javax.swing.Timer(140, e -> rebuild(true));
                debounce.setRepeats(false);
                field.getDocument().addDocumentListener(new DocumentListener()
                {
                    private void changed()
                    {
                        filter = field.getText().trim().toLowerCase(Locale.ROOT);
                        debounce.restart();
                    }

                    @Override
                    public void insertUpdate(DocumentEvent e)
                    {
                        changed();
                    }

                    @Override
                    public void removeUpdate(DocumentEvent e)
                    {
                        changed();
                    }

                    @Override
                    public void changedUpdate(DocumentEvent e)
                    {
                        changed();
                    }
                });

                List<String> options = new ArrayList<>();
                options.add(Sort.RARITY.label);
                options.add(Sort.NAME.label);
                if (allowLevelSort)
                {
                    options.add(Sort.LEVEL.label);
                }
                Segmented sorter = new Segmented(options.toArray(new String[0]), sort.label, picked ->
                {
                    for (Sort s : Sort.values())
                    {
                        if (s.label.equals(picked))
                        {
                            sort = s;
                        }
                    }
                    rebuild(true);
                });

                JPanel tools = row(6);
                tools.setBorder(BorderFactory.createEmptyBorder(0, 2, 6, 2));
                tools.add(field, BorderLayout.CENTER);
                tools.add(sorter, BorderLayout.EAST);
                wrap.add(noStretch(tools));
            }
            wrap.add(list);
            rebuild(false);
            return wrap;
        }

        private void rebuild(boolean preserveScroll)
        {
            final int token = ++buildToken;
            final String query = filter;
            if (preserveScroll)
            {
                // Re-sorting or filtering empties the list for a moment, which would pull the page
                // to the bottom. Put the scroll position back once the new rows are in.
                final int keep = scroll.getVerticalScrollBar().getValue();
                SwingUtilities.invokeLater(() -> SwingUtilities.invokeLater(() ->
                        scroll.getVerticalScrollBar().setValue(keep)));
            }
            list.removeAll();

            List<ItemInfoClient.DropSource> rows = new ArrayList<>();
            for (ItemInfoClient.DropSource d : all)
            {
                if (query.isEmpty() || (d.source != null && d.source.toLowerCase(Locale.ROOT).contains(query)))
                {
                    rows.add(d);
                }
            }

            Comparator<ItemInfoClient.DropSource> byName = Comparator.comparing(
                    d -> d.source != null ? d.source.toLowerCase(Locale.ROOT) : "");
            Comparator<ItemInfoClient.DropSource> byOdds = Comparator.comparingDouble(d ->
            {
                Double o = oddsOf(d.rarity);
                if (o == null)
                {
                    return tierOf(d.rarity) == Tier.ALWAYS ? 1 : Double.MAX_VALUE;
                }
                return o / Math.max(1, d.rolls);
            });

            switch (sort)
            {
                case NAME:
                    rows.sort(byName);
                    break;
                case LEVEL:
                    rows.sort(Comparator.comparingDouble((ItemInfoClient.DropSource d) -> levelValue(d.level)).thenComparing(byName));
                    break;
                case RARITY:
                default:
                    rows.sort(Comparator.comparing((ItemInfoClient.DropSource d) -> tierOf(d.rarity)).thenComparing(byOdds).thenComparing(byName));
                    break;
            }

            if (rows.isEmpty())
            {
                JLabel none = label("Nothing matches \"" + query + "\"", regular(), TEXT_DIM);
                none.setBorder(BorderFactory.createEmptyBorder(6, 4, 6, 4));
                list.add(none);
                list.revalidate();
                list.repaint();
                finishInitialSourceBuild();
                return;
            }

            shownLimit = ROW_PAGE;
            appendChunk(rows, 0, token);
        }

        private void appendChunk(List<ItemInfoClient.DropSource> rows, int start, int token)
        {
            if (token != buildToken || gen != pageGeneration
                    || sourceGen >= 0 && sourceGen != sourceBuildGeneration)
            {
                return;
            }
            // Add rows in bounded EDT batches so painting and input can run between them.
            int stop = Math.min(rows.size(), shownLimit);
            int end = Math.min(stop, start + ROW_CHUNK);
            for (int i = start; i < end; i++)
            {
                ItemInfoClient.DropSource d = rows.get(i);
                Tier tier = tierOf(d.rarity);
                if (sort == Sort.RARITY && (i == 0 || tierOf(rows.get(i - 1).rarity) != tier))
                {
                    int count = 0;
                    for (int j = i; j < rows.size() && tierOf(rows.get(j).rarity) == tier; j++)
                    {
                        count++;
                    }
                    list.add(tierHeader(tier, count, i == 0));
                }
                list.add(dropRow(d, itemRows, false));
                list.add(vgap(4));
            }
            if (end < stop)
            {
                list.revalidate();
                list.repaint();
                SwingUtilities.invokeLater(() -> appendChunk(rows, end, token));
                return;
            }
            if (stop < rows.size())
            {
                // Only a page of rows is ever on screen; the rest wait behind this button.
                int left = rows.size() - stop;
                JComponent[] more = new JComponent[1];
                more[0] = moreButton("Show " + Math.min(ROW_PAGE, left) + " more (" + left + " left)", () ->
                {
                    if (token != buildToken)
                    {
                        return;
                    }
                    list.remove(more[0]);
                    shownLimit += ROW_PAGE;
                    appendChunk(rows, stop, token);
                });
                list.add(more[0]);
            }
            list.revalidate();
            list.repaint();
            finishInitialSourceBuild();
        }

        private void finishInitialSourceBuild()
        {
            if (initialSourceBuildPending)
            {
                initialSourceBuildPending = false;
                sourceTableBuildComplete(sourceGen);
            }
        }
    }

    private JComponent tierHeader(Tier tier, int count, boolean first)
    {
        // "● Common ────────" with room above it, so each rarity reads as its own group.
        JPanel h = row(8);
        h.setBorder(BorderFactory.createEmptyBorder(first ? 2 : 10, 2, 6, 2));
        JLabel name = label(tier.label, bold(), tier.color);
        name.setIcon(dotIcon(tier.color, 7));
        name.setIconTextGap(6);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.setOpaque(false);
        left.add(name);
        h.add(centredVertically(left), BorderLayout.WEST);
        h.add(new Rule(alpha(tier.color, 70)), BorderLayout.CENTER);
        return noStretch(h);
    }

    /** A filled circle with a dark rim. */
    private static Icon dotIcon(Color c, int d)
    {
        return new Icon()
        {
            @Override
            public void paintIcon(Component comp, Graphics g, int x, int y)
            {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(OUTLINE);
                g2.fillOval(x, y, d + 1, d + 1);
                g2.setColor(c);
                g2.fillOval(x, y, d, d);
                g2.dispose();
            }

            @Override
            public int getIconWidth()
            {
                return d + 1;
            }

            @Override
            public int getIconHeight()
            {
                return d + 1;
            }
        };
    }

    /** Wraps a component so it sits in the vertical middle of whatever height it's given. */
    private static JComponent centredVertically(JComponent c)
    {
        JPanel holder = column();
        holder.add(Box.createVerticalGlue());
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        holder.add(c);
        holder.add(Box.createVerticalGlue());
        return holder;
    }

    private JComponent dropRow(ItemInfoClient.DropSource d, boolean itemRow, boolean shaded)
    {
        Tier tier = tierOf(d.rarity);
        // Each drop is its own soft card with room around it, rather than a striped table row.
        Color baseFill = LOOT_CARD;
        RoundedPanel r = new RoundedPanel(new BorderLayout(10, 0), baseFill, LOOT_CARD_EDGE, 5);
        r.setBorder(BorderFactory.createEmptyBorder(6, 7, 6, 8));

        String name = d.source != null ? d.source : "Unknown";

        Slot invSlot = null;
        if (itemRow)
        {
            Slot slot = new Slot(36).inventoryStyle();
            invSlot = slot;
            BufferedImage known = itemIcons.get(name);
            if (known != null)
            {
                slot.setImage(known);
            }
            else
            {
                slot.setLoading(true);
            }
            itemSlots.computeIfAbsent(name, k -> new ArrayList<>()).add(slot);
            r.add(centredVertically(slot), BorderLayout.WEST);
        }

        JPanel middle = column();
        WrapText nameText = new WrapText(name, regular(), TEXT).widthHint(itemRow ? 90 : 120);
        middle.add(nameText);

        // Second line: level (coloured by difficulty for monsters) and quantity.
        JPanel meta = chips(8, 0);
        boolean levelInName = d.level != null && name.toLowerCase(Locale.ROOT).contains("level " + d.level.toLowerCase(Locale.ROOT));
        if (!itemRow && d.level != null && d.level.matches(".*\\d.*") && !levelInName)
        {
            JLabel lvl = label("Lvl " + formatDropLevel(d.level), small(), dropLevelColor(d));
            if (d.skillIcon != null)
            {
                lvl.setIcon(fitIcon(d.skillIcon, 13, 13));
                lvl.setIconTextGap(3);
            }
            meta.add(lvl);
        }
        String qty = formatQuantity(d.quantity);
        Long single = qty != null ? singleAmount(qty) : null;
        if (invSlot != null && single != null)
        {
            // A plain amount goes on the item, like the inventory; nothing extra in the text.
            invSlot.setStack(single);
            qty = null;
        }
        if (qty != null)
        {
            JLabel q = label("x" + qty, regular(), TEXT_DIM);
            if (q.getPreferredSize().width <= 70)
            {
                meta.add(q);
            }
            else
            {
                // Long amounts get their own line: full if it fits, "x20K-50K" if not,
                // and wrapped as a last resort, so they are never cut off.
                middle.add(vgap(1));
                middle.add(new FitText("x" + qty, "x" + compactNumbers(qty), regular(), TEXT_DIM));
            }
        }
        if (d.rolls > 1)
        {
            meta.add(label(d.rolls + " rolls", regular(), TEXT_DIM));
        }
        final Color[] nameColor = {TEXT};
        if (itemRow)
        {
            // Value of the stack, filled in once the item's price is known.
            JLabel value = label("", regular(), GOLD);
            value.setVisible(false);
            Runnable refresh = () ->
            {
                long v = stackValue(name, d.quantity);
                value.setText(v > 0 ? compactGp(v) + " gp" : "");
                value.setVisible(v > 0);
                meta.revalidate();
            };
            refresh.run();
            valueRefreshers.computeIfAbsent(name, k -> new ArrayList<>()).add(refresh);
            meta.add(value);
        }
        if (meta.getComponentCount() > 0)
        {
            middle.add(vgap(1));
            middle.add(meta);
        }
        r.add(middle, BorderLayout.CENTER);

        // Right: the rate badge with the percentage under it.
        JPanel right = column();
        Pill rate = new Pill(rateText(d.rarity), small(), tier.color, alpha(tier.color, 34));
        rate.setAlignmentX(Component.RIGHT_ALIGNMENT);
        JPanel rateRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        rateRow.setOpaque(false);
        rateRow.add(rate);
        rateRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, rateRow.getPreferredSize().height));
        right.add(rateRow);
        String pct = percentText(d.rarity);
        if (pct != null)
        {
            right.add(vgap(2));
            JLabel pctLabel = label(pct, small(), TEXT_DIM);
            JPanel pctRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            pctRow.setOpaque(false);
            pctRow.add(pctLabel);
            pctRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, pctRow.getPreferredSize().height));
            right.add(pctRow);
        }
        JPanel rightTop = new JPanel(new BorderLayout());
        rightTop.setOpaque(false);
        rightTop.add(right, BorderLayout.NORTH);
        r.add(rightTop, BorderLayout.EAST);

        if (showTooltips)
        {
            StringBuilder tip = new StringBuilder("<html><b>").append(escape(name)).append("</b>");
            if (d.rarity != null)
            {
                tip.append("<br>Rarity: ").append(escape(d.rarity));
                if (pct != null)
                {
                    tip.append(" (").append(pct).append(")");
                }
            }
            if (d.rolls > 1)
            {
                tip.append("<br>Rolled ").append(d.rolls).append(" times");
            }
            if (d.quantity != null)
            {
                tip.append("<br>Quantity: ").append(escape(d.quantity));
            }
            if (!itemRow && d.dropType != null)
            {
                tip.append("<br>Type: ").append(escape(capitalize(d.dropType)));
            }
            tip.append("<br><i>Click to open</i></html>");
            setTooltipDeep(r, tip.toString());
        }

        Runnable click = () ->
        {
            if (itemRow)
            {
                if (itemClickListener != null)
                {
                    itemClickListener.accept(name);
                }
            }
            else if (sourceClickListener != null)
            {
                sourceClickListener.accept(name, d.level);
            }
        };
        interactive(r, () ->
        {
            r.setFill(LOOT_CARD_HOVER);
            nameText.setForeground(LINK_HOVER);
        }, () ->
        {
            r.setFill(baseFill);
            nameText.setForeground(nameColor[0]);
        }, click);
        return noStretchLater(r);
    }

    // ---------------------------------------------------------------- shops

    private JComponent buildShops(List<ItemInfoClient.ShopSource> shops)
    {
        List<ItemInfoClient.ShopSource> sorted = new ArrayList<>(shops);
        sorted.sort(Comparator.comparing((ItemInfoClient.ShopSource s) -> isCoins(s.currency) ? 0 : 1)
                .thenComparingLong(s -> parseLong(s.price, Long.MAX_VALUE)));

        JPanel list = column();
        int i = 0;
        for (ItemInfoClient.ShopSource s : sorted)
        {
            RoundedPanel r = new RoundedPanel(new BorderLayout(), i % 2 == 1 ? ROW_SHADE : null, null, 4);
            r.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            JPanel stack = column();

            WrapText name = new WrapText(s.shopName != null ? s.shopName : "Unknown shop", regular(), TEXT);
            stack.add(name);

            if (s.location != null && !s.location.trim().isEmpty())
            {
                JPanel loc = row(4);
                JLabel pin = new JLabel(theme("globe", 13, null));
                pin.setVerticalAlignment(SwingConstants.TOP);
                loc.add(pin, BorderLayout.WEST);
                loc.add(new WrapText(s.location.trim(), regular(), TEXT_DIM), BorderLayout.CENTER);
                stack.add(vgap(2));
                stack.add(loc);
            }

            JPanel tags = chips(4, 3);
            String price = shopPriceText(s);
            if (price != null)
            {
                boolean coins = isCoins(s.currency);
                Pill p = new Pill(price, small(), coins ? GOLD : TEXT, alpha(coins ? GOLD : TEXT, 26));
                if (coins)
                {
                    p.icon(fitIconOrNull(coinIcon(), 12));
                }
                tags.add(p);
            }
            if (s.stock != null && !s.stock.trim().isEmpty())
            {
                String stock = s.stock.trim();
                boolean none = "0".equals(stock);
                boolean infinite = stock.contains("∞") || stock.equalsIgnoreCase("inf") || stock.equalsIgnoreCase("infinite");
                String text = infinite ? "Unlimited stock" : none ? "Out of stock" : "Stock " + formatNumberString(stock);
                tags.add(new Pill(text, small(), none ? RED : TEXT_DIM, alpha(none ? RED : TEXT_DIM, 22)));
            }
            if (tags.getComponentCount() > 0)
            {
                stack.add(vgap(4));
                stack.add(tags);
            }
            r.add(stack, BorderLayout.CENTER);

            final String shopName = s.shopName;
            if (shopName != null)
            {
                Color base = i % 2 == 1 ? ROW_SHADE : null;
                interactive(r, () ->
                {
                    r.setFill(ROW_HOVER);
                    name.setForeground(LINK_HOVER);
                }, () ->
                {
                    r.setFill(base);
                    name.setForeground(TEXT);
                }, () -> LinkBrowser.browse(wikiUrl(shopName)));
                if (showTooltips)
                {
                    setTooltipDeep(r, "Open " + shopName + " on the wiki");
                }
            }
            list.add(noStretchLater(r));
            i++;
        }
        return list;
    }

    private String shopPriceText(ItemInfoClient.ShopSource s)
    {
        if (s.price == null || s.price.trim().isEmpty())
        {
            return null;
        }
        long v = parseLong(s.price, -1);
        if (v > 1_000_000_000L)
        {
            return null;
        }
        String amount = v >= 0 ? formatGp(v) : s.price.trim();
        if (isCoins(s.currency))
        {
            return amount + " gp";
        }
        return amount + " " + s.currency.trim();
    }

    private static boolean isCoins(String currency)
    {
        return currency == null || currency.trim().isEmpty() || "coins".equalsIgnoreCase(currency.trim());
    }

    // ---------------------------------------------------------------- creation

    private List<ItemInfoClient.RecipeData> usableRecipes(List<ItemInfoClient.RecipeData> recipes)
    {
        List<ItemInfoClient.RecipeData> out = new ArrayList<>();
        if (recipes != null)
        {
            for (ItemInfoClient.RecipeData r : recipes)
            {
                if (r != null && ((r.materials != null && !r.materials.isEmpty())
                        || (r.requirements != null && !r.requirements.isEmpty())
                        || (r.facility != null && !r.facility.isEmpty())))
                {
                    out.add(r);
                }
            }
        }
        return out;
    }

    private JComponent buildCreation(List<ItemInfoClient.RecipeData> recipes)
    {
        JPanel list = column();
        boolean multiple = recipes.size() > 1;
        for (int i = 0; i < recipes.size(); i++)
        {
            ItemInfoClient.RecipeData r = recipes.get(i);
            if (i > 0)
            {
                list.add(vgap(6));
            }
            RoundedPanel box = new RoundedPanel(new BorderLayout(), SURFACE_ALT, null, 3).sunken();
            box.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            JPanel stack = column();

            String title = r.name != null && !r.name.isEmpty() ? r.name : multiple ? "Method " + (i + 1) : null;
            if (title != null)
            {
                stack.add(new WrapText(title, bold(), ORANGE));
                stack.add(vgap(6));
            }

            if (r.requirements != null && !r.requirements.isEmpty())
            {
                JPanel reqs = chips(4, 4);
                for (ItemInfoClient.SkillReq req : r.requirements)
                {
                    if (req == null || req.skill == null || req.skill.isEmpty())
                    {
                        continue;
                    }
                    String text = (req.level != null && !req.level.isEmpty() ? req.level + " " : "") + req.skill;
                    Pill p = new Pill(text, small(), TEXT, alpha(Color.WHITE, 14));
                    if (req.skillIcon != null)
                    {
                        p.icon(fitIcon(req.skillIcon, 14, 14));
                    }
                    reqs.add(p);
                }
                stack.add(reqs);
                stack.add(vgap(6));
            }

            boolean facilityIsTitle = r.name != null && r.facility != null && r.name.equalsIgnoreCase(r.facility);
            if (r.facility != null && !r.facility.isEmpty() && !facilityIsTitle)
            {
                JPanel fac = row(5);
                JLabel ic = new JLabel(theme("map-anvil", 14, null));
                ic.setVerticalAlignment(SwingConstants.TOP);
                fac.add(ic, BorderLayout.WEST);
                WrapText ft = new WrapText("Made at " + r.facility, regular(), LINK);
                final String firstFacility = r.facility.split(",")[0].trim().replaceAll("(?i)\\bor\\b.*$", "").trim();
                fac.add(ft, BorderLayout.CENTER);
                if (!firstFacility.isEmpty())
                {
                    interactive(fac, () -> ft.setForeground(LINK_HOVER), () -> ft.setForeground(LINK),
                            () -> LinkBrowser.browse(wikiUrl(firstFacility)));
                }
                stack.add(fac);
                stack.add(vgap(6));
            }

            if (r.materials != null && !r.materials.isEmpty())
            {
                stack.add(caption("Materials"));
                stack.add(vgap(3));
                for (ItemInfoClient.Material m : r.materials)
                {
                    if (m == null || m.name == null || m.name.isEmpty())
                    {
                        continue;
                    }
                    stack.add(materialRow(m));
                }
            }

            box.add(stack, BorderLayout.CENTER);
            list.add(noStretchLater(box));
        }
        return list;
    }

    private JComponent materialRow(ItemInfoClient.Material m)
    {
        RoundedPanel r = new RoundedPanel(new BorderLayout(8, 0), null, null, 6);
        r.setBorder(BorderFactory.createEmptyBorder(3, 2, 3, 4));
        Slot slot = new Slot(36).inventoryStyle();
        BufferedImage known = itemIcons.get(m.name);
        if (known != null)
        {
            slot.setImage(known);
        }
        else
        {
            slot.setLoading(true);
        }
        itemSlots.computeIfAbsent(m.name, k -> new ArrayList<>()).add(slot);
        JPanel slotHolder = new JPanel(new BorderLayout());
        slotHolder.setOpaque(false);
        slotHolder.add(slot, BorderLayout.CENTER);
        r.add(slotHolder, BorderLayout.WEST);

        WrapText name = new WrapText(m.name, regular(), TEXT).widthHint(100);
        JPanel mid = new JPanel(new GridBagLayout());
        mid.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.weightx = 1;
        mid.add(name, gc);
        r.add(mid, BorderLayout.CENTER);

        if (m.quantity != null && !m.quantity.isEmpty())
        {
            JLabel q = label("x" + formatQuantity(m.quantity), bold(), GOLD);
            r.add(q, BorderLayout.EAST);
        }

        interactive(r, () ->
        {
            r.setFill(ROW_HOVER);
            name.setForeground(LINK_HOVER);
        }, () ->
        {
            r.setFill(null);
            name.setForeground(TEXT);
        }, () ->
        {
            if (itemClickListener != null)
            {
                itemClickListener.accept(m.name);
            }
        });
        return noStretchLater(r);
    }

    /** Stack value of a drop row (unit price x average quantity), or 0 if unknown. */
    private long stackValue(String name, String quantity)
    {
        long[] v = itemValues.get(name);
        if (v == null)
        {
            return 0;
        }
        long unit = valueByAlch ? v[1] : v[0];
        return Math.round(unit * averageQuantity(quantity));
    }

    /** "132-220" -> 176, "50" -> 50, "1 (noted)" -> 1, "5;10" -> 5. */
    static double averageQuantity(String raw)
    {
        if (raw == null)
        {
            return 1;
        }
        String q = raw.replace(",", "").replace('\u2013', '-').split("[;(]")[0].trim();
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)(?:\\s*-\\s*(\\d+(?:\\.\\d+)?))?").matcher(q);
        if (!m.find())
        {
            return 1;
        }
        double lo = Double.parseDouble(m.group(1));
        double hi = m.group(2) != null ? Double.parseDouble(m.group(2)) : lo;
        return (lo + hi) / 2;
    }

    /**
     * Expected value of one kill (or one opening): for every drop, its chance times the value of
     * its average stack, times the number of rolls. Drops with no numeric rate are left out.
     */
    private long[] expectedValue(List<ItemInfoClient.DropSource> drops)
    {
        double total = 0;
        int priced = 0;
        int countable = 0;
        for (ItemInfoClient.DropSource d : drops)
        {
            double chance;
            if (tierOf(d.rarity) == Tier.ALWAYS)
            {
                chance = 1;
            }
            else
            {
                Double odds = oddsOf(d.rarity);
                if (odds == null)
                {
                    continue;
                }
                chance = 1 / odds;
            }
            countable++;
            String name = d.source;
            if (name == null)
            {
                continue;
            }
            if (itemValues.containsKey(name) || unpricedItems.contains(name))
            {
                priced++;
                total += chance * Math.max(1, d.rolls) * stackValue(name, d.quantity);
            }
        }
        return new long[]{Math.round(total), priced, countable};
    }

    /** "Average per kill: 12.4K gp" with a GE / Alch switch. */
    private JComponent valueStrip(List<ItemInfoClient.DropSource> drops, String caption)
    {
        RoundedPanel strip = new RoundedPanel(new BorderLayout(6, 0), SURFACE_ALT, null, 3).sunken();
        strip.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 6));
        JPanel left = column();
        JLabel cap = label(caption, small(), TEXT_FAINT);
        JLabel val = label("Pricing...", bold(), TEXT_DIM);
        left.add(cap);
        left.add(val);
        strip.add(left, BorderLayout.CENTER);

        Runnable recompute = () ->
        {
            long[] ev = expectedValue(drops);
            if (ev[2] == 0)
            {
                val.setText("No numeric rates");
                val.setForeground(TEXT_DIM);
            }
            else if (ev[1] < ev[2])
            {
                val.setText(ev[0] > 0 ? compactGp(ev[0]) + " gp..." : "Pricing...");
                val.setForeground(TEXT_DIM);
            }
            else if (ev[0] <= 0)
            {
                // Valuable items with no fixed rate ("Once", "Varies") can't be averaged, so
                // don't claim the loot is worthless.
                boolean valuableElsewhere = false;
                for (ItemInfoClient.DropSource d : drops)
                {
                    if (d.source != null && tierOf(d.rarity) != Tier.ALWAYS && oddsOf(d.rarity) == null
                            && stackValue(d.source, d.quantity) > 0)
                    {
                        valuableElsewhere = true;
                        break;
                    }
                }
                val.setText(valuableElsewhere ? "Varies" : "No tradeable loot");
                val.setForeground(TEXT_DIM);
            }
            else
            {
                val.setText(compactGp(ev[0]) + " gp");
                val.setForeground(GOLD);
            }
            if (showTooltips)
            {
                String tip = "<html>Expected loot value per " + (caption.endsWith("open") ? "opening" : "kill")
                        + ", using " + (valueByAlch ? "high alchemy" : "Grand Exchange") + " prices.<br>"
                        + "Untradeable items count as nothing; drops without a number rate are left out.</html>";
                strip.setToolTipText(tip);
                val.setToolTipText(tip);
                cap.setToolTipText(tip);
            }
        };
        averageRefreshers.add(recompute);
        recompute.run();

        Segmented mode = new Segmented(new String[]{"GE", "Alch"}, valueByAlch ? "Alch" : "GE", picked ->
        {
            valueByAlch = "Alch".equals(picked);
            refreshAllValues();
        });
        JPanel right = new JPanel(new GridBagLayout());
        right.setOpaque(false);
        right.add(mode);
        strip.add(right, BorderLayout.EAST);
        return noStretch(strip);
    }

    private void refreshAllValues()
    {
        for (List<Runnable> list : valueRefreshers.values())
        {
            for (Runnable r : list)
            {
                r.run();
            }
        }
        for (Runnable r : new ArrayList<>(averageRefreshers))
        {
            r.run();
        }
    }

    /** Prices for an item on this page: Grand Exchange guide price and high alchemy value. */
    public void updateItemValue(String itemName, long gePrice, int highAlch)
    {
        if (itemName == null)
        {
            return;
        }
        long ge = Math.max(0, gePrice);
        long alch = Math.max(0, highAlch);
        if ("Coins".equalsIgnoreCase(itemName))
        {
            // Coins are worth their face value whichever way you count.
            ge = 1;
            alch = 1;
        }
        itemValues.put(itemName, new long[]{ge, alch});
        List<Runnable> list = valueRefreshers.get(itemName);
        if (list != null)
        {
            for (Runnable r : list)
            {
                r.run();
            }
        }
        for (Runnable r : new ArrayList<>(averageRefreshers))
        {
            r.run();
        }
    }

    /** Fills in an item sprite wherever that item appears on the page. */
    public void updateItemIcon(String itemName, BufferedImage icon)
    {
        if (itemName == null || icon == null)
        {
            return;
        }
        itemIcons.put(itemName, icon);
        List<Slot> slots = itemSlots.get(itemName);
        if (slots != null)
        {
            for (Slot s : slots)
            {
                s.setImage(icon);
            }
        }
    }

    /** No sprite could be found for this item; stop showing the loading dots. */
    public void markItemIconMissing(String itemName)
    {
        if (itemName != null && !itemValues.containsKey(itemName))
        {
            unpricedItems.add(itemName);
            for (Runnable r : new ArrayList<>(averageRefreshers))
            {
                r.run();
            }
        }
        List<Slot> slots = itemSlots.get(itemName);
        if (slots != null)
        {
            for (Slot s : slots)
            {
                s.setLoading(false);
            }
        }
    }

    // =====================================================================================
    // Stats
    // =====================================================================================

    public void setStatsTabVisible(boolean visible)
    {
        statsTabVisible = visible;
        refreshTabs();
        if (visible && TAB_STATS.equals(pendingTab))
        {
            selectTab(TAB_STATS);
        }
        else if (!visible && TAB_STATS.equals(currentTab))
        {
            selectTab(TAB_OVERVIEW);
        }
    }

    public void displayCombatBonuses(ItemInfoClient.CombatBonuses b, Map<String, BufferedImage> icons)
    {
        statsView.removeAll();
        if (b == null)
        {
            statsView.add(card("Equipment bonuses", null, new WrapText("No equipment stats on the wiki for this item.", regular(), TEXT_DIM)));
        }
        else
        {
            StatTable atk = new StatTable(new String[]{"", "Attack", "Defence"});
            atk.row("Stab", icons.get("attack"), b.stabAttack, b.stabDefence, "Stab accuracy / stab defence");
            atk.row("Slash", icons.get("attack"), b.slashAttack, b.slashDefence, "Slash accuracy / slash defence");
            atk.row("Crush", icons.get("attack"), b.crushAttack, b.crushDefence, "Crush accuracy / crush defence");
            atk.row("Magic", icons.get("magic"), b.magicAttack, b.magicDefence, "Magic accuracy / magic defence");
            atk.row("Ranged", icons.get("ranged"), b.rangeAttack, b.rangeDefence, "Ranged accuracy / ranged defence");
            statsView.add(foldCard("Attack & defence", null, atk));
            statsView.add(vgap(PAD));

            StatTable other = new StatTable(null);
            other.single("Melee strength", icons.get("strength"), signed(b.strength), valueColor(b.strength), "Increases melee max hit");
            other.single("Ranged strength", icons.get("ranged"), signed(b.rangedStrength), valueColor(b.rangedStrength), "Increases ranged max hit");
            other.single("Magic damage", icons.get("magic"), signed(b.magicDamage) + "%", valueColor(b.magicDamage), "Increases magic damage");
            other.single("Prayer", icons.get("prayer"), signed(b.prayer), valueColor(b.prayer), "Slows prayer drain");
            if (b.attackSpeed != null && !b.attackSpeed.trim().isEmpty() && !"0".equals(b.attackSpeed.trim()))
            {
                other.single("Attack speed", toImage(theme("hourglass", 15, null)), attackSpeedText(b.attackSpeed), TEXT, "Ticks between attacks (1 tick = 0.6s)");
            }
            if (b.attackRange != null && !b.attackRange.trim().isEmpty() && !"0".equals(b.attackRange.trim()))
            {
                other.single("Attack range", toImage(theme("longbow", 15, null)), b.attackRange.trim(), TEXT, "Tiles");
            }
            statsView.add(foldCard("Other bonuses", null, other));
        }
        statsView.revalidate();
        statsView.repaint();
    }

    public void displayNpcCombatStats(ItemInfoClient.NpcCombatStats s, Map<String, BufferedImage> icons)
    {
        statsView.removeAll();
        if (s == null)
        {
            statsView.add(card("Combat stats", null, new WrapText("No combat stats on the wiki for this.", regular(), TEXT_DIM)));
            statsView.revalidate();
            statsView.repaint();
            return;
        }

        JPanel levels = new JPanel(new GridLayout(0, 3, 6, 6));
        levels.setOpaque(false);
        levels.setAlignmentX(Component.LEFT_ALIGNMENT);
        levels.add(levelTile("Hitpoints", s.hitpoints, icons.get("hitpoints")));
        levels.add(levelTile("Attack", s.attackLevel, icons.get("attack")));
        levels.add(levelTile("Strength", s.strengthLevel, icons.get("strength")));
        levels.add(levelTile("Defence", s.defenceLevel, icons.get("defence")));
        levels.add(levelTile("Magic", s.magicLevel, icons.get("magic")));
        levels.add(levelTile("Ranged", s.rangedLevel, icons.get("ranged")));
        statsView.add(foldCard("Combat levels", null, noStretch(levels)));
        statsView.add(vgap(PAD));

        StatTable off = new StatTable(null);
        off.single("Attack", icons.get("attack"), signed(s.attackBonus), valueColor(s.attackBonus), "Melee accuracy bonus");
        off.single("Strength", icons.get("strength"), signed(s.strengthBonus), valueColor(s.strengthBonus), "Melee max hit bonus");
        off.single("Magic", icons.get("magic"), signed(s.magicAttackBonus), valueColor(s.magicAttackBonus), "Magic accuracy bonus");
        off.single("Magic damage", icons.get("magic"), signed(s.magicDamageBonus) + "%", valueColor(s.magicDamageBonus), "Magic max hit bonus");
        off.single("Ranged", icons.get("ranged"), signed(s.rangeAttackBonus), valueColor(s.rangeAttackBonus), "Ranged accuracy bonus");
        off.single("Ranged strength", icons.get("ranged"), signed(s.rangedStrengthBonus), valueColor(s.rangedStrengthBonus), "Ranged max hit bonus");
        statsView.add(foldCard("Offence", null, off));
        statsView.add(vgap(PAD));

        StatTable def = new StatTable(null);
        def.single("Stab", icons.get("defence"), signed(s.stabDefenceBonus), valueColor(s.stabDefenceBonus), "Defence against stab");
        def.single("Slash", icons.get("defence"), signed(s.slashDefenceBonus), valueColor(s.slashDefenceBonus), "Defence against slash");
        def.single("Crush", icons.get("defence"), signed(s.crushDefenceBonus), valueColor(s.crushDefenceBonus), "Defence against crush");
        def.single("Magic", icons.get("magic"), signed(s.magicDefenceBonus), valueColor(s.magicDefenceBonus), "Defence against magic");
        boolean splitRanged = s.lightRangeDefenceBonus != 0 || s.standardRangeDefenceBonus != 0 || s.heavyRangeDefenceBonus != 0;
        if (splitRanged)
        {
            def.single("Light ranged", icons.get("ranged"), signed(s.lightRangeDefenceBonus), valueColor(s.lightRangeDefenceBonus), "Darts, knives, thrown weapons");
            def.single("Standard ranged", icons.get("ranged"), signed(s.standardRangeDefenceBonus), valueColor(s.standardRangeDefenceBonus), "Arrows");
            def.single("Heavy ranged", icons.get("ranged"), signed(s.heavyRangeDefenceBonus), valueColor(s.heavyRangeDefenceBonus), "Bolts, chinchompas");
        }
        else
        {
            def.single("Ranged", icons.get("ranged"), signed(s.rangeDefenceBonus), valueColor(s.rangeDefenceBonus), "Defence against ranged");
        }
        if (s.elementalWeaknessType != null && !s.elementalWeaknessType.trim().isEmpty())
        {
            def.single(capitalize(s.elementalWeaknessType.trim()) + " weakness", icons.get("elemental_weakness"),
                    "+" + s.elementalWeaknessPercent + "%", GREEN, "Extra damage taken from " + s.elementalWeaknessType.trim() + " spells");
        }
        statsView.add(foldCard("Defence", null, def));

        statsView.revalidate();
        statsView.repaint();
    }

    private JComponent levelTile(String name, int value, BufferedImage icon)
    {
        RoundedPanel tile = new RoundedPanel(new BorderLayout(), SURFACE_ALT, null, 3).sunken();
        tile.setBorder(BorderFactory.createEmptyBorder(5, 4, 5, 4));
        JPanel stack = column();
        JLabel top = label(String.valueOf(value), bold(), TEXT);
        if (icon != null)
        {
            top.setIcon(fitIcon(icon, 16, 16));
            top.setIconTextGap(4);
        }
        top.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel cap = label(name, small(), TEXT_FAINT);
        cap.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(top);
        stack.add(cap);
        tile.add(stack, BorderLayout.CENTER);
        return tile;
    }

    /** Equipment-interface style table: name column, then one or two value columns. */
    private final class StatTable extends JPanel
    {
        private int rows;

        StatTable(String[] headers)
        {
            setLayout(new GridBagLayout());
            setOpaque(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            if (headers != null)
            {
                for (int i = 0; i < headers.length; i++)
                {
                    JLabel h = label(headers[i].toUpperCase(Locale.ROOT), small(), TEXT_FAINT);
                    h.setHorizontalAlignment(i == 0 ? SwingConstants.LEFT : SwingConstants.RIGHT);
                    add(h, gc(i, 0, i == 0 ? 1 : 0, 0));
                }
                rows = 1;
            }
        }

        private GridBagConstraints gc(int x, int y, double wx, int topPad)
        {
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = x;
            c.gridy = y;
            c.weightx = wx;
            c.fill = GridBagConstraints.HORIZONTAL;
            c.anchor = GridBagConstraints.WEST;
            c.insets = new Insets(topPad, x == 0 ? 0 : 10, 0, 0);
            return c;
        }

        private JComponent nameLabel(String name, BufferedImage icon)
        {
            JPanel r = QuickWikiUi.row(5);
            JLabel ic = new JLabel(boxed(icon != null ? fitIcon(icon, 15, 15) : null, 16, 15));
            ic.setVerticalAlignment(SwingConstants.TOP);
            r.add(ic, BorderLayout.WEST);
            r.add(new WrapText(name, regular(), TEXT_DIM).widthHint(110), BorderLayout.CENTER);
            return r;
        }

        void row(String name, BufferedImage icon, int a, int b, String tip)
        {
            JComponent n = nameLabel(name, icon);
            JLabel va = label(signed(a), bold(), valueColor(a));
            JLabel vb = label(signed(b), bold(), valueColor(b));
            va.setHorizontalAlignment(SwingConstants.RIGHT);
            vb.setHorizontalAlignment(SwingConstants.RIGHT);
            int pad = rows == 0 ? 0 : 5;
            add(n, gc(0, rows, 1, pad));
            add(va, gc(1, rows, 0, pad));
            add(vb, gc(2, rows, 0, pad));
            if (showTooltips && tip != null)
            {
                n.setToolTipText(tip);
                va.setToolTipText(tip);
                vb.setToolTipText(tip);
            }
            rows++;
        }

        void single(String name, BufferedImage icon, String value, Color color, String tip)
        {
            JComponent n = nameLabel(name, icon);
            JLabel v = label(value, bold(), color);
            v.setHorizontalAlignment(SwingConstants.RIGHT);
            int pad = rows == 0 ? 0 : 5;
            add(n, gc(0, rows, 1, pad));
            add(v, gc(1, rows, 0, pad));
            if (showTooltips && tip != null)
            {
                n.setToolTipText(tip);
                v.setToolTipText(tip);
            }
            rows++;
        }
    }

    private static String signed(int v)
    {
        return v > 0 ? "+" + v : String.valueOf(v);
    }

    private static Color valueColor(int v)
    {
        return v > 0 ? GREEN : v < 0 ? RED : TEXT_FAINT;
    }

    private static String attackSpeedText(String raw)
    {
        try
        {
            int ticks = Integer.parseInt(raw.trim());
            return ticks + " (" + String.format(Locale.ROOT, "%.1f", ticks * 0.6) + "s)";
        }
        catch (NumberFormatException e)
        {
            return raw.trim();
        }
    }

    // =====================================================================================
    // Home
    // =====================================================================================

    private JPanel buildHomeView()
    {
        JPanel view = column();
        view.setBorder(BorderFactory.createEmptyBorder(14, 2, 0, 2));

        JPanel brand = row(10);
        Slot logo = new Slot(44);
        if (pluginIcon != null)
        {
            logo.setImage(pluginIcon);
        }
        JPanel logoHolder = new JPanel(new BorderLayout());
        logoHolder.setOpaque(false);
        logoHolder.add(logo, BorderLayout.NORTH);
        brand.add(logoHolder, BorderLayout.WEST);
        JPanel titles = column();
        titles.add(label("Quick Wiki", bold(), ORANGE));
        titles.add(vgap(2));
        titles.add(label("Version " + PLUGIN_VERSION, small(), TEXT_FAINT));
        brand.add(titles, BorderLayout.CENTER);
        view.add(noStretch(brand));
        view.add(vgap(14));

        JPanel steps = column();
        steps.add(step("1", "Right-click anything in game: an item, monster, NPC or object."));
        steps.add(vgap(8));
        steps.add(step("2", "Choose Wiki from the menu."));
        steps.add(vgap(8));
        steps.add(step("3", "Price, drops, shops, recipes and stats open right here."));
        view.add(card("How it works", null, steps));
        view.add(vgap(PAD));

        JPanel tips = column();
        tips.add(new WrapText("Click any monster, item or material in a list to jump to its page. Back retraces every step.", regular(), TEXT_DIM));
        tips.add(vgap(6));
        tips.add(new WrapText("Prefer a shortcut? Turn on hotkey mode in the plugin settings, then hold the key and left-click.", regular(), TEXT_DIM));
        view.add(card("Tips", null, tips));
        view.add(vgap(PAD + 2));

        view.add(linkButton("Open the OSRS Wiki", WIKI_HOME));
        view.add(vgap(6));
        JPanel small = new JPanel(new GridLayout(1, 2, 6, 0));
        small.setOpaque(false);
        small.setAlignmentX(Component.LEFT_ALIGNMENT);
        small.add(linkButton("Report bug", ISSUES_URL));
        small.add(linkButton("Support", SUPPORT_URL));
        view.add(noStretch(small));
        return view;
    }

    private JComponent step(String number, String text)
    {
        JPanel r = row(8);
        Pill n = new Pill(number, bold(), ORANGE, new Color(0, 0, 0, 90));
        JPanel holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.add(n, BorderLayout.NORTH);
        r.add(holder, BorderLayout.WEST);
        r.add(new WrapText(text, regular(), TEXT), BorderLayout.CENTER);
        return r;
    }

    // =====================================================================================
    // Shared building blocks
    // =====================================================================================

    /** A titled card: a riveted stone panel with an interface-style title. */
    private JComponent card(String title, JComponent accessory, JComponent content)
    {
        RoundedPanel c = new RoundedPanel(new BorderLayout(0, 8), SURFACE, BORDER, RADIUS).stone(true);
        c.setBorder(BorderFactory.createEmptyBorder(8, 10, 11, 10));
        c.add(titleBar(title, accessory), BorderLayout.NORTH);
        c.add(content, BorderLayout.CENTER);
        return c;
    }

    /**
     * A card that folds up when its title is clicked. The open/closed state is remembered per
     * card title for the session, so a card you closed stays closed on the next page.
     */
    private JComponent foldCard(String title, JComponent accessory, JComponent content)
    {
        final String key = "card-" + title;
        boolean startClosed = Boolean.TRUE.equals(collapsed.get(key));
        RoundedPanel c = new RoundedPanel(new BorderLayout(0, 8), SURFACE, BORDER, RADIUS).stone(true);
        c.setBorder(BorderFactory.createEmptyBorder(8, 10, startClosed ? 8 : 11, 10));
        JLabel chevron = new JLabel(glyph(startClosed ? Glyph.CHEVRON_RIGHT : Glyph.CHEVRON_DOWN, 13, TEXT_DIM));
        chevron.setToolTipText("Show or hide");
        content.setVisible(!startClosed);

        Runnable toggle = () ->
        {
            boolean nowClosed = content.isVisible();
            content.setVisible(!nowClosed);
            collapsed.put(key, nowClosed);
            chevron.setIcon(glyph(nowClosed ? Glyph.CHEVRON_RIGHT : Glyph.CHEVRON_DOWN, 13, TEXT_DIM));
            c.setBorder(BorderFactory.createEmptyBorder(8, 10, nowClosed ? 8 : 11, 10));
            c.revalidate();
            c.repaint();
        };
        Runnable hoverOn = () -> chevron.setIcon(glyph(content.isVisible() ? Glyph.CHEVRON_DOWN : Glyph.CHEVRON_RIGHT, 13, LINK_HOVER));
        Runnable hoverOff = () -> chevron.setIcon(glyph(content.isVisible() ? Glyph.CHEVRON_DOWN : Glyph.CHEVRON_RIGHT, 13, TEXT_DIM));

        JPanel bar = row(6);
        if (accessory != null)
        {
            // Only the title and chevron fold the card; the accessory (chart ranges) stays usable.
            JLabel t = label(title, bold(), ORANGE);
            JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            right.setOpaque(false);
            right.add(accessory);
            right.add(chevron);
            bar.add(t, BorderLayout.WEST);
            bar.add(right, BorderLayout.EAST);
            interactive(t, () -> t.setForeground(LINK_HOVER), () -> t.setForeground(ORANGE), toggle);
            interactive(chevron, hoverOn, hoverOff, toggle);
        }
        else
        {
            bar.add(titleBar(title, null), BorderLayout.CENTER);
            bar.add(chevron, BorderLayout.EAST);
            interactive(bar, hoverOn, hoverOff, toggle);
        }
        c.add(bar, BorderLayout.NORTH);
        c.add(content, BorderLayout.CENTER);
        return c;
    }

    /** Centred orange title between two ornamental rules, like in-game interface headers. */
    private JComponent titleBar(String title, JComponent accessory)
    {
        FitText t = new FitText(title, null, bold(), ORANGE).center();
        if (accessory != null)
        {
            JPanel head = row(6);
            head.add(t, BorderLayout.CENTER);
            head.add(accessory, BorderLayout.EAST);
            return head;
        }
        JPanel head = new JPanel(new GridBagLayout());
        head.setOpaque(false);
        GridBagConstraints gc = new GridBagConstraints();
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.weightx = 1;
        head.add(new Ornament(true), gc);
        gc.weightx = 0;
        gc.insets = new Insets(0, 6, 0, 6);
        head.add(t, gc);
        gc.weightx = 1;
        gc.insets = new Insets(0, 0, 0, 0);
        head.add(new Ornament(false), gc);
        return head;
    }

    private JComponent loadingCard(String text)
    {
        JPanel content = column();
        JLabel l = label(text, regular(), TEXT_DIM);
        l.setIcon(new Spinner());
        l.setIconTextGap(8);
        content.add(l);
        content.add(vgap(10));
        content.add(new Skeleton(4));
        RoundedPanel c = new RoundedPanel(new BorderLayout(), SURFACE, BORDER, RADIUS).stone(true);
        c.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        c.add(content, BorderLayout.CENTER);
        return c;
    }

    private JComponent skeletonCard(String title, int lines)
    {
        JPanel wrap = column();
        wrap.add(card(title, null, new Skeleton(lines)));
        wrap.add(vgap(PAD));
        return wrap;
    }

    private JComponent moreButton(String text, Runnable onClick)
    {
        RoundedPanel b = new RoundedPanel(new BorderLayout(), SURFACE, BORDER, RADIUS).stone(false);
        b.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        FitText l = new FitText(text, null, bold(), ORANGE).center();
        b.add(l, BorderLayout.CENTER);
        interactive(b, () ->
        {
            b.setFill(SURFACE_HOVER);
            l.setColor(LINK_HOVER);
        }, () ->
        {
            b.setFill(SURFACE);
            l.setColor(ORANGE);
        }, onClick);
        return noStretch(b);
    }

    private JComponent linkButton(String text, String url)
    {
        RoundedPanel b = new RoundedPanel(new BorderLayout(5, 0), SURFACE, BORDER, RADIUS).stone(false);
        b.setBorder(BorderFactory.createEmptyBorder(7, 8, 7, 8));
        FitText l = new FitText(text, null, bold(), ORANGE).center();
        JLabel ext = new JLabel(glyph(Glyph.EXTERNAL, 12, ORANGE));
        ext.setVerticalAlignment(SwingConstants.CENTER);
        b.add(l, BorderLayout.CENTER);
        b.add(ext, BorderLayout.EAST);
        interactive(b, () ->
        {
            b.setFill(SURFACE_HOVER);
            l.setColor(LINK_HOVER);
            ext.setIcon(glyph(Glyph.EXTERNAL, 12, LINK_HOVER));
        }, () ->
        {
            b.setFill(SURFACE);
            l.setColor(ORANGE);
            ext.setIcon(glyph(Glyph.EXTERNAL, 12, ORANGE));
        }, () -> LinkBrowser.browse(url));
        return noStretch(b);
    }

    /**
     * Fixes a component's max height to its preferred height after layout - for rows whose
     * height depends on wrapped text (unknown until they've been given a width).
     */
    private static <T extends JComponent> T noStretchLater(T c)
    {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private void setTooltipDeep(JComponent c, String tip)
    {
        c.setToolTipText(tip);
        for (Component child : c.getComponents())
        {
            if (child instanceof JComponent)
            {
                setTooltipDeep((JComponent) child, tip);
            }
        }
    }

    // =====================================================================================
    // Formatting helpers
    // =====================================================================================

    private static final int[] COMBAT_DIFF_ANCHORS = {-10, -8, -5, -2, 0, 2, 5, 8, 10};
    private static final Color[] COMBAT_COLOR_ANCHORS = {
            new Color(0x00, 0xff, 0x00),
            new Color(0x40, 0xff, 0x00),
            new Color(0x80, 0xff, 0x00),
            new Color(0xc0, 0xff, 0x00),
            new Color(0xff, 0xff, 0x00),
            new Color(0xff, 0xb0, 0x00),
            new Color(0xff, 0x70, 0x00),
            new Color(0xff, 0x30, 0x00),
            new Color(0xff, 0x00, 0x00),
    };

    /** In-game combat level colouring: green when weaker than you, red when stronger. */
    private Color combatLevelColor(String levelStr)
    {
        if (playerCombatLevel <= 0 || levelStr == null)
        {
            return TEXT;
        }
        double sum = 0;
        int count = 0;
        for (String part : joinThousands(levelStr).split("[,/]"))
        {
            try
            {
                sum += Double.parseDouble(part.trim());
                count++;
            }
            catch (NumberFormatException ignored)
            {
            }
        }
        if (count == 0)
        {
            return TEXT;
        }
        double diff = (sum / count) - playerCombatLevel;
        int last = COMBAT_DIFF_ANCHORS.length - 1;
        if (diff <= COMBAT_DIFF_ANCHORS[0])
        {
            return COMBAT_COLOR_ANCHORS[0];
        }
        if (diff >= COMBAT_DIFF_ANCHORS[last])
        {
            return COMBAT_COLOR_ANCHORS[last];
        }
        for (int i = 0; i < last; i++)
        {
            int lo = COMBAT_DIFF_ANCHORS[i];
            int hi = COMBAT_DIFF_ANCHORS[i + 1];
            if (diff >= lo && diff <= hi)
            {
                return mix(COMBAT_COLOR_ANCHORS[i], COMBAT_COLOR_ANCHORS[i + 1], (diff - lo) / (double) (hi - lo));
            }
        }
        return COMBAT_COLOR_ANCHORS[4];
    }

    private Color dropLevelColor(ItemInfoClient.DropSource d)
    {
        if (d.level == null || !"combat".equalsIgnoreCase(d.dropType))
        {
            return TEXT_DIM;
        }
        return combatLevelColor(d.level);
    }

    private static String formatDropLevel(String level)
    {
        if (level == null)
        {
            return "";
        }
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        int count = 0;
        for (String part : joinThousands(level).split("[,/]"))
        {
            String t = part.trim();
            if (t.isEmpty())
            {
                continue;
            }
            try
            {
                int v = (int) Math.round(Double.parseDouble(t));
                min = Math.min(min, v);
                max = Math.max(max, v);
                count++;
            }
            catch (NumberFormatException ignored)
            {
            }
        }
        if (count <= 1)
        {
            return level.trim();
        }
        return min == max ? String.valueOf(min) : (min + "-" + max);
    }

    /**
     * "1,040" -> "1040", but leaves lists alone: "80, 100" and "80,100" are two levels.
     * A comma only counts as a thousands separator when the joined number is a believable
     * level (2,000 or less); nothing in the game goes higher.
     */
    static String joinThousands(String s)
    {
        if (s == null)
        {
            return null;
        }
        Matcher m = Pattern.compile("(?<![\\d,])(\\d{1,3}),(\\d{3})(?![\\d,])").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find())
        {
            int joined = Integer.parseInt(m.group(1) + m.group(2));
            m.appendReplacement(sb, joined <= 2000 ? String.valueOf(joined) : Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** The largest number in a text like "69 (melee), 79 (ranged)", or null if none. */
    static String largestNumber(String s)
    {
        if (s == null)
        {
            return null;
        }
        Matcher m = Pattern.compile("\\d+").matcher(joinThousands(s));
        long best = -1;
        while (m.find())
        {
            try
            {
                best = Math.max(best, Long.parseLong(m.group()));
            }
            catch (NumberFormatException ignored)
            {
            }
        }
        return best >= 0 ? formatGp(best) : null;
    }

    private static double levelValue(String level)
    {
        if (level == null)
        {
            return Double.MAX_VALUE;
        }
        Matcher m = Pattern.compile("\\d+(\\.\\d+)?").matcher(joinThousands(level));
        if (m.find())
        {
            try
            {
                return Double.parseDouble(m.group());
            }
            catch (NumberFormatException ignored)
            {
            }
        }
        return Double.MAX_VALUE;
    }

    /** "1-3" -> "1-3", "1000" -> "1,000", keeps notes like "(noted)". */
    /** "7" -> 7, "1,500" -> 1500; null for ranges, lists or anything with words. */
    static Long singleAmount(String qty)
    {
        String q = qty.replace(",", "").trim();
        if (!q.matches("\\d{1,12}"))
        {
            return null;
        }
        return Long.parseLong(q);
    }

    private static String formatQuantity(String raw)
    {
        if (raw == null || raw.trim().isEmpty())
        {
            return null;
        }
        String normalized = raw.replace('–', '-').replace('—', '-').trim();
        Matcher m = Pattern.compile("\\d{4,}").matcher(normalized);
        StringBuffer sb = new StringBuffer();
        while (m.find())
        {
            m.appendReplacement(sb, String.format(Locale.ROOT, "%,d", Long.parseLong(m.group())));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("\\s*-\\s*", "-").replace(";", ",")
                .replaceAll("(?i)\\s*\\((noted)\\)", " noted").trim();
    }

    private static String formatNumberString(String raw)
    {
        if (raw == null)
        {
            return "";
        }
        String digits = raw.trim().replace(",", "");
        if (digits.matches("-?\\d+"))
        {
            try
            {
                return String.format(Locale.ROOT, "%,d", Long.parseLong(digits));
            }
            catch (NumberFormatException ignored)
            {
            }
        }
        return raw.trim();
    }

    private static long parseLong(String raw, long fallback)
    {
        if (raw == null)
        {
            return fallback;
        }
        try
        {
            return Long.parseLong(raw.trim().replace(",", ""));
        }
        catch (NumberFormatException e)
        {
            return fallback;
        }
    }

    private static boolean isYesNo(String v)
    {
        return v != null && ("Yes".equalsIgnoreCase(v.trim()) || "No".equalsIgnoreCase(v.trim()));
    }

    private static Color yesNoColor(String v)
    {
        if (v == null)
        {
            return TEXT;
        }
        if ("Yes".equalsIgnoreCase(v.trim()))
        {
            return GREEN;
        }
        if ("No".equalsIgnoreCase(v.trim()))
        {
            return TEXT_DIM;
        }
        return TEXT;
    }

    /** Strips leftover wiki markup and footnotes from infobox values. */
    private static String cleanValue(String v)
    {
        String s = v.trim();
        s = s.replaceAll("(?i)\\s*<br\\s*/?>\\s*", ", ");
        s = s.replaceAll("<[^>]+>", "");
        s = s.replaceAll("\\[\\[(?:[^|\\]]*\\|)?([^\\]]*)\\]\\]", "$1");
        s = s.replaceAll("\\{\\{[^}]*\\}\\}", "");
        s = s.replaceAll("'{2,}", "");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&");
        // Release dates carry a link to the update post: "25 January 2005 (Update)".
        s = s.replaceAll("(?i)\\s*\\((?:update|updates)\\)", "");
        s = s.replaceAll("\\s+", " ").replaceAll("^[,\\s]+|[,\\s]+$", "").trim();
        return s;
    }

    private static String capitalize(String s)
    {
        if (s == null || s.isEmpty())
        {
            return s;
        }
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String escape(String s)
    {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String wikiUrl(String pageName)
    {
        String withUnderscores = pageName.replace(' ', '_');
        try
        {
            return "https://oldschool.runescape.wiki/w/" + java.net.URLEncoder.encode(withUnderscores, "UTF-8").replace("+", "%20");
        }
        catch (Exception e)
        {
            return "https://oldschool.runescape.wiki/w/" + withUnderscores;
        }
    }

    // =====================================================================================
    // Settings & listeners (called by the plugin)
    // =====================================================================================

    public void setBackButtonListener(Runnable listener)
    {
        this.backListener = listener;
    }

    public void setHomeListener(Runnable listener)
    {
        this.homeListener = listener;
    }

    public void setGraphRangeListener(Runnable listener)
    {
        this.graphRangeListener = listener;
    }

    public String getGraphRange()
    {
        return graphRange;
    }

    /** Clicking a monster / object / location in a "Dropped by" list: (name, level). */
    public void setDropRowClickListener(BiConsumer<String, String> listener)
    {
        this.sourceClickListener = listener;
    }

    /** Clicking an item anywhere (drop tables, contents, materials). */
    public void setItemClickListener(Consumer<String> listener)
    {
        this.itemClickListener = listener;
    }

    public void setPlayerCombatLevel(int level)
    {
        if (this.playerCombatLevel == level)
        {
            return;
        }
        this.playerCombatLevel = level;
        if (npcInfo != null && kind == Kind.NPC)
        {
            // The level colours and "Yours is ..." depend on it.
            updateHeroMeta();
            rebuildGlance();
        }
    }

    public void setShowTooltips(boolean show)
    {
        this.showTooltips = show;
    }

    public void setShowGrandExchangeTrends(boolean show)
    {
        this.showTrends = show;
        rebuildPriceCard();
    }

    /** Call after {@link QuickWikiUi#applyTheme}: rebuilds the home screen and repaints. */
    public void themeChanged()
    {
        JPanel previousHome = homeView;
        homeView = null;
        removeBodyView(previousHome);
        setBackground(BG);
        body.setBackground(BG);
        scroll.getViewport().setBackground(BG);
        scroll.setBackground(BG);
        if (!pageShown && !searching)
        {
            homeView = buildHomeView();
            setBody(homeView);
        }
        revalidate();
        repaint();
    }

    public void setPluginIcon(BufferedImage image)
    {
        this.pluginIcon = image;
        removeBodyView(homeView);
        this.homeView = null;
    }

    public void setCoinIcon(BufferedImage image)
    {
        coinIcon = spriteIcon(image);
    }

    public void setHighAlchIcon(BufferedImage image)
    {
        highAlchIcon = spriteIcon(image);
    }

    public void setLowAlchIcon(BufferedImage image)
    {
        lowAlchIcon = spriteIcon(image);
    }

    public void setMaxHitIcon(BufferedImage image)
    {
        maxHitIcon = spriteIcon(image);
    }

    public void setPoisonIcon(BufferedImage image)
    {
        poisonIcon = spriteIcon(image);
    }

    public void setQuestIcon(BufferedImage image)
    {
        questIcon = spriteIcon(image);
    }

    public void setNoteIcon(BufferedImage image)
    {
        noteIcon = spriteIcon(image);
    }

    public void setAggressiveIcon(BufferedImage image)
    {
        aggressiveIcon = spriteIcon(image);
    }

    public void setMemberIcon(BufferedImage image)
    {
        memberIcon = spriteIcon(image);
    }

    public void setF2pIcon(BufferedImage image)
    {
        f2pIcon = spriteIcon(image);
    }

    public void setTradeableIcon(BufferedImage image)
    {
        tradeableIcon = spriteIcon(image);
    }

    public void setEquipableIcon(BufferedImage image)
    {
        equipableIcon = spriteIcon(image);
    }

    public void setYesIcon(BufferedImage image)
    {
        yesIcon = spriteIcon(image);
    }

    public void setNoIcon(BufferedImage image)
    {
        noIcon = spriteIcon(image);
    }

    private Icon coinIcon()
    {
        return coinIcon != null ? coinIcon : glyph(Glyph.COIN, 14, GOLD);
    }

    private static Icon spriteIcon(BufferedImage image)
    {
        if (image == null || isBlank(image))
        {
            return null;
        }
        return fitIcon(image, 16, 16);
    }

    private static boolean isBlank(BufferedImage image)
    {
        for (int y = 0; y < image.getHeight(); y++)
        {
            for (int x = 0; x < image.getWidth(); x++)
            {
                if ((image.getRGB(x, y) >>> 24) != 0)
                {
                    return false;
                }
            }
        }
        return true;
    }

    // =====================================================================================
    // Small custom components
    // =====================================================================================

    /** The scrolling content column: tracks the viewport width so text wraps to fit. */
    private static final class ScrollColumn extends JPanel implements Scrollable
    {
        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setPaint(stone(BG));
            g2.fillRect(0, 0, getWidth(), getHeight());
            g2.dispose();
        }

        @Override
        public Dimension getPreferredScrollableViewportSize()
        {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction)
        {
            return 18;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction)
        {
            return Math.max(18, visibleRect.height - 40);
        }

        @Override
        public boolean getScrollableTracksViewportWidth()
        {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight()
        {
            Container parent = getParent();
            return parent instanceof JViewport && parent.getHeight() > getPreferredSize().height;
        }
    }

    /** Icon button in the header (Back / Home / Wiki). */
    private static final class NavButton extends RoundedPanel
    {
        private final JLabel label = new JLabel();
        private final Glyph glyph;
        private boolean enabledLook = true;
        private boolean hover;
        private Runnable onClick;

        NavButton(Glyph glyph, String tooltip)
        {
            super(new BorderLayout(), SURFACE, null, 3);
            stone(false);
            this.glyph = glyph;
            setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 5));
            label.setFont(small());
            label.setUI(ShadowLabelUI.INSTANCE);
            label.setIconTextGap(4);
            label.setHorizontalTextPosition(SwingConstants.LEFT);
            add(label, BorderLayout.CENTER);
            setToolTipText(tooltip);
            label.setToolTipText(tooltip);
            restyle();
            interactive(this, () ->
            {
                hover = true;
                restyle();
            }, () ->
            {
                hover = false;
                restyle();
            }, () ->
            {
                if (enabledLook && onClick != null)
                {
                    onClick.run();
                }
            });
        }

        void setLabel(String text)
        {
            label.setText(text);
        }

        void onClick(Runnable r)
        {
            this.onClick = r;
        }

        void setEnabledLook(boolean enabled)
        {
            this.enabledLook = enabled;
            restyle();
        }

        private void restyle()
        {
            Color c = !enabledLook ? shade(TEXT_FAINT, -40) : hover ? LINK_HOVER : ORANGE;
            label.setForeground(c);
            label.setIcon(glyph(glyph, 14, c));
            setFill(enabledLook && hover ? SURFACE_HOVER : !enabledLook ? SURFACE_ALT : SURFACE);
            setCursor(Cursor.getPredefinedCursor(enabledLook ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
        }
    }

    /** Overview / Sources / Stats. */
    private final class TabStrip extends JPanel
    {
        private final Map<String, TabButton> buttons = new LinkedHashMap<>();

        TabStrip()
        {
            setLayout(new GridLayout(1, 0, 3, 0));
            setOpaque(false);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setTabs(false);
        }

        void setTabs(boolean withStats)
        {
            Map<String, String> badges = new HashMap<>();
            for (Map.Entry<String, TabButton> e : buttons.entrySet())
            {
                badges.put(e.getKey(), e.getValue().badge);
            }
            removeAll();
            buttons.clear();
            addTab(TAB_OVERVIEW, "Overview");
            addTab(TAB_SOURCES, "Sources");
            if (withStats)
            {
                addTab(TAB_STATS, "Stats");
            }
            for (Map.Entry<String, String> e : badges.entrySet())
            {
                TabButton b = buttons.get(e.getKey());
                if (b != null)
                {
                    b.badge = e.getValue();
                }
            }
            revalidate();
            repaint();
        }

        private void addTab(String key, String title)
        {
            TabButton b = new TabButton(key, title);
            buttons.put(key, b);
            add(b);
        }

        void setActive(String key)
        {
            for (TabButton b : buttons.values())
            {
                b.active = b.key.equals(key);
                b.repaint();
            }
        }

        void setBadge(String key, String badge)
        {
            TabButton b = buttons.get(key);
            if (b != null)
            {
                b.badge = badge;
                b.setToolTipText(showTooltips && badge != null ? b.title + ": " + badge : null);
                b.repaint();
            }
        }
    }

    private final class TabButton extends JComponent
    {
        final String key;
        final String title;
        String badge;
        boolean active;
        boolean hover;

        TabButton(String key, String title)
        {
            this.key = key;
            this.title = title;
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter()
            {
                @Override
                public void mousePressed(MouseEvent e)
                {
                    selectTab(key);
                }

                @Override
                public void mouseEntered(MouseEvent e)
                {
                    hover = true;
                    repaint();
                }

                @Override
                public void mouseExited(MouseEvent e)
                {
                    hover = false;
                    repaint();
                }
            });
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(60, 26);
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            int w = getWidth();
            int h = getHeight();
            // Stone tab like the game's side-panel tabs: rounded top corners, open at the
            // bottom, and the open tab glows red and sits a little taller than the others.
            int top = active ? 0 : 3;
            java.awt.geom.Path2D shape = new java.awt.geom.Path2D.Float();
            int r = 5;
            shape.moveTo(0, h);
            shape.lineTo(0, top + r);
            shape.quadTo(0, top, r, top);
            shape.lineTo(w - r, top);
            shape.quadTo(w, top, w, top + r);
            shape.lineTo(w, h);
            shape.closePath();
            Graphics2D clip = (Graphics2D) g2.create();
            clip.clip(shape);
            Color base = active ? TAB_ACTIVE : hover ? SURFACE_HOVER : shade(SURFACE, -8);
            clip.setPaint(stone(base));
            clip.fillRect(0, 0, w, h);
            if (active)
            {
                clip.setPaint(new GradientPaint(0, 0, new Color(255, 140, 70, 70), 0, h, new Color(255, 120, 60, 0)));
                clip.fillRect(0, 0, w, h);
            }
            clip.dispose();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(OUTLINE);
            g2.draw(shape);
            g2.setColor(active ? shade(TAB_ACTIVE, 45) : shade(base, 26));
            g2.drawLine(r, top + 1, w - r, top + 1);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            // Just the title, centred. Counts live on each section's own header, where there's
            // room for them, so the tab never overflows.
            Font f = active ? bold() : regular();
            g2.setFont(f);
            FontMetrics fm = g2.getFontMetrics();
            String text = title;
            if (fm.stringWidth(text) > w - 6)
            {
                g2.setFont(regular());
                fm = g2.getFontMetrics();
            }
            int x = Math.max(3, (w - fm.stringWidth(text)) / 2);
            int baseline = (h + fm.getAscent() - fm.getDescent()) / 2;
            shadowText(g2, text, x, baseline, active ? Color.WHITE : hover ? TEXT : TEXT_DIM);
            g2.dispose();
        }
    }

    /** Compact segmented control: chart ranges, table sort. */
    private static final class Segmented extends JComponent
    {
        private final String[] options;
        private String selected;
        private int hover = -1;

        Segmented(String[] options, String selected, Consumer<String> onPick)
        {
            this.options = options;
            this.selected = selected;
            setFont(regular());
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter()
            {
                @Override
                public void mousePressed(MouseEvent e)
                {
                    int i = indexAt(e.getX());
                    if (i >= 0 && !options[i].equals(Segmented.this.selected))
                    {
                        Segmented.this.selected = options[i];
                        repaint();
                        onPick.accept(options[i]);
                    }
                }

                @Override
                public void mouseExited(MouseEvent e)
                {
                    hover = -1;
                    repaint();
                }
            });
            addMouseMotionListener(new java.awt.event.MouseMotionAdapter()
            {
                @Override
                public void mouseMoved(MouseEvent e)
                {
                    int i = indexAt(e.getX());
                    if (i != hover)
                    {
                        hover = i;
                        repaint();
                    }
                }
            });
        }

        private int segWidth(int i)
        {
            return getFontMetrics(getFont()).stringWidth(options[i]) + 14;
        }

        private int indexAt(int x)
        {
            int cx = 0;
            for (int i = 0; i < options.length; i++)
            {
                int w = segWidth(i);
                if (x >= cx && x < cx + w)
                {
                    return i;
                }
                cx += w;
            }
            return -1;
        }

        @Override
        public Dimension getPreferredSize()
        {
            int w = 0;
            for (int i = 0; i < options.length; i++)
            {
                w += segWidth(i);
            }
            return new Dimension(w + 2, getFontMetrics(getFont()).getAscent() + 10);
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
            int y0 = (getHeight() - d.height) / 2;
            Graphics2D base = (Graphics2D) g2.create();
            base.translate(0, y0);
            paintStone(base, d.width, d.height, WELL, true, false);
            base.dispose();
            FontMetrics fm = g2.getFontMetrics(getFont());
            g2.setFont(getFont());
            int x = 0;
            for (int i = 0; i < options.length; i++)
            {
                int w = segWidth(i);
                boolean on = options[i].equals(selected);
                if (on)
                {
                    Graphics2D seg = (Graphics2D) g2.create();
                    seg.translate(x + 1, y0 + 1);
                    paintStone(seg, w - 2, d.height - 2, TAB_ACTIVE, false, false);
                    seg.dispose();
                }
                shadowText(g2, options[i], x + 7, y0 + (d.height + fm.getAscent() - fm.getDescent()) / 2,
                        on ? Color.WHITE : i == hover ? ORANGE : TEXT);
                x += w;
            }
            g2.dispose();
        }
    }

    /** Text field with a search icon and placeholder. */
    private static final class FilterField extends JTextField
    {
        private final String placeholder;

        FilterField(String placeholder)
        {
            this.placeholder = placeholder;
            setFont(small());
            setForeground(TEXT);
            setCaretColor(TEXT);
            setBackground(SURFACE_ALT);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(4, 22, 4, 6));
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            paintStone(g2, getWidth(), getHeight(), WELL, true, false);
            if (isFocusOwner())
            {
                g2.setColor(alpha(ORANGE, 110));
                g2.drawRect(1, 1, getWidth() - 3, getHeight() - 3);
            }
            Icon mag = searchIcon != null ? searchIcon : glyph(Glyph.SEARCH, 12, TEXT_FAINT);
            mag.paintIcon(this, g2, 5 + (12 - mag.getIconWidth()) / 2, (getHeight() - mag.getIconHeight()) / 2);
            g2.dispose();
            super.paintComponent(g);
            if (getText().isEmpty() && !isFocusOwner())
            {
                Graphics2D g3 = (Graphics2D) g.create();
                g3.setFont(getFont());
                FontMetrics fm = g3.getFontMetrics();
                shadowText(g3, placeholder, 22, (getHeight() + fm.getAscent() - fm.getDescent()) / 2, TEXT_FAINT);
                g3.dispose();
            }
        }
    }

    /** A row with a thin rarity-coloured bar down its left edge. */
    private static final class AccentRow extends RoundedPanel
    {
        private final Color accent;

        AccentRow(Color accent, Color fill)
        {
            super(new BorderLayout(), fill, null, 6);
            this.accent = accent;
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(accent);
            g2.fill(new RoundRectangle2D.Float(2, 5, 3, Math.max(4, getHeight() - 10), 3, 3));
            g2.dispose();
        }
    }

    /** A 1px horizontal line, vertically centred. */
    private static final class Rule extends JComponent
    {
        private final Color color;

        Rule(Color color)
        {
            this.color = color;
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(10, 10);
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            g.setColor(OUTLINE);
            g.fillRect(0, getHeight() / 2 + 1, getWidth(), 1);
            g.setColor(color);
            g.fillRect(0, getHeight() / 2, getWidth(), 1);
        }
    }

    /** A carved divider: a dark groove with a light edge under it (as a top or bottom border). */
    private static final class DoubleRule implements javax.swing.border.Border
    {
        private final boolean top;

        DoubleRule()
        {
            this(false);
        }

        DoubleRule(boolean top)
        {
            this.top = top;
        }

        @Override
        public void paintBorder(Component c, Graphics g, int x, int y, int width, int height)
        {
            int yy = top ? y : y + height - 2;
            g.setColor(new Color(0, 0, 0, 120));
            g.fillRect(x, yy, width, 1);
            g.setColor(new Color(255, 230, 180, 22));
            g.fillRect(x, yy + 1, width, 1);
        }

        @Override
        public Insets getBorderInsets(Component c)
        {
            return top ? new Insets(2, 0, 0, 0) : new Insets(0, 0, 2, 0);
        }

        @Override
        public boolean isBorderOpaque()
        {
            return false;
        }
    }

    /** Placeholder bars shown while a section loads. */
    private static final class Skeleton extends JComponent
    {
        private final int lines;

        Skeleton(int lines)
        {
            this.lines = lines;
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(100, lines * 16);
        }

        @Override
        public Dimension getMaximumSize()
        {
            return new Dimension(Integer.MAX_VALUE, lines * 16);
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double[] widths = {0.92, 0.74, 0.85, 0.6, 0.8};
            for (int i = 0; i < lines; i++)
            {
                int w = (int) (getWidth() * widths[i % widths.length]);
                g2.setColor(alpha(Color.WHITE, 12));
                g2.fill(new RoundRectangle2D.Float(0, i * 16 + 3, w, 9, 9, 9));
            }
            g2.dispose();
        }
    }

    /** A small spinning arc, animated only while it's on screen. */
    private static final class Spinner implements Icon
    {
        private static final int SIZE = 14;

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.setColor(alpha(Color.WHITE, 30));
            g2.drawOval(x + 1, y + 1, SIZE - 3, SIZE - 3);
            g2.setColor(ORANGE);
            int angle = (int) ((System.currentTimeMillis() / 3) % 360);
            g2.drawArc(x + 1, y + 1, SIZE - 3, SIZE - 3, -angle, 100);
            g2.dispose();
            if (c != null && c.isShowing())
            {
                javax.swing.Timer t = new javax.swing.Timer(40, e -> c.repaint());
                t.setRepeats(false);
                t.start();
            }
        }

        @Override
        public int getIconWidth()
        {
            return SIZE;
        }

        @Override
        public int getIconHeight()
        {
            return SIZE;
        }
    }

    /** Price change for each range in one tidy row. */
    private final class ChangeStrip extends JComponent
    {
        private final String[] labels = {"1D", "1W", "1M", "1Y"};
        private final Double[] values;

        ChangeStrip(ItemInfoClient.Market m)
        {
            values = new Double[]{m.change1D, m.change1W, m.change1M, m.change1Y};
            setAlignmentX(Component.LEFT_ALIGNMENT);
            if (showTooltips)
            {
                setToolTipText("Price change over the past day, week, month and year");
            }
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(100, 40);
        }

        @Override
        public Dimension getMaximumSize()
        {
            return new Dimension(Integer.MAX_VALUE, 40);
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            paintStone(g2, w, h, SURFACE_ALT, true, false);
            int cell = w / labels.length;
            Font capFont = small();
            Font valFont = regular();
            FontMetrics cfm = g2.getFontMetrics(capFont);
            FontMetrics vfm = g2.getFontMetrics(valFont);
            for (int i = 0; i < labels.length; i++)
            {
                int cx = i * cell;
                if (i > 0)
                {
                    g2.setColor(HAIRLINE);
                    g2.fillRect(cx, 6, 1, h - 12);
                }
                g2.setFont(capFont);
                shadowText(g2, labels[i], cx + (cell - cfm.stringWidth(labels[i])) / 2, 4 + cfm.getAscent(),
                        labels[i].equals(graphRange) ? ORANGE : TEXT_DIM);

                Double v = values[i];
                String text = v == null ? "-" : String.format(Locale.ROOT, "%.1f%%", Math.abs(v));
                Color c = v == null ? TEXT_FAINT : v > 0.05 ? GREEN : v < -0.05 ? RED : TEXT_DIM;
                g2.setFont(valFont);
                int tw = vfm.stringWidth(text) + (v != null ? 9 : 0);
                int tx = cx + (cell - tw) / 2;
                int ty = h - 5;
                if (v != null)
                {
                    Path2D tri = new Path2D.Float();
                    int top = ty - vfm.getAscent() + 3;
                    if (v >= 0)
                    {
                        tri.moveTo(tx, top + 6);
                        tri.lineTo(tx + 6, top + 6);
                        tri.lineTo(tx + 3, top + 1);
                    }
                    else
                    {
                        tri.moveTo(tx, top + 1);
                        tri.lineTo(tx + 6, top + 1);
                        tri.lineTo(tx + 3, top + 6);
                    }
                    tri.closePath();
                    g2.setColor(SHADOW);
                    g2.translate(1, 1);
                    g2.fill(tri);
                    g2.translate(-1, -1);
                    g2.setColor(c);
                    g2.fill(tri);
                    tx += 9;
                }
                shadowText(g2, text, tx, ty, c);
            }
            g2.dispose();
        }
    }

    /**
     * Price history chart: a price scale with gridlines, dates along the bottom, volume bars,
     * the average as a dashed line, marked high and low points, a tag on the latest price, and
     * a hover read-out with date, price, change since the start of the range and volume.
     */
    private static final class PriceChart extends JComponent
    {
        private static final Color LINE = new Color(255, 178, 56);
        private static final Color UP = new Color(80, 230, 80);
        private static final Color DOWN = new Color(255, 76, 56);
        private static final int PRICE_H = 132;
        private static final int VOLUME_H = 26;
        private static final int AXIS_H = 17;
        private static final int SCALE_W = 42;

        /**
         * Price-scale numbers kept to about five characters so they always fit beside the
         * chart: 660,600 -> "661K", 66,100 -> "66.1K", 1,360,000,000 -> "1.36B".
         */
        static String scaleLabel(long v)
        {
            long a = Math.abs(v);
            if (a >= 1_000_000)
            {
                return compactGp(v);
            }
            if (a >= 999_500)
            {
                return compactGp(1_000_000L * Long.signum(v));
            }
            if (a >= 100_000)
            {
                return Math.round(v / 1000d) + "K";
            }
            if (a >= 10_000)
            {
                String t = String.format(Locale.ROOT, "%.1f", v / 1000d);
                return (t.endsWith(".0") ? t.substring(0, t.length() - 2) : t) + "K";
            }
            return String.format(Locale.ROOT, "%,d", v);
        }
        private List<Long> data;
        private List<Long> times;
        private List<Long> volumes;
        private int hover = -1;

        PriceChart()
        {
            setAlignmentX(Component.LEFT_ALIGNMENT);
            addMouseMotionListener(new java.awt.event.MouseMotionAdapter()
            {
                @Override
                public void mouseMoved(MouseEvent e)
                {
                    int h = indexAt(e.getX());
                    if (h != hover)
                    {
                        hover = h;
                        repaint();
                    }
                }
            });
            addMouseListener(new MouseAdapter()
            {
                @Override
                public void mouseExited(MouseEvent e)
                {
                    hover = -1;
                    repaint();
                }
            });
        }

        void setData(List<Long> data, List<Long> times, List<Long> volumes)
        {
            this.data = data;
            this.times = times;
            this.volumes = volumes;
            this.hover = -1;
            repaint();
        }

        private int plotWidth()
        {
            return Math.max(10, getWidth() - SCALE_W);
        }

        private int xAt(int i, int n)
        {
            return 2 + (int) Math.round((double) i / Math.max(1, n - 1) * (plotWidth() - 5));
        }

        private int indexAt(int px)
        {
            if (data == null || data.size() < 2)
            {
                return -1;
            }
            int n = data.size();
            int idx = (int) Math.round((double) (px - 2) / Math.max(1, plotWidth() - 5) * (n - 1));
            return Math.max(0, Math.min(n - 1, idx));
        }

        @Override
        public Dimension getPreferredSize()
        {
            return new Dimension(100, PRICE_H + VOLUME_H + AXIS_H + 4);
        }

        @Override
        public Dimension getMaximumSize()
        {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        private String dateText(long epochSeconds, String pattern)
        {
            return new java.text.SimpleDateFormat(pattern, Locale.ENGLISH).format(new java.util.Date(epochSeconds * 1000L));
        }

        private String axisPattern()
        {
            long span = times != null && times.size() >= 2 ? times.get(times.size() - 1) - times.get(0) : 0;
            if (span <= 36 * 3600)
            {
                return "HH:mm";
            }
            if (span <= 200L * 24 * 3600)
            {
                return "d MMM";
            }
            return "MMM yy";
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            if (data == null || data.size() < 2)
            {
                return;
            }
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int pw = plotWidth();
            int n = data.size();
            Font f = regular();
            g2.setFont(f);
            FontMetrics fm = g2.getFontMetrics();

            long min = Long.MAX_VALUE;
            long max = Long.MIN_VALUE;
            long sum = 0;
            int minI = 0;
            int maxI = 0;
            for (int i = 0; i < n; i++)
            {
                long v = data.get(i);
                sum += v;
                if (v < min)
                {
                    min = v;
                    minI = i;
                }
                if (v > max)
                {
                    max = v;
                    maxI = i;
                }
            }
            long avg = sum / n;
            // A little headroom so the line never touches the frame.
            long pad = Math.max(1, (max - min) / 8);
            long lo = Math.max(0, min - pad);
            long hi = max + pad;
            double range = Math.max(1L, hi - lo);

            int top = 6;
            int bottom = PRICE_H - 6;
            int volTop = PRICE_H + 4;
            int volBottom = PRICE_H + VOLUME_H;

            // Sunken well behind the whole chart.
            Graphics2D well = (Graphics2D) g2.create();
            paintStone(well, pw, volBottom + 2, WELL, true, false);
            well.dispose();

            // Where the latest-price tag will sit, so scale labels can step out of its way.
            int lastY = (int) Math.round(bottom - (data.get(n - 1) - lo) / range * (bottom - top));
            int tagTop = Math.max(top, Math.min(bottom - fm.getAscent(), lastY - (fm.getAscent() + 3) / 2));

            // Price scale: four gridlines with values on the right.
            for (int k = 0; k <= 3; k++)
            {
                long v = lo + Math.round(range * (3 - k) / 3.0);
                int y = top + (bottom - top) * k / 3;
                int labelTop = Math.min(PRICE_H, y + fm.getAscent() / 2) - fm.getAscent();
                boolean coveredByTag = Math.abs(labelTop - tagTop) < fm.getAscent() + 3;
                g2.setColor(HAIRLINE);
                for (int x = 3; x < pw - 3; x += 4)
                {
                    g2.fillRect(x, y, 2, 1);
                }
                if (!coveredByTag)
                {
                    shadowText(g2, scaleLabel(v), pw + 4, Math.min(PRICE_H, y + fm.getAscent() / 2), TEXT_DIM);
                }
            }

            int[] xs = new int[n];
            int[] ys = new int[n];
            for (int i = 0; i < n; i++)
            {
                xs[i] = xAt(i, n);
                ys[i] = (int) Math.round(bottom - (data.get(i) - lo) / range * (bottom - top));
            }

            // Volume bars, scaled to the busiest period.
            if (volumes != null && volumes.size() == n)
            {
                long vmax = 1;
                for (Long v : volumes)
                {
                    vmax = Math.max(vmax, v != null ? v : 0);
                }
                int barW = Math.max(1, (pw - 6) / n - 1);
                for (int i = 0; i < n; i++)
                {
                    long v = volumes.get(i) != null ? volumes.get(i) : 0;
                    int bh = (int) Math.round((double) v / vmax * (volBottom - volTop - 2));
                    if (bh <= 0)
                    {
                        continue;
                    }
                    boolean rising = i == 0 || data.get(i) >= data.get(i - 1);
                    g2.setColor(alpha(rising ? UP : DOWN, i == hover ? 230 : 140));
                    g2.fillRect(xs[i] - barW / 2, volBottom - bh, barW, bh);
                }
                g2.setColor(HAIRLINE);
                g2.fillRect(2, volTop - 2, pw - 4, 1);
            }

            // Average price as a dashed line.
            int avgY = (int) Math.round(bottom - (avg - lo) / range * (bottom - top));
            g2.setColor(alpha(TEXT_DIM, 120));
            g2.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{3f, 3f}, 0f));
            g2.drawLine(3, avgY, pw - 4, avgY);

            // Filled area and the price line.
            Path2D area = new Path2D.Float();
            area.moveTo(xs[0], bottom);
            for (int i = 0; i < n; i++)
            {
                area.lineTo(xs[i], ys[i]);
            }
            area.lineTo(xs[n - 1], bottom);
            area.closePath();
            g2.setPaint(new GradientPaint(0, top, alpha(LINE, 80), 0, bottom, alpha(LINE, 0)));
            g2.fill(area);

            Path2D line = new Path2D.Float();
            line.moveTo(xs[0], ys[0]);
            for (int i = 1; i < n; i++)
            {
                line.lineTo(xs[i], ys[i]);
            }
            g2.setColor(new Color(0, 0, 0, 110));
            g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            Graphics2D sh = (Graphics2D) g2.create();
            sh.translate(0, 1);
            sh.draw(line);
            sh.dispose();
            g2.setColor(LINE);
            g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.draw(line);

            // High and low points.
            marker(g2, xs[maxI], ys[maxI], UP);
            marker(g2, xs[minI], ys[minI], DOWN);

            // Latest price: a dot and a tag on the scale.
            int lx = xs[n - 1];
            int ly = ys[n - 1];
            g2.setColor(alpha(LINE, 70));
            g2.fillOval(lx - 5, ly - 5, 10, 10);
            g2.setColor(LINE);
            g2.fillOval(lx - 2, ly - 2, 5, 5);
            String last = scaleLabel(data.get(n - 1));
            int tagW = fm.stringWidth(last) + 6;
            int tagY = Math.max(top, Math.min(bottom - fm.getAscent(), ly - (fm.getAscent() + 3) / 2));
            g2.setColor(LINE);
            g2.fill(new RoundRectangle2D.Float(w - tagW, tagY, tagW, fm.getAscent() + 3, 4, 4));
            g2.setColor(OUTLINE);
            g2.drawString(last, w - tagW + 3, tagY + fm.getAscent());

            // Dates along the bottom: start, middle, end.
            if (times != null && times.size() == n)
            {
                String pattern = axisPattern();
                int[] idx = {0, (n - 1) / 2, n - 1};
                for (int k = 0; k < idx.length; k++)
                {
                    String t = dateText(times.get(idx[k]), pattern);
                    int tw = fm.stringWidth(t);
                    int tx = k == 0 ? 2 : k == 1 ? xs[idx[k]] - tw / 2 : pw - tw - 2;
                    shadowText(g2, t, tx, volBottom + 2 + fm.getAscent(), TEXT_DIM);
                }
            }

            if (hover >= 0 && hover < n)
            {
                paintHover(g2, fm, xs, ys, n, volBottom);
            }
            g2.dispose();
        }

        private void marker(Graphics2D g2, int x, int y, Color c)
        {
            g2.setColor(OUTLINE);
            g2.fillOval(x - 3, y - 3, 7, 7);
            g2.setColor(c);
            g2.fillOval(x - 2, y - 2, 5, 5);
        }

        private void paintHover(Graphics2D g2, FontMetrics fm, int[] xs, int[] ys, int n, int volBottom)
        {
            int hx = xs[hover];
            int hy = ys[hover];
            g2.setStroke(new BasicStroke(1f));
            g2.setColor(alpha(Color.WHITE, 70));
            g2.drawLine(hx, 2, hx, volBottom);
            g2.setColor(alpha(Color.WHITE, 35));
            g2.drawLine(2, hy, plotWidth() - 3, hy);
            g2.setColor(OUTLINE);
            g2.fillOval(hx - 4, hy - 4, 9, 9);
            g2.setColor(LINE);
            g2.fillOval(hx - 3, hy - 3, 7, 7);

            long price = data.get(hover);
            double change = data.get(0) > 0 ? (price - data.get(0)) * 100.0 / data.get(0) : 0;
            String l1 = formatGp(price) + " gp";
            String l2 = String.format(Locale.ROOT, "%+.1f%% in range", change);
            String l3 = times != null && hover < times.size()
                    ? dateText(times.get(hover), axisPattern().equals("HH:mm") ? "d MMM, HH:mm" : "EEE d MMM yyyy") : null;
            String l4 = volumes != null && hover < volumes.size() && volumes.get(hover) != null && volumes.get(hover) > 0
                    ? "Volume " + compactGp(volumes.get(hover)) : null;
            List<String> lines = new ArrayList<>();
            if (l3 != null)
            {
                lines.add(l3);
            }
            lines.add(l1);
            lines.add(l2);
            if (l4 != null)
            {
                lines.add(l4);
            }
            int lh = fm.getAscent() + 2;
            int bw = 0;
            for (String s : lines)
            {
                bw = Math.max(bw, fm.stringWidth(s));
            }
            bw += 10;
            int bh = lh * lines.size() + 6;
            int bx = hx + 8 + bw < getWidth() ? hx + 8 : hx - 8 - bw;
            // Never let the box run off either side of the chart.
            bx = Math.max(2, Math.min(bx, getWidth() - bw - 2));
            int by = Math.max(2, Math.min(PRICE_H - bh, hy - bh / 2));
            g2.setColor(new Color(14, 12, 10, 240));
            g2.fill(new RoundRectangle2D.Float(bx, by, bw, bh, 6, 6));
            g2.setColor(BRONZE);
            g2.draw(new RoundRectangle2D.Float(bx + 0.5f, by + 0.5f, bw - 1, bh - 1, 6, 6));
            int y = by + 3 + fm.getAscent();
            for (String s : lines)
            {
                Color c = s == l1 ? GOLD : s == l2 ? (change >= 0 ? UP : DOWN) : s == l3 ? TEXT : TEXT_DIM;
                shadowText(g2, s, bx + 5, y, c);
                y += lh;
            }
        }
    }
}
