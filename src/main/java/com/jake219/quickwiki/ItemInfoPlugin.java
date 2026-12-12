package com.jake219.quickwiki;

import com.google.inject.Provides;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.MenuAction;
import net.runelite.api.MenuEntry;
import net.runelite.api.NPC;
import net.runelite.api.Skill;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.events.MenuEntryAdded;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SkillIconManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.KeyManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.AsyncBufferedImage;
import net.runelite.client.util.ImageUtil;

@Slf4j
@PluginDescriptor(
        name = "Quick Wiki",
        description = "Right-click any item, NPC, or object to view its wiki info, price, and stats in a compact panel",
        tags = {"item", "wiki", "prices", "npc", "object"}
)
public class ItemInfoPlugin extends Plugin
{
    private static final int COINS_ITEM_ID = ItemID.COINS;
    private static final int HISTORY_LIMIT = 40;
    private static final int ICON_LOOKUPS_IN_FLIGHT = 4;
    private static final int ITEM_ICON_BATCH_SIZE = 4;

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ClientToolbar clientToolbar;

    @Inject
    private ItemManager itemManager;

    @Inject
    private ItemInfoClient itemInfoClient;

    @Inject
    private SkillIconManager skillIconManager;

    @Inject
    private SpriteManager spriteManager;

    @Inject
    private ItemInfoConfig config;

    @Inject
    private KeyManager keyManager;

    @Provides
    ItemInfoConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(ItemInfoConfig.class);
    }

    private ItemInfoPanel panel;
    private NavigationButton navButton;

    private volatile boolean hotkeyHeld = false;

    private String lastExamineCategory;
    private String lastExamineName;
    private int lastExamineMenuIdentifier;
    private int lastExamineItemId;
    private int lastExamineTick = -1;

    private final KeyListener hotkeyListener = new KeyListener()
    {
        @Override
        public void keyTyped(KeyEvent e)
        {
        }

        @Override
        public void keyPressed(KeyEvent e)
        {
            if (config.enableHotkey() && config.hotkey().matches(e))
            {
                hotkeyHeld = true;
            }
        }

        @Override
        public void keyReleased(KeyEvent e)
        {
            if (config.hotkey().matches(e))
            {
                hotkeyHeld = false;
            }
        }
    };

    // ------------------------------------------------------------------------------------
    // Navigation history
    //
    // Every page you open is a Page. Opening a new one pushes the current page (and the tab
    // you were on) onto the back stack, so Back walks through exactly the pages you visited,
    // one step at a time - not straight back to wherever you started.
    // All history state is only touched on the Swing thread.
    // ------------------------------------------------------------------------------------

    private enum Category
    {
        ITEM, NPC, OBJECT
    }

    private static final class Page
    {
        final Category category;
        String name;
        int gameId;
        final int combatLevel;
        String tab;

        Page(Category category, String name, int gameId, int combatLevel)
        {
            this.category = category;
            this.name = name;
            this.gameId = gameId;
            this.combatLevel = combatLevel;
        }
    }

    private final Deque<Page> backStack = new ArrayDeque<>();
    private Page currentPage;

    private final AtomicInteger navigationGeneration = new AtomicInteger(0);

    /** Your combat level, kept up to date so pages colour monster levels from the start. */
    private volatile int playerCombatLevel = -1;

    private int currentMarketItemId = -1;
    private String currentMarketItemName;

    private final Map<String, Integer> resolvedItemIdCache = new ConcurrentHashMap<>();

    /**
     * Item sprites used as icons around the panel, picked to match what they label.
     * Key -> {item id, quantity}. Quantity matters for stackables: it picks the pile size.
     */
    private static final Object[][] THEME_ICONS = {
            {"members", ItemID.OSRS_BOND, 1},
            {"equipable", ItemID.RUNE_FULL_HELM, 1},
            {"stackable", ItemID.FEATHER, 100},
            {"noteable", ItemID.Cert.LOGS, 1},
            {"quest", ItemID.SKILLCAPE_QP, 1},
            {"slayer", ItemID.SLAYER_HELM, 1},
            {"melee", ItemID.RUNE_SCIMITAR, 1},
            {"magic", ItemID.FIRERUNE, 100},
            {"ranged", ItemID.SHORTBOW, 1},
            {"hammer", ItemID.HAMMER, 1},
            {"bones", ItemID.BONES, 1},
            {"coins", ItemID.COINS, 10000},
            {"casket", ItemID.CASKET, 1},
            {"gem", ItemID.UNCUT_DIAMOND, 1},
            {"skull", ItemID.SKULL, 1},
            {"hourglass", ItemID.RD_HOURGLASS, 1},
            {"longbow", ItemID.LONGBOW, 1},
            {"rune-fire", ItemID.FIRERUNE, 1},
            {"rune-water", ItemID.WATERRUNE, 1},
            {"rune-air", ItemID.AIRRUNE, 1},
            {"rune-earth", ItemID.EARTHRUNE, 1},
    };

    /**
     * Game interface sprites used as icons: world map symbols players already know
     * (general store, anvil, combat, gem shop, quest start), the GE's own icons and the
     * weight icon from the Equipment Stats screen.
     */
    private static final Object[][] THEME_SPRITES = {
            {"map-shop", SpriteID.Mapfunction.GENERAL_STORE},
            {"map-anvil", SpriteID.Mapfunction.ANVIL},
            {"combat", SpriteID.SideIcons.COMBAT},
            // Hitmark._1 is the red damage hitsplat (no named constant for it).
            {"hit-red", SpriteID.Hitmark._1},
            {"hit-poison", SpriteID.Hitmark.HITSPLAT_GREEN_POISON},
            {"hit-venom", SpriteID.Hitmark.HITSPLAT_DARK_GREEN_VENOM},
            {"map-gem", SpriteID.Mapfunction.GEM_SHOP},
            {"map-quest", SpriteID.Mapfunction.QUEST_START},
            {"map-info", SpriteID.Mapfunction.INFORMATION_I_1514},
            {"map-guide", SpriteID.Mapfunction.GUIDE},
            {"map-ge", SpriteID.Mapfunction.GRAND_EXCHANGE},
            {"globe", SpriteID.WorldmapIcon.PLANET},
            {"ge-search", SpriteID.GeSmallicons.SEARCH},
            {"ge-buy", SpriteID.GeSmallicons.COLLECTION_BOX_OFFER_BUY},
            {"ge-sell", SpriteID.GeSmallicons.COLLECTION_BOX_OFFER_SELL},
            {"weight", SpriteID.OptionsIconsSmall.EQUIPMENT_WEIGHT},
    };
    private volatile boolean themeIconsLoaded;

    /** Client thread. Loads the theme sprites once the game's item data is available. */
    private void loadThemeIcons()
    {
        if (themeIconsLoaded)
        {
            return;
        }
        themeIconsLoaded = true;
        for (Object[] entry : THEME_ICONS)
        {
            String key = (String) entry[0];
            int id = (Integer) entry[1];
            int qty = (Integer) entry[2];
            try
            {
                whenLoaded(itemManager.getImage(id, qty, qty > 1),
                        img -> SwingUtilities.invokeLater(() -> panel.setThemeIcon(key, img)));
            }
            catch (Exception e)
            {
                log.debug("Couldn't load theme icon {}", key, e);
            }
        }
    }

    @Override
    protected void startUp()
    {
        keyManager.registerKeyListener(hotkeyListener);

        QuickWikiUi.applyTheme(config.darkMode());
        panel = new ItemInfoPanel();
        panel.setShowTooltips(config.showTooltips());
        panel.setShowGrandExchangeTrends(config.showGrandExchangeTrends());

        final BufferedImage icon = ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/icon.png");
        panel.setPluginIcon(icon);

        panel.setBackButtonListener(this::goBack);
        panel.setHomeListener(this::goHome);
        panel.setGraphRangeListener(this::refetchMarketForRange);
        panel.setItemClickListener(name -> navigate(new Page(Category.ITEM, name, cachedItemId(name), -1), true, null));
        panel.setDropRowClickListener(this::openDropSource);
        panel.setRetryListener(() ->
        {
            if (currentPage != null)
            {
                navigate(currentPage, false, panel.getSelectedTab());
            }
        });
        panel.setSearchListener(this::search);
        panel.setSearchSelectListener(result ->
        {
            Category c = result.type == ItemInfoPanel.SearchType.NPC ? Category.NPC
                    : result.type == ItemInfoPanel.SearchType.OBJECT ? Category.OBJECT : Category.ITEM;
            int id = result.gameId >= 0 ? result.gameId : c == Category.ITEM ? cachedItemId(result.name) : -1;
            navigate(new Page(c, result.name, id, -1), true, null);
        });
        for (Skill skill : new Skill[]{Skill.ATTACK, Skill.STRENGTH, Skill.DEFENCE, Skill.RANGED, Skill.MAGIC,
                Skill.HITPOINTS, Skill.PRAYER, Skill.SLAYER})
        {
            panel.setSkillIcon(skill.name().toLowerCase(), skillIconManager.getSkillImage(skill, true));
        }
        panel.setBackEnabled(false);
        panel.showHome();
        clientThread.invoke(() ->
        {
            // Item sprites need the game cache; until the client has loaded it, try again later.
            if (client.getGameState().getState() < net.runelite.api.GameState.LOGIN_SCREEN.getState())
            {
                return false;
            }
            loadThemeIcons();
            return true;
        });

        navButton = NavigationButton.builder()
                .tooltip("Quick Wiki")
                .icon(icon)
                .priority(6)
                .panel(panel)
                .build();
        clientToolbar.addNavigation(navButton);

        panel.setCoinIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/ge_icon.png"));
        panel.setMaxHitIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/maxhit_icon.png"));
        panel.setPoisonIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/poison_icon.png"));
        panel.setQuestIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/quest_icon.png"));
        panel.setNoteIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/note_icon.png"));
        panel.setAggressiveIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/aggressive_icon.png"));
        panel.setMemberIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/member_icon.png"));
        panel.setF2pIcon(ImageUtil.loadImageResource(getClass(), "/com/jake219/quickwiki/f2p_icon.png"));

        for (Object[] sprite : THEME_SPRITES)
        {
            String key = (String) sprite[0];
            spriteManager.getSpriteAsync((Integer) sprite[1], 0, img -> SwingUtilities.invokeLater(() -> panel.setThemeIcon(key, img)));
        }
        try
        {
            spriteManager.getSpriteAsync(SpriteID.OptionsRadioButtons.CHECK_GREEN, 0, img -> SwingUtilities.invokeLater(() -> panel.setYesIcon(img)));
            spriteManager.getSpriteAsync(SpriteID.OptionsRadioButtons.CROSS_RED, 0, img -> SwingUtilities.invokeLater(() -> panel.setNoIcon(img)));
            spriteManager.getSpriteAsync(SpriteID.Magicon.HIGH_LEVEL_ALCHEMY, 0, img -> SwingUtilities.invokeLater(() -> panel.setHighAlchIcon(img)));
            spriteManager.getSpriteAsync(SpriteID.Magicon.LOW_LEVEL_ALCHEMY, 0, img -> SwingUtilities.invokeLater(() -> panel.setLowAlchIcon(img)));
            spriteManager.getSpriteAsync(SpriteID.OptionsIcons.EQUIPMENT_EQUIPMENT_STATS, 0, img -> SwingUtilities.invokeLater(() -> panel.setEquipableIcon(img)));
            spriteManager.getSpriteAsync(SpriteID.GeSmallicons.GUIDE_PRICE, 0, img -> SwingUtilities.invokeLater(() -> panel.setTradeableIcon(img)));
        }
        catch (Exception e)
        {
            log.warn("Failed to fetch property-row icons", e);
        }
    }

    @Override
    protected void shutDown()
    {
        keyManager.unregisterKeyListener(hotkeyListener);
        clientToolbar.removeNavigation(navButton);
        navigationGeneration.incrementAndGet();
        themeIconsLoaded = false;
        backStack.clear();
        currentPage = null;
        itemInfoClient.clearCache();
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event)
    {
        if (!"quickwiki".equals(event.getGroup()))
        {
            return;
        }
        if ("showTooltips".equals(event.getKey()))
        {
            SwingUtilities.invokeLater(() -> panel.setShowTooltips(config.showTooltips()));
        }
        else if ("darkMode".equals(event.getKey()))
        {
            SwingUtilities.invokeLater(() ->
            {
                QuickWikiUi.applyTheme(config.darkMode());
                panel.themeChanged();
                if (currentPage != null)
                {
                    // Rebuild the open page in the new colours, on the same tab.
                    navigate(currentPage, false, panel.getSelectedTab());
                }
            });
        }
        else if ("showGrandExchangeTrends".equals(event.getKey()))
        {
            SwingUtilities.invokeLater(() -> panel.setShowGrandExchangeTrends(config.showGrandExchangeTrends()));
        }
    }

    // ------------------------------------------------------------------------------------
    // Menu entries & hotkey
    // ------------------------------------------------------------------------------------

    @Subscribe
    public void onMenuEntryAdded(MenuEntryAdded event)
    {
        if (!"Examine".equals(event.getOption()))
        {
            return;
        }

        final int type = event.getType();
        final String category;
        if (type == MenuAction.EXAMINE_ITEM.getId() || type == MenuAction.EXAMINE_ITEM_GROUND.getId() || type == MenuAction.CC_OP_LOW_PRIORITY.getId())
        {
            category = "ITEM";
        }
        else if (type == MenuAction.EXAMINE_NPC.getId())
        {
            category = "NPC";
        }
        else if (type == MenuAction.EXAMINE_OBJECT.getId())
        {
            category = "OBJECT";
        }
        else
        {
            return;
        }

        if (config.enableHotkey() && hotkeyHeld)
        {
            lastExamineCategory = category;
            lastExamineName = event.getTarget().replaceAll("<[^>]*>", "");
            lastExamineMenuIdentifier = event.getIdentifier();
            lastExamineItemId = event.getItemId();
            lastExamineTick = client.getTickCount();
        }

        if (config.enableHotkey() && !hotkeyHeld)
        {
            return;
        }

        final String cleanName = event.getTarget().replaceAll("<[^>]*>", "");
        final int menuIdentifier = event.getIdentifier();
        final int itemId = event.getItemId();

        client.createMenuEntry(-1)
                .setOption("Wiki")
                .setTarget(event.getTarget())
                .setType(MenuAction.RUNELITE)
                .onClick(e -> clientThread.invoke(() -> handleWikiClick(category, cleanName, menuIdentifier, itemId)));

        if (config.enableHotkey() && hotkeyHeld)
        {
            MenuEntry[] entries = client.getMenuEntries();
            MenuEntry[] reordered = new MenuEntry[entries.length];
            System.arraycopy(entries, 0, reordered, 0, entries.length);
            for (int i = 0; i < reordered.length - 1; i++)
            {
                if ("Wiki".equals(reordered[i].getOption()) && reordered[i].getType() == MenuAction.RUNELITE)
                {
                    MenuEntry wikiEntry = reordered[i];
                    System.arraycopy(reordered, i + 1, reordered, i, reordered.length - i - 1);
                    reordered[reordered.length - 1] = wikiEntry;
                    break;
                }
            }
            client.setMenuEntries(reordered);
        }
    }

    @Subscribe
    public void onMenuOptionClicked(MenuOptionClicked event)
    {
        if (!config.enableHotkey() || !hotkeyHeld)
        {
            return;
        }

        MenuAction action = event.getMenuAction();
        String actionName = action.name();

        if (actionName.equals("WALK") && lastExamineTick == client.getTickCount() && lastExamineCategory != null)
        {
            event.consume();
            final String walkCategory = lastExamineCategory;
            final String walkName = lastExamineName;
            final int walkMenuIdentifier = lastExamineMenuIdentifier;
            final int walkItemId = lastExamineItemId;
            clientThread.invoke(() -> handleWikiClick(walkCategory, walkName, walkMenuIdentifier, walkItemId));
            return;
        }

        final String category;
        if (actionName.startsWith("NPC_") || actionName.equals("EXAMINE_NPC"))
        {
            category = "NPC";
        }
        else if (actionName.startsWith("GAME_OBJECT_") || actionName.equals("EXAMINE_OBJECT"))
        {
            category = "OBJECT";
        }
        else if (actionName.startsWith("ITEM_") || actionName.startsWith("GROUND_ITEM_")
                || actionName.equals("EXAMINE_ITEM") || actionName.equals("EXAMINE_ITEM_GROUND")
                || actionName.equals("WIDGET_TARGET")
                || (actionName.startsWith("CC_OP") && event.getItemId() >= 0))
        {
            category = "ITEM";
        }
        else
        {
            return;
        }

        event.consume();

        final String cleanName = event.getMenuTarget().replaceAll("<[^>]*>", "");
        final int menuIdentifier = event.getId();
        final int itemId = event.getItemId();
        clientThread.invoke(() -> handleWikiClick(category, cleanName, menuIdentifier, itemId));
    }

    /**
     * A Wiki click in game. Runs on the client thread: works out exactly which item / NPC /
     * object was clicked (ids, the NPC's combat level), then opens it.
     */
    private void handleWikiClick(String category, String name, int menuIdentifier, int itemId)
    {
        if (client.getLocalPlayer() != null)
        {
            playerCombatLevel = client.getLocalPlayer().getCombatLevel();
        }
        switch (category)
        {
            case "NPC":
            {
                int npcId = -1;
                int combatLevel = -1;
                for (NPC npc : client.getNpcs())
                {
                    if (npc.getIndex() == menuIdentifier)
                    {
                        npcId = npc.getId();
                        combatLevel = npc.getCombatLevel();
                        break;
                    }
                }
                // The menu target reads "Goblin  (level-2)"; the level is shown separately.
                String npcName = name.replaceAll("(?i)\\s*\\(level-[^)]*\\)\\s*$", "").trim();
                navigate(new Page(Category.NPC, npcName.isEmpty() ? name : npcName, npcId, combatLevel), true, null);
                break;
            }
            case "OBJECT":
                navigate(new Page(Category.OBJECT, name, menuIdentifier, -1), true, null);
                break;
            default:
            {
                int resolved = -1;
                if (itemId >= 0)
                {
                    int candidate = itemManager.canonicalize(itemId);
                    if (itemManager.getItemComposition(candidate).getName().equalsIgnoreCase(name))
                    {
                        resolved = candidate;
                    }
                }
                if (resolved < 0)
                {
                    resolved = findExactNameMatchInContainer(InventoryID.WORN, name);
                }
                if (resolved < 0)
                {
                    resolved = findExactNameMatchInContainer(InventoryID.INV, name);
                }
                if (resolved < 0)
                {
                    resolved = searchItemId(name);
                }
                navigate(new Page(Category.ITEM, name, resolved, -1), true, null);
                break;
            }
        }
    }

    // ------------------------------------------------------------------------------------
    // Navigation
    // ------------------------------------------------------------------------------------

    /**
     * Opens a page. With {@code push}, the page being left goes onto the back stack together
     * with the tab it was on; {@code tab} (when going back) reopens that tab.
     */
    private void navigate(Page page, boolean push, String tab)
    {
        SwingUtilities.invokeLater(() ->
        {
            if (push && currentPage != null && !samePage(currentPage, page))
            {
                currentPage.tab = panel.getSelectedTab();
                backStack.push(currentPage);
                while (backStack.size() > HISTORY_LIMIT)
                {
                    backStack.removeLast();
                }
            }
            currentPage = page;
            panel.setBackEnabled(!backStack.isEmpty());

            final int gen = navigationGeneration.incrementAndGet();
            clientToolbar.openPanel(navButton);

            ItemInfoPanel.Kind kind = page.category == Category.NPC ? ItemInfoPanel.Kind.NPC
                    : page.category == Category.OBJECT ? ItemInfoPanel.Kind.OBJECT : ItemInfoPanel.Kind.ITEM;
            panel.setPlayerCombatLevel(playerCombatLevel);
            panel.showLoading(kind, page.name);
            if (tab != null)
            {
                panel.selectTab(tab);
            }

            clientThread.invoke(() ->
            {
                loadThemeIcons();
                if (client.getLocalPlayer() != null)
                {
                    playerCombatLevel = client.getLocalPlayer().getCombatLevel();
                }
                int level = playerCombatLevel;
                ui(gen, () -> panel.setPlayerCombatLevel(level));
            });

            switch (page.category)
            {
                case NPC:
                    loadNpc(page, gen);
                    break;
                case OBJECT:
                    loadObject(page, gen);
                    break;
                default:
                    loadItem(page, gen);
                    break;
            }
        });
    }

    private static boolean samePage(Page a, Page b)
    {
        return a.category == b.category && a.name.equalsIgnoreCase(b.name)
                && (a.gameId < 0 || b.gameId < 0 || a.gameId == b.gameId);
    }

    private void goBack()
    {
        if (backStack.isEmpty())
        {
            return;
        }
        Page previous = backStack.pop();
        currentPage = null;
        navigate(previous, false, previous.tab);
    }

    private void goHome()
    {
        if (currentPage != null)
        {
            currentPage.tab = panel.getSelectedTab();
            backStack.push(currentPage);
            currentPage = null;
        }
        navigationGeneration.incrementAndGet();
        panel.setBackEnabled(!backStack.isEmpty());
        panel.showHome();
    }

    /** Runs on the Swing thread, but only if the user is still on the same page. */
    private void ui(int gen, Runnable r)
    {
        SwingUtilities.invokeLater(() ->
        {
            if (navigationGeneration.get() == gen)
            {
                r.run();
            }
        });
    }

    private boolean stale(int gen)
    {
        return navigationGeneration.get() != gen;
    }

    // ------------------------------------------------------------------------------------
    // Items
    // ------------------------------------------------------------------------------------

    private void loadItem(Page page, int gen)
    {
        if (page.gameId >= 0)
        {
            loadItemWithId(page, page.gameId, gen);
            return;
        }
        itemInfoClient.resolveItemIdByName(page.name, id ->
        {
            if (stale(gen))
            {
                return;
            }
            if (id != null)
            {
                resolvedItemIdCache.put(page.name, id);
                page.gameId = id;
                loadItemWithId(page, id, gen);
                return;
            }
            // Drop tables tag some items with their table section, e.g. "Grimy guam leaf (herb)".
            String base = stripSectionTag(page.name);
            if (base == null)
            {
                loadItemWithId(page, -1, gen);
                return;
            }
            itemInfoClient.resolveItemIdByName(base, baseId ->
            {
                if (stale(gen))
                {
                    return;
                }
                if (baseId != null)
                {
                    resolvedItemIdCache.put(page.name, baseId);
                    page.gameId = baseId;
                    page.name = base;
                }
                loadItemWithId(page, baseId != null ? baseId : -1, gen);
            });
        });
    }

    /** "Grimy guam leaf (herb)" -> "Grimy guam leaf"; null if there's no trailing tag. */
    private static String stripSectionTag(String name)
    {
        if (name == null)
        {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(.*\\S)\\s+\\([^)]*\\)$").matcher(name.trim());
        return m.matches() ? m.group(1).trim() : null;
    }

    private void loadItemWithId(Page page, int itemId, int gen)
    {
        // Local data first - the sprite, guide price and alch values are instant.
        if (itemId >= 0)
        {
            clientThread.invoke(() ->
            {
                BufferedImage image = itemManager.getImage(itemId, 1, false);
                long price = itemManager.getItemPrice(itemId);
                var comp = itemManager.getItemComposition(itemId);
                int highAlch = comp.getHaPrice();
                int lowAlch = (int) (comp.getPrice() * 0.4);
                String realName = comp.getName();
                ui(gen, () ->
                {
                    if (realName != null && !realName.isEmpty() && !"null".equals(realName))
                    {
                        page.name = realName;
                        panel.setDisplayName(realName);
                    }
                    panel.setItemBasics(price, highAlch, lowAlch);
                });
                whenLoaded(image, img -> ui(gen, () -> panel.setImage(img)));
            });
            fetchMarket(itemId, page.name, gen);
        }

        // Sources start right away, in parallel with everything else, so the Sources tab is
        // usually ready before you click it.
        loadItemSources(page.name, itemId, gen);

        itemInfoClient.resolveExactPageName("item_id", itemId, exactName ->
        {
            if (stale(gen))
            {
                return;
            }
            final String pageName = exactName != null ? exactName : page.name;
            ui(gen, () -> panel.setWikiPageName(pageName));

            itemInfoClient.fetchDescription(pageName, desc -> ui(gen, () -> panel.setDescription(desc)));

            itemInfoClient.fetchInfobox(pageName, itemId, info -> ui(gen, () ->
            {
                panel.setItemProperties(info);
                boolean equipable = info != null && info.equipable != null && "Yes".equalsIgnoreCase(info.equipable.trim());
                panel.setStatsTabVisible(equipable);
                if (equipable)
                {
                    loadEquipmentStats(pageName, itemId, gen);
                }
            }));

            if (itemId < 0)
            {
                itemInfoClient.fetchImage(pageName, img -> ui(gen, () -> panel.setImage(img)));
            }
        });
    }

    private void fetchMarket(int itemId, String itemName, int gen)
    {
        currentMarketItemId = itemId;
        currentMarketItemName = itemName;
        String range = panel.getGraphRange();
        itemInfoClient.fetchMarket(itemId, itemName, range, market -> ui(gen, () -> panel.setMarket(market)));
    }

    private void refetchMarketForRange()
    {
        if (currentMarketItemId >= 0 && currentPage != null && currentPage.category == Category.ITEM)
        {
            fetchMarket(currentMarketItemId, currentMarketItemName, navigationGeneration.get());
        }
    }

    private void loadItemSources(String name, int itemId, int gen)
    {
        if (itemId == COINS_ITEM_ID || "Coins".equalsIgnoreCase(name))
        {
            ui(gen, () -> panel.setSourcesTooMany(
                    "Coins come from thousands of places, far too many to list here.",
                    "https://oldschool.runescape.wiki/w/Coins/Drop_sources"));
            return;
        }

        itemInfoClient.fetchItemSources(name, itemId, sources ->
        {
            if (stale(gen))
            {
                return;
            }
            boolean empty = sources.drops.isEmpty() && sources.shops.isEmpty()
                    && sources.recipes.isEmpty() && sources.contents.isEmpty();
            if (empty && sources.failed)
            {
                ui(gen, () -> panel.setSourcesFailed());
                return;
            }
            clientThread.invoke(() ->
            {
                for (ItemInfoClient.DropSource drop : sources.drops)
                {
                    drop.skillIcon = skillIcon(drop.dropType);
                }
                for (ItemInfoClient.RecipeData recipe : sources.recipes)
                {
                    if (recipe != null && recipe.requirements != null)
                    {
                        for (ItemInfoClient.SkillReq req : recipe.requirements)
                        {
                            if (req != null)
                            {
                                req.skillIcon = skillIcon(req.skill);
                            }
                        }
                    }
                }
                ui(gen, () -> panel.setItemSources(sources));

                Set<String> iconNames = new LinkedHashSet<>();
                for (ItemInfoClient.DropSource d : sources.contents)
                {
                    if (d.source != null)
                    {
                        iconNames.add(d.source);
                    }
                }
                for (ItemInfoClient.RecipeData recipe : sources.recipes)
                {
                    if (recipe != null && recipe.materials != null)
                    {
                        for (ItemInfoClient.Material m : recipe.materials)
                        {
                            if (m != null && m.name != null && !m.name.isEmpty())
                            {
                                iconNames.add(m.name);
                            }
                        }
                    }
                }
                loadItemIcons(iconNames, gen);
            });
        });
    }

    private void loadEquipmentStats(String pageName, int itemId, int gen)
    {
        itemInfoClient.fetchCombatBonuses(pageName, itemId, bonuses -> clientThread.invoke(() ->
        {
            Map<String, BufferedImage> icons = new HashMap<>();
            icons.put("attack", skillIconManager.getSkillImage(Skill.ATTACK, true));
            icons.put("strength", skillIconManager.getSkillImage(Skill.STRENGTH, true));
            icons.put("defence", skillIconManager.getSkillImage(Skill.DEFENCE, true));
            icons.put("ranged", skillIconManager.getSkillImage(Skill.RANGED, true));
            icons.put("magic", skillIconManager.getSkillImage(Skill.MAGIC, true));
            icons.put("prayer", skillIconManager.getSkillImage(Skill.PRAYER, true));
            ui(gen, () -> panel.displayCombatBonuses(bonuses, icons));
        }));
    }

    // ------------------------------------------------------------------------------------
    // NPCs & objects
    // ------------------------------------------------------------------------------------

    private void loadNpc(Page page, int gen)
    {
        if (page.gameId >= 0)
        {
            itemInfoClient.resolveExactPageName("npc_id", page.gameId, exact ->
            {
                if (!stale(gen))
                {
                    displayNpc(exact != null ? exact : page.name, page, gen);
                }
            });
        }
        else
        {
            displayNpc(page.name, page, gen);
        }
    }

    private void displayNpc(String pageName, Page page, int gen)
    {
        ui(gen, () ->
        {
            panel.setWikiPageName(pageName);
            panel.setStatsTabVisible(true);
        });

        itemInfoClient.fetchDescription(pageName, desc -> ui(gen, () -> panel.setDescription(desc)));
        itemInfoClient.fetchImage(pageName, img -> ui(gen, () -> panel.setImage(img)));
        itemInfoClient.fetchNpcInfobox(pageName, page.gameId, info -> ui(gen, () -> panel.setNpcProperties(info)));

        itemInfoClient.fetchNpcCombatStats(pageName, page.combatLevel, stats -> clientThread.invoke(() ->
        {
            Map<String, BufferedImage> icons = new HashMap<>();
            icons.put("hitpoints", skillIconManager.getSkillImage(Skill.HITPOINTS, true));
            icons.put("attack", skillIconManager.getSkillImage(Skill.ATTACK, true));
            icons.put("strength", skillIconManager.getSkillImage(Skill.STRENGTH, true));
            icons.put("defence", skillIconManager.getSkillImage(Skill.DEFENCE, true));
            icons.put("ranged", skillIconManager.getSkillImage(Skill.RANGED, true));
            icons.put("magic", skillIconManager.getSkillImage(Skill.MAGIC, true));
            icons.put("prayer", skillIconManager.getSkillImage(Skill.PRAYER, true));

            if (stats != null && stats.elementalWeaknessType != null && !stats.elementalWeaknessType.trim().isEmpty())
            {
                int runeId = searchItemId(stats.elementalWeaknessType.trim() + " rune");
                if (runeId >= 0)
                {
                    icons.put("elemental_weakness", itemManager.getImage(runeId, 1, false));
                }
            }
            ui(gen, () -> panel.displayNpcCombatStats(stats, icons));
        }));

        itemInfoClient.fetchNpcDrops(pageName, (drops, failed) -> showDropTable(drops, "Drops", gen, failed));
    }

    private void loadObject(Page page, int gen)
    {
        if (page.gameId >= 0)
        {
            itemInfoClient.resolveExactPageName("object_id", page.gameId, exact ->
            {
                if (!stale(gen))
                {
                    displayObject(exact != null ? exact : page.name, page, gen);
                }
            });
        }
        else
        {
            displayObject(page.name, page, gen);
        }
    }

    private void displayObject(String pageName, Page page, int gen)
    {
        ui(gen, () ->
        {
            panel.setWikiPageName(pageName);
            panel.setStatsTabVisible(false);
        });

        itemInfoClient.fetchDescription(pageName, desc -> ui(gen, () -> panel.setDescription(desc)));
        itemInfoClient.fetchImage(pageName, img -> ui(gen, () -> panel.setImage(img)));
        itemInfoClient.fetchObjectInfobox(pageName, page.gameId, info -> ui(gen, () -> panel.setObjectProperties(info)));

        // Objects like ore veins, chests and thieving stalls have loot tables of their own.
        itemInfoClient.fetchNpcDrops(pageName, (drops, failed) -> showDropTable(drops, "Loot", gen, failed));
    }

    private void showDropTable(List<ItemInfoClient.DropSource> drops, String title, int gen, boolean failed)
    {
        if (stale(gen))
        {
            return;
        }
        if ((drops == null || drops.isEmpty()) && failed)
        {
            ui(gen, () -> panel.setSourcesFailed());
            return;
        }
        ui(gen, () -> panel.setDropTable(drops, title));
        Set<String> names = new LinkedHashSet<>();
        if (drops != null)
        {
            for (ItemInfoClient.DropSource d : drops)
            {
                if (d.source != null)
                {
                    names.add(d.source);
                }
            }
        }
        clientThread.invoke(() -> loadItemIcons(names, gen));
    }

    /**
     * A row in a "Dropped by" list was clicked. The name might be an item (a casket that
     * contains it), an object (a chest) or a monster, so try them in that order.
     */
    private void openDropSource(String clickedName, String levelStr)
    {
        itemInfoClient.resolveExactItemIdStrict(clickedName, itemId ->
        {
            if (itemId != null)
            {
                navigate(new Page(Category.ITEM, clickedName, itemId, -1), true, null);
                return;
            }
            itemInfoClient.resolveExactObjectIdStrict(clickedName, objectId ->
            {
                if (objectId != null)
                {
                    navigate(new Page(Category.OBJECT, clickedName, objectId, -1), true, null);
                    return;
                }

                int combatLevel = -1;
                try
                {
                    if (levelStr != null && !levelStr.trim().isEmpty())
                    {
                        combatLevel = Integer.parseInt(levelStr.trim());
                    }
                }
                catch (NumberFormatException ignored)
                {
                }
                final int level = combatLevel;

                String trailingStripped = stripTrailingParenthetical(clickedName);
                if (trailingStripped == null)
                {
                    navigate(new Page(Category.NPC, stripSubLocation(clickedName), -1, level), true, null);
                    return;
                }
                itemInfoClient.resolveExactItemIdStrict(trailingStripped, retryItemId ->
                {
                    if (retryItemId != null)
                    {
                        navigate(new Page(Category.ITEM, trailingStripped, retryItemId, -1), true, null);
                        return;
                    }
                    itemInfoClient.resolveExactObjectIdStrict(trailingStripped, retryObjectId ->
                    {
                        if (retryObjectId != null)
                        {
                            navigate(new Page(Category.OBJECT, trailingStripped, retryObjectId, -1), true, null);
                            return;
                        }
                        navigate(new Page(Category.NPC, stripSubLocation(clickedName), -1, level), true, null);
                    });
                });
            });
        });
    }

    // ------------------------------------------------------------------------------------
    // Search
    //
    // Items are matched against the client's own item list first (instant, with real item
    // sprites, the same list the GE search uses), then the wiki fills in anything the client
    // doesn't know about - untradeable items, NPCs, objects - filtered to the chosen type.
    // ------------------------------------------------------------------------------------

    private static final int SEARCH_LOCAL_LIMIT = 12;

    private void search(ItemInfoPanel.SearchType type, String text)
    {
        if (type == ItemInfoPanel.SearchType.ITEM)
        {
            clientThread.invoke(() ->
            {
                List<ItemInfoPanel.SearchResult> local = new ArrayList<>();
                Map<String, Integer> localIds = new HashMap<>();
                // Every Grand Exchange item that matched, not just the ones shown first, so a
                // wiki result that is tradeable still gets its price and sprite.
                Map<String, Integer> tradeableIds = new HashMap<>();
                try
                {
                    var matches = new ArrayList<>(itemManager.search(text));
                    String lower = text.toLowerCase();
                    // Best matches first: exact, then starts-with, then shortest names.
                    matches.sort((a, b) ->
                    {
                        String an = a.getName().toLowerCase();
                        String bn = b.getName().toLowerCase();
                        int as = an.equals(lower) ? 0 : an.startsWith(lower) ? 1 : 2;
                        int bs = bn.equals(lower) ? 0 : bn.startsWith(lower) ? 1 : 2;
                        return as != bs ? Integer.compare(as, bs) : Integer.compare(an.length(), bn.length());
                    });
                    for (var m : matches)
                    {
                        tradeableIds.putIfAbsent(m.getName().toLowerCase(), itemManager.canonicalize(m.getId()));
                    }
                    for (var m : matches)
                    {
                        if (local.size() >= SEARCH_LOCAL_LIMIT)
                        {
                            break;
                        }
                        if (localIds.containsKey(m.getName().toLowerCase()))
                        {
                            continue;
                        }
                        ItemInfoPanel.SearchResult r = new ItemInfoPanel.SearchResult();
                        r.name = m.getName();
                        r.type = type;
                        r.gameId = itemManager.canonicalize(m.getId());
                        long price = itemManager.getItemPrice(r.gameId);
                        r.subtitle = price > 0 ? QuickWikiUi.compactGp(price) + " gp" : "Item";
                        localIds.put(m.getName().toLowerCase(), r.gameId);
                        resolvedItemIdCache.put(r.name, r.gameId);
                        local.add(r);
                    }
                }
                catch (Exception e)
                {
                    log.debug("Local item search failed for {}", text, e);
                }

                if (!local.isEmpty())
                {
                    // Show the instant local matches right away; the wiki adds to them shortly.
                    SwingUtilities.invokeLater(() -> panel.setSearchResults(type, text, local));
                }
                for (ItemInfoPanel.SearchResult r : local)
                {
                    whenLoaded(itemManager.getImage(r.gameId, 1, false),
                            img -> SwingUtilities.invokeLater(() -> panel.updateSearchIcon(r.name, img)));
                }

                // Then the wiki, for untradeables and anything else the client didn't match.
                itemInfoClient.searchPages(text, "ITEM", hits ->
                {
                    List<ItemInfoPanel.SearchResult> merged = new ArrayList<>(local);
                    List<ItemInfoClient.SearchHit> extra = new ArrayList<>();
                    List<ItemInfoPanel.SearchResult> tradeableExtra = new ArrayList<>();
                    for (ItemInfoClient.SearchHit h : hits)
                    {
                        if (merged.size() >= 20)
                        {
                            break;
                        }
                        if (localIds.containsKey(h.title.toLowerCase()))
                        {
                            continue;
                        }
                        ItemInfoPanel.SearchResult r = new ItemInfoPanel.SearchResult();
                        r.name = h.title;
                        r.type = type;
                        Integer id = tradeableIds.get(h.title.toLowerCase());
                        if (id != null)
                        {
                            // On the Grand Exchange after all: price and sprite come from the client.
                            r.gameId = id;
                            r.subtitle = "Item";
                            tradeableExtra.add(r);
                        }
                        else
                        {
                            // Not a GE item; we don't claim more than that.
                            r.subtitle = "Item";
                            extra.add(h);
                        }
                        merged.add(r);
                    }
                    if (extra.isEmpty() && tradeableExtra.isEmpty() && !local.isEmpty())
                    {
                        return;
                    }
                    if (!tradeableExtra.isEmpty())
                    {
                        clientThread.invoke(() ->
                        {
                            for (ItemInfoPanel.SearchResult r : tradeableExtra)
                            {
                                long price = itemManager.getItemPrice(r.gameId);
                                if (price > 0)
                                {
                                    r.subtitle = QuickWikiUi.compactGp(price) + " gp";
                                }
                                resolvedItemIdCache.put(r.name, r.gameId);
                                whenLoaded(itemManager.getImage(r.gameId, 1, false),
                                        img -> SwingUtilities.invokeLater(() -> panel.updateSearchIcon(r.name, img)));
                            }
                            SwingUtilities.invokeLater(() -> panel.setSearchResults(type, text, merged));
                        });
                    }
                    else
                    {
                        SwingUtilities.invokeLater(() -> panel.setSearchResults(type, text, merged));
                    }
                    loadSearchThumbnails(extra);
                });
            });
            return;
        }

        itemInfoClient.searchPages(text, type == ItemInfoPanel.SearchType.NPC ? "NPC" : "OBJECT", hits ->
        {
            List<ItemInfoPanel.SearchResult> results = new ArrayList<>();
            for (ItemInfoClient.SearchHit h : hits)
            {
                ItemInfoPanel.SearchResult r = new ItemInfoPanel.SearchResult();
                r.name = h.title;
                r.type = type;
                r.subtitle = type == ItemInfoPanel.SearchType.NPC ? "NPC / monster" : "Object";
                results.add(r);
            }
            SwingUtilities.invokeLater(() -> panel.setSearchResults(type, text, results));
            loadSearchThumbnails(hits);
        });
    }

    private void loadSearchThumbnails(List<ItemInfoClient.SearchHit> hits)
    {
        for (ItemInfoClient.SearchHit h : hits)
        {
            if (h.thumbUrl == null)
            {
                SwingUtilities.invokeLater(() -> panel.markSearchIconMissing(h.title));
                continue;
            }
            itemInfoClient.fetchThumbnail(h.thumbUrl, img -> SwingUtilities.invokeLater(() ->
            {
                if (img != null)
                {
                    panel.updateSearchIcon(h.title, img);
                }
                else
                {
                    panel.markSearchIconMissing(h.title);
                }
            }));
        }
    }

    // ------------------------------------------------------------------------------------
    // Item icons for drop tables, contents and materials
    // ------------------------------------------------------------------------------------

    /**
     * Fills in sprites for a list of item names. Must run on the client thread. Names the
     * client already knows (anything tradeable, plus everything looked up before) resolve
     * instantly; only the rest are asked of the wiki, a few at a time.
     */
    private void loadItemIcons(Collection<String> names, int gen)
    {
        loadItemIconBatch(names.iterator(), new ArrayList<>(), gen);
    }

    private void loadItemIconBatch(Iterator<String> names, List<String> needWiki, int gen)
    {
        if (stale(gen))
        {
            return;
        }

        int processed = 0;
        // Keep local item lookups from monopolizing the client thread on large source lists.
        while (names.hasNext() && processed < ITEM_ICON_BATCH_SIZE)
        {
            String name = names.next();
            processed++;
            if (stale(gen))
            {
                return;
            }

            Integer id = resolvedItemIdCache.get(name);
            if (id == null)
            {
                int local = searchItemId(name);
                if (local < 0 && stripSectionTag(name) != null)
                {
                    local = searchItemId(stripSectionTag(name));
                }
                if (local >= 0)
                {
                    id = local;
                    resolvedItemIdCache.put(name, local);
                }
            }
            if (id == null)
            {
                needWiki.add(name);
            }
            else if (id >= 0)
            {
                applyItemIcon(name, id, gen);
            }
            else
            {
                ui(gen, () -> panel.markItemIconMissing(name));
            }
        }

        if (names.hasNext())
        {
            clientThread.invoke(() -> loadItemIconBatch(names, needWiki, gen));
            return;
        }

        startWikiItemIconLookups(needWiki, gen);
    }

    private void startWikiItemIconLookups(List<String> needWiki, int gen)
    {
        if (!needWiki.isEmpty())
        {
            AtomicInteger next = new AtomicInteger(0);
            for (int i = 0; i < Math.min(ICON_LOOKUPS_IN_FLIGHT, needWiki.size()); i++)
            {
                resolveNextIcon(needWiki, next, gen);
            }
        }
    }

    private void resolveNextIcon(List<String> names, AtomicInteger next, int gen)
    {
        int index = next.getAndIncrement();
        if (index >= names.size() || stale(gen))
        {
            return;
        }
        String name = names.get(index);
        itemInfoClient.resolveItemIdByName(name, id ->
        {
            resolvedItemIdCache.put(name, id != null ? id : -1);
            if (id != null)
            {
                clientThread.invoke(() -> applyItemIcon(name, id, gen));
            }
            else
            {
                ui(gen, () -> panel.markItemIconMissing(name));
            }
            resolveNextIcon(names, next, gen);
        });
    }

    /** Client thread. */
    private void applyItemIcon(String name, int itemId, int gen)
    {
        long gePrice = itemManager.getItemPrice(itemId);
        int highAlch = itemManager.getItemComposition(itemId).getHaPrice();
        ui(gen, () -> panel.updateItemValue(name, gePrice, highAlch));
        BufferedImage image = itemManager.getImage(itemId, 1, false);
        whenLoaded(image, img -> ui(gen, () -> panel.updateItemIcon(name, img)));
    }

    /** Item sprites load asynchronously; wait until the pixels are actually there. */
    private void whenLoaded(BufferedImage image, java.util.function.Consumer<BufferedImage> then)
    {
        if (image == null)
        {
            return;
        }
        if (image instanceof AsyncBufferedImage)
        {
            ((AsyncBufferedImage) image).onLoaded(() -> then.accept(image));
        }
        else
        {
            then.accept(image);
        }
    }

    private Integer cachedItemIdOrNull(String name)
    {
        return name != null ? resolvedItemIdCache.get(name) : null;
    }

    private int cachedItemId(String name)
    {
        Integer id = cachedItemIdOrNull(name);
        return id != null ? id : -1;
    }

    /** Exact (case-insensitive) name match against the client's item list. Client thread. */
    private int searchItemId(String name)
    {
        if (name == null || name.isEmpty())
        {
            return -1;
        }
        try
        {
            var results = itemManager.search(name);
            for (var r : results)
            {
                if (r.getName().equalsIgnoreCase(name))
                {
                    return itemManager.canonicalize(r.getId());
                }
            }
        }
        catch (Exception e)
        {
            log.debug("Item search failed for {}", name, e);
        }
        return -1;
    }

    private BufferedImage skillIcon(String skillName)
    {
        if (skillName == null)
        {
            return null;
        }
        try
        {
            return skillIconManager.getSkillImage(Skill.valueOf(skillName.trim().toUpperCase()), true);
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    private int findExactNameMatchInContainer(int inventoryId, String targetName)
    {
        ItemContainer container = client.getItemContainer(inventoryId);
        if (container == null)
        {
            return -1;
        }
        for (Item item : container.getItems())
        {
            if (item == null || item.getId() <= 0)
            {
                continue;
            }
            int canonicalId = itemManager.canonicalize(item.getId());
            if (itemManager.getItemComposition(canonicalId).getName().equalsIgnoreCase(targetName))
            {
                return canonicalId;
            }
        }
        return -1;
    }

    private String stripSubLocation(String name)
    {
        int idx = name.indexOf(" (");
        return idx > 0 ? name.substring(0, idx) : name;
    }

    private String stripTrailingParenthetical(String name)
    {
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("^(.*\\([^)]*\\))\\s*\\([^)]*\\)$").matcher(name.trim());
        if (!matcher.matches())
        {
            return null;
        }
        return matcher.group(1).trim();
    }
}
