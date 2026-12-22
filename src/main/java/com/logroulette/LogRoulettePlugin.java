package com.logroulette;

import com.google.gson.Gson;
import com.google.inject.Provides;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.inject.Inject;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.KeyManager;
import net.runelite.client.input.MouseAdapter;
import net.runelite.client.input.MouseManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayPriority;
import net.runelite.client.util.AsyncBufferedImage;
import net.runelite.client.util.LinkBrowser;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

@Slf4j
@PluginDescriptor(
        name = "Collection Log Roulette",
        description = "Slot-hopping roulette that picks your next collection log page or missing item. "
                + "Looks up the name you enter on RuneProfile (api.runeprofile.com)",
        tags = {"collection", "log", "clog", "roulette", "wheel", "runeprofile"}
)
public class LogRoulettePlugin extends Plugin
{
    static final String CONFIG_GROUP = "logroulette";
    static final String[] TABS = {"Bosses", "Raids", "Clues", "Minigames", "Other"};
    static final String ERROR_NO_USERNAME =
            "Error: no username entered. Type a RuneProfile name above, then press Load.";

    @Inject
    private Client client;

    @Inject
    private ClientToolbar clientToolbar;

    @Inject
    private ConfigManager configManager;

    @Inject
    private ItemManager itemManager;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private MouseManager mouseManager;

    @Inject
    private KeyManager keyManager;

    @Inject
    private LogRouletteConfig config;

    @Inject
    private OkHttpClient okHttpClient;

    @Inject
    private Gson gson;

    private final Random random = new Random();
    private final AtomicBoolean loading = new AtomicBoolean(false);

    private volatile LogData data;
    private volatile String loadedName;

    private LogRoulettePanel panel;
    private NavigationButton navButton;
    private RouletteOverlay overlay;

    /** While the roll panel is up, clicks on it are swallowed and a left-click closes it. */
    private final MouseAdapter mouseListener = new MouseAdapter()
    {
        @Override
        public MouseEvent mouseClicked(MouseEvent e)
        {
            return handleMouse(e, true);
        }

        @Override
        public MouseEvent mousePressed(MouseEvent e)
        {
            return handleMouse(e, false);
        }

        @Override
        public MouseEvent mouseReleased(MouseEvent e)
        {
            return handleMouse(e, false);
        }
    };

    /** Space closes the result panel once the roll has finished. */
    private final KeyListener keyListener = new KeyListener()
    {
        @Override
        public void keyTyped(KeyEvent e)
        {
            RouletteOverlay o = overlay;
            if (o != null && e.getKeyChar() == ' ' && o.swallowSpace())
            {
                e.consume();
            }
        }

        @Override
        public void keyPressed(KeyEvent e)
        {
            RouletteOverlay o = overlay;
            if (o != null && e.getKeyCode() == KeyEvent.VK_SPACE && o.swallowSpace())
            {
                e.consume();
                o.dismiss();
            }
        }

        @Override
        public void keyReleased(KeyEvent e)
        {
            RouletteOverlay o = overlay;
            if (o != null && e.getKeyCode() == KeyEvent.VK_SPACE && o.swallowSpace())
            {
                e.consume();
            }
        }
    };

    private MouseEvent handleMouse(MouseEvent e, boolean click)
    {
        RouletteOverlay o = overlay;
        if (o == null || !o.isOver(e.getX(), e.getY()))
        {
            return e;
        }
        e.consume();
        if (click && e.getButton() == MouseEvent.BUTTON1)
        {
            o.dismiss();
        }
        return e;
    }

    // ------------------------------------------------------------------
    // Config
    // The username, mode, category checkboxes and weights are hidden here
    // because they are edited from the side panel instead.
    // ------------------------------------------------------------------

    @ConfigGroup("logroulette")
    public interface LogRouletteConfig extends Config
    {
        @ConfigSection(
                name = "Options",
                description = "How the roulette picks and shows its result",
                position = 1
        )
        String optionsSection = "options";

        @ConfigItem(keyName = "excludeAllPets", name = "Exclude 'All Pets' page",
                description = "The All Pets page repeats pets from other pages",
                section = optionsSection, position = 0)
        default boolean excludeAllPets()
        {
            return true;
        }

        @ConfigItem(keyName = "weightByMissing", name = "Weight pages by missing items",
                description = "Activity mode only: pages with more missing items are more likely to be picked",
                section = optionsSection, position = 1)
        default boolean weightByMissing()
        {
            return false;
        }

        @ConfigItem(keyName = "showOverlay", name = "Show roll on game screen",
                description = "Play the roll over the game screen. The result always appears in the side panel too",
                section = optionsSection, position = 2)
        default boolean showOverlay()
        {
            return true;
        }

        @Range(min = 2, max = 60)
        @ConfigItem(keyName = "overlayHoldSeconds", name = "Keep result on screen (seconds)",
                description = "How long the result stays on the game screen if you do not close it with SPACE or a left-click",
                section = optionsSection, position = 3)
        default int overlayHoldSeconds()
        {
            return 15;
        }

        // ---- hidden: last name looked up ----

        @ConfigItem(keyName = "username", name = "RuneProfile username", description = "",
                hidden = true, position = 0)
        default String username()
        {
            return "";
        }

        // ---- hidden: mode ----

        @ConfigItem(keyName = "itemMode", name = "Item mode", description = "", hidden = true, position = 9)
        default boolean itemMode()
        {
            return false;
        }

        @ConfigItem(keyName = "equalCategories", name = "Equal chance per category",
                description = "", hidden = true, position = 8)
        default boolean equalCategories()
        {
            return true;
        }

        // ---- hidden: category checkboxes ----

        @ConfigItem(keyName = "bosses", name = "Bosses", description = "", hidden = true, position = 10)
        default boolean bosses()
        {
            return true;
        }

        @ConfigItem(keyName = "raids", name = "Raids", description = "", hidden = true, position = 11)
        default boolean raids()
        {
            return true;
        }

        @ConfigItem(keyName = "clues", name = "Clues", description = "", hidden = true, position = 12)
        default boolean clues()
        {
            return true;
        }

        @ConfigItem(keyName = "minigames", name = "Minigames", description = "", hidden = true, position = 13)
        default boolean minigames()
        {
            return true;
        }

        @ConfigItem(keyName = "other", name = "Other", description = "", hidden = true, position = 14)
        default boolean other()
        {
            return true;
        }

        // ---- hidden: category chance multipliers ----

        @ConfigItem(keyName = "bossesWeight", name = "Bosses weight", description = "", hidden = true, position = 20)
        default double bossesWeight()
        {
            return 1.0;
        }

        @ConfigItem(keyName = "raidsWeight", name = "Raids weight", description = "", hidden = true, position = 21)
        default double raidsWeight()
        {
            return 1.0;
        }

        @ConfigItem(keyName = "cluesWeight", name = "Clues weight", description = "", hidden = true, position = 22)
        default double cluesWeight()
        {
            return 1.0;
        }

        @ConfigItem(keyName = "minigamesWeight", name = "Minigames weight", description = "", hidden = true, position = 23)
        default double minigamesWeight()
        {
            return 1.0;
        }

        @ConfigItem(keyName = "otherWeight", name = "Other weight", description = "", hidden = true, position = 24)
        default double otherWeight()
        {
            return 1.0;
        }
    }

    @Provides
    LogRouletteConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(LogRouletteConfig.class);
    }

    // ------------------------------------------------------------------
    // Data model (matches the RuneProfile collection-log response)
    // ------------------------------------------------------------------

    static class LogData
    {
        int obtained;
        int total;
        List<Tab> tabs;
    }

    static class Tab
    {
        String name;
        int obtained;
        int total;
        List<Page> pages;
    }

    static class Page
    {
        String name;
        int obtained;
        int total;
        List<Item> items;
    }

    static class Item
    {
        int id;
        String name;
        int quantity;
    }

    /**
     * One thing the roulette can land on. In activity mode this is a page
     * (itemId is 0 and missingItems lists what is still needed). In item
     * mode this is a single missing item (itemId is set and sources lists
     * the pages it drops for).
     */
    static class Candidate
    {
        final String tab;
        final String name;
        final int itemId;
        final List<String> sources;
        final int obtained;
        final int total;
        final List<Item> missingItems;

        Candidate(String tab, String name, int itemId, List<String> sources,
                  int obtained, int total, List<Item> missingItems)
        {
            this.tab = tab;
            this.name = name;
            this.itemId = itemId;
            this.sources = sources;
            this.obtained = obtained;
            this.total = total;
            this.missingItems = missingItems;
        }

        int missing()
        {
            return Math.max(1, missingItems.size());
        }

        /** Item pictures drawn on this candidate's card: the item itself, or up to four items still missing from the page. */
        int[] previewIds()
        {
            if (itemId > 0)
            {
                return new int[]{itemId};
            }
            int n = Math.min(4, missingItems.size());
            int[] ids = new int[n];
            for (int i = 0; i < n; i++)
            {
                ids[i] = missingItems.get(i).id;
            }
            return ids;
        }
    }

    static Color categoryColor(String name)
    {
        switch (name.toLowerCase())
        {
            case "bosses":
                return new Color(0xB03A2E);
            case "raids":
                return new Color(0x7D3C98);
            case "clues":
                return new Color(0x2E86C1);
            case "minigames":
                return new Color(0x239B56);
            case "other":
                return new Color(0xCA6F1E);
            default:
                return new Color(0x7F8C8D);
        }
    }

    static String sourceText(List<String> sources, int max)
    {
        int shown = Math.min(max, sources.size());
        String text = String.join(", ", sources.subList(0, shown));
        if (sources.size() > shown)
        {
            text += " +" + (sources.size() - shown) + " more";
        }
        return text;
    }

    static String normalizeName(String raw)
    {
        if (raw == null)
        {
            return "";
        }
        return raw.replace('\u00A0', ' ').replace('_', ' ').trim().replaceAll("\\s+", " ");
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    protected void startUp()
    {
        panel = new LogRoulettePanel(this);

        BufferedImage icon = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = icon.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0xE0B040));
        g.fillOval(1, 1, 14, 14);
        g.setColor(Color.DARK_GRAY);
        g.drawLine(8, 1, 8, 15);
        g.drawLine(1, 8, 15, 8);
        g.dispose();

        navButton = NavigationButton.builder()
                .tooltip("Collection Log Roulette")
                .icon(icon)
                .priority(7)
                .panel(panel)
                .build();
        clientToolbar.addNavigation(navButton);

        overlay = new RouletteOverlay(this, client, itemManager);
        overlayManager.add(overlay);
        mouseManager.registerMouseListener(mouseListener);
        keyManager.registerKeyListener(keyListener);

        String saved = config.username();
        if (saved != null && !saved.trim().isEmpty())
        {
            loadProfile(saved, null);
        }
    }

    @Override
    protected void shutDown()
    {
        mouseManager.unregisterMouseListener(mouseListener);
        keyManager.unregisterKeyListener(keyListener);
        clientToolbar.removeNavigation(navButton);
        overlayManager.remove(overlay);
        overlay.cancel();
        data = null;
        loadedName = null;
        panel = null;
        navButton = null;
        overlay = null;
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event)
    {
        if (!CONFIG_GROUP.equals(event.getGroup()) || panel == null)
        {
            return;
        }
        panel.updateSummary();
    }

    // ------------------------------------------------------------------
    // Loading data from RuneProfile
    // ------------------------------------------------------------------

    String savedUsername()
    {
        String saved = config.username();
        return saved == null ? "" : saved;
    }

    boolean hasDataFor(String rawName)
    {
        LogData d = data;
        String loaded = loadedName;
        return d != null && loaded != null && loaded.equalsIgnoreCase(normalizeName(rawName));
    }

    private void setStatus(String message, boolean error)
    {
        LogRoulettePanel p = panel;
        if (p != null)
        {
            p.setStatus(message, error);
        }
    }

    /** Looks up the given name on RuneProfile. onSuccess (if any) runs on the Swing thread. */
    void loadProfile(String rawName, Runnable onSuccess)
    {
        String user = normalizeName(rawName);
        if (user.isEmpty())
        {
            setStatus(ERROR_NO_USERNAME, true);
            return;
        }
        if (!loading.compareAndSet(false, true))
        {
            return;
        }

        // Never keep showing another player's data while a new name loads.
        if (loadedName == null || !loadedName.equalsIgnoreCase(user))
        {
            data = null;
            loadedName = null;
            LogRoulettePanel p = panel;
            if (p != null)
            {
                p.updateSummary();
            }
        }

        configManager.setConfiguration(CONFIG_GROUP, "username", user);
        setStatus("Loading collection log for " + user + "...", false);

        HttpUrl url = new HttpUrl.Builder()
                .scheme("https")
                .host("api.runeprofile.com")
                .addPathSegment("v1")
                .addPathSegment("accounts")
                .addPathSegment(user)
                .addPathSegment("collection-log")
                .build();
        Request request = new Request.Builder().url(url).build();

        okHttpClient.newCall(request).enqueue(new Callback()
        {
            @Override
            public void onFailure(Call call, IOException e)
            {
                log.warn("RuneProfile request failed", e);
                loading.set(false);
                setStatus("Error: could not reach RuneProfile.", true);
            }

            @Override
            public void onResponse(Call call, Response response)
            {
                try (Response r = response)
                {
                    if (r.code() == 404)
                    {
                        setStatus("Error: no RuneProfile found for " + user
                                + ". Check the spelling, and that the profile is public.", true);
                        return;
                    }
                    if (!r.isSuccessful() || r.body() == null)
                    {
                        setStatus("Error: RuneProfile returned HTTP " + r.code() + ". Try again later.", true);
                        return;
                    }
                    LogData parsed = gson.fromJson(r.body().string(), LogData.class);
                    if (parsed == null || parsed.tabs == null)
                    {
                        setStatus("Error: RuneProfile had no collection log for " + user
                                + ". Open the log in-game and sync with the RuneProfile plugin.", true);
                        return;
                    }
                    data = parsed;
                    loadedName = user;
                    setStatus("Loaded " + parsed.obtained + " / " + parsed.total + " logged for " + user
                            + " (as of their last RuneProfile sync).", false);
                    LogRoulettePanel p = panel;
                    if (p != null)
                    {
                        p.updateSummary();
                    }
                    if (onSuccess != null)
                    {
                        SwingUtilities.invokeLater(onSuccess);
                    }
                }
                catch (Exception e)
                {
                    log.warn("Could not read RuneProfile response", e);
                    setStatus("Error: could not read the RuneProfile response.", true);
                }
                finally
                {
                    loading.set(false);
                }
            }
        });
    }

    // ------------------------------------------------------------------
    // Settings used by the panel
    // ------------------------------------------------------------------

    boolean isItemMode()
    {
        return config.itemMode();
    }

    void setItemMode(boolean itemMode)
    {
        configManager.setConfiguration(CONFIG_GROUP, "itemMode", itemMode);
    }

    boolean isEqualCategories()
    {
        return config.equalCategories();
    }

    void setEqualCategories(boolean equal)
    {
        configManager.setConfiguration(CONFIG_GROUP, "equalCategories", equal);
    }

    boolean isTabEnabled(String name)
    {
        switch (name.toLowerCase())
        {
            case "bosses":
                return config.bosses();
            case "raids":
                return config.raids();
            case "clues":
                return config.clues();
            case "minigames":
                return config.minigames();
            case "other":
                return config.other();
            default:
                return true;
        }
    }

    double getTabWeight(String name)
    {
        double w;
        switch (name.toLowerCase())
        {
            case "bosses":
                w = config.bossesWeight();
                break;
            case "raids":
                w = config.raidsWeight();
                break;
            case "clues":
                w = config.cluesWeight();
                break;
            case "minigames":
                w = config.minigamesWeight();
                break;
            case "other":
                w = config.otherWeight();
                break;
            default:
                w = 1.0;
        }
        return Math.max(0, w);
    }

    void setTabEnabled(String name, boolean enabled)
    {
        configManager.setConfiguration(CONFIG_GROUP, name.toLowerCase(), enabled);
    }

    void setTabWeight(String name, double weight)
    {
        configManager.setConfiguration(CONFIG_GROUP, name.toLowerCase() + "Weight", weight);
    }

    void attachIcon(int itemId, JLabel label, String tooltip)
    {
        AsyncBufferedImage image = itemManager.getImage(itemId);
        image.addTo(label);
        label.setToolTipText(tooltip);
    }

    // ------------------------------------------------------------------
    // Building the pool and picking
    // ------------------------------------------------------------------

    /** Every item id the player owns anywhere, so an owned item is never offered. */
    private Set<Integer> ownedIds(LogData d)
    {
        Set<Integer> owned = new HashSet<>();
        for (Tab tab : d.tabs)
        {
            if (tab.pages == null)
            {
                continue;
            }
            for (Page page : tab.pages)
            {
                if (page.items == null)
                {
                    continue;
                }
                for (Item item : page.items)
                {
                    if (item.quantity > 0)
                    {
                        owned.add(item.id);
                    }
                }
            }
        }
        return owned;
    }

    List<Candidate> getCandidates()
    {
        List<Candidate> out = new ArrayList<>();
        LogData d = data;
        if (d == null || d.tabs == null)
        {
            return out;
        }

        boolean itemMode = config.itemMode();
        Set<Integer> owned = ownedIds(d);
        Map<Integer, Candidate> byItem = new LinkedHashMap<>();

        for (Tab tab : d.tabs)
        {
            if (tab.name == null || tab.pages == null
                    || !isTabEnabled(tab.name) || getTabWeight(tab.name) <= 0)
            {
                continue;
            }
            for (Page page : tab.pages)
            {
                if (page.name == null)
                {
                    continue;
                }
                if (config.excludeAllPets() && "All Pets".equalsIgnoreCase(page.name))
                {
                    continue;
                }

                List<Item> missing = new ArrayList<>();
                boolean hasItems = page.items != null && !page.items.isEmpty();
                if (hasItems)
                {
                    for (Item item : page.items)
                    {
                        if (item.quantity <= 0 && !owned.contains(item.id))
                        {
                            missing.add(item);
                        }
                    }
                }

                // Completed pages are never included.
                boolean completed = hasItems
                        ? missing.isEmpty()
                        : (page.total > 0 && page.obtained >= page.total);
                if (completed)
                {
                    continue;
                }

                if (!itemMode)
                {
                    out.add(new Candidate(tab.name, page.name, 0, new ArrayList<>(),
                            page.obtained, page.total, missing));
                }
                else
                {
                    for (Item item : missing)
                    {
                        Candidate c = byItem.get(item.id);
                        if (c == null)
                        {
                            List<String> sources = new ArrayList<>();
                            sources.add(page.name);
                            byItem.put(item.id, new Candidate(tab.name, item.name, item.id, sources,
                                    page.obtained, page.total, new ArrayList<>()));
                        }
                        else if (!c.sources.contains(page.name))
                        {
                            c.sources.add(page.name);
                        }
                    }
                }
            }
        }

        if (itemMode)
        {
            out.addAll(byItem.values());
        }
        return out;
    }

    /**
     * Chance weight for every candidate in the pool. With "equal chance per
     * category" on, each category's candidates share that category's weight,
     * so a category with hundreds of entries is no more likely than one with
     * a handful. With it off, every candidate carries the category weight
     * itself.
     */
    double[] weightsFor(List<Candidate> pool)
    {
        double[] raw = new double[pool.size()];
        Map<String, Double> rawTotals = new HashMap<>();
        for (int i = 0; i < pool.size(); i++)
        {
            Candidate c = pool.get(i);
            raw[i] = (config.weightByMissing() && c.itemId == 0) ? c.missing() : 1.0;
            rawTotals.merge(c.tab, raw[i], Double::sum);
        }

        double[] weights = new double[pool.size()];
        boolean equal = config.equalCategories();
        for (int i = 0; i < pool.size(); i++)
        {
            Candidate c = pool.get(i);
            double tabWeight = getTabWeight(c.tab);
            weights[i] = equal
                    ? tabWeight * raw[i] / rawTotals.get(c.tab)
                    : tabWeight * raw[i];
        }
        return weights;
    }

    Candidate pick(List<Candidate> pool)
    {
        if (pool.isEmpty())
        {
            return null;
        }
        double[] weights = weightsFor(pool);
        double sum = 0;
        for (double w : weights)
        {
            sum += w;
        }
        if (sum <= 0)
        {
            return pool.get(random.nextInt(pool.size()));
        }
        double roll = random.nextDouble() * sum;
        for (int i = 0; i < pool.size(); i++)
        {
            roll -= weights[i];
            if (roll < 0)
            {
                return pool.get(i);
            }
        }
        return pool.get(pool.size() - 1);
    }

    /**
     * Starts the roll. If the game-screen roll is off, or nobody is logged
     * in, onDone runs straight away and only the side panel shows a result.
     */
    void startRoll(List<Candidate> pool, Candidate winner, Runnable onDone)
    {
        if (!config.showOverlay() || overlay == null)
        {
            onDone.run();
            return;
        }
        if (client.getGameState() != GameState.LOGGED_IN)
        {
            setStatus("Not logged in, so the roll is skipped. Result shown below.", false);
            onDone.run();
            return;
        }
        overlay.start(pool, weightsFor(pool), winner, onDone, config.overlayHoldSeconds());

        // Key presses go to whatever has keyboard focus. After clicking Spin that is the side panel,
        // so hand focus to the game screen, otherwise SPACE would never reach the roll.
        SwingUtilities.invokeLater(() ->
        {
            java.awt.Canvas canvas = client.getCanvas();
            if (canvas != null)
            {
                canvas.requestFocusInWindow();
            }
        });
    }

    // ------------------------------------------------------------------
    // Game-screen roll overlay
    // ------------------------------------------------------------------

    static class Roll
    {
        final List<Candidate> slots;
        final int cols;
        final int rows;
        final int winnerSlot;
        final int[] path;
        final double[] times;
        final long begin;
        final long holdMs;
        final Candidate winner;
        final Runnable onDone;
        final Map<Integer, AsyncBufferedImage> images;
        volatile boolean finished;
        long finishedAt;

        Roll(List<Candidate> slots, int cols, int rows, int winnerSlot, int[] path, double[] times,
             long begin, long holdMs, Candidate winner, Runnable onDone, Map<Integer, AsyncBufferedImage> images)
        {
            this.slots = slots;
            this.cols = cols;
            this.rows = rows;
            this.winnerSlot = winnerSlot;
            this.path = path;
            this.times = times;
            this.begin = begin;
            this.holdMs = holdMs;
            this.winner = winner;
            this.onDone = onDone;
            this.images = images;
        }
    }

    /**
     * The roll is drawn like an old-school interface: a stone frame around a
     * collection-log style page of inventory slots. A yellow cursor hops from
     * slot to slot, slowing down until it lands on the winner, which then
     * flies to the middle of the page and grows.
     */
    static class RouletteOverlay extends Overlay
    {
        static final int SLOT_W = 50;
        static final int SLOT_H = 46;
        static final int GAP = 4;
        static final int FRAME = 6;
        /** Height of everything in the panel except the slot grid (title, margins, caption). */
        static final int CHROME_H = 132;
        static final long INTRO_MS = 800;
        static final long ROLL_MS = 4600;
        static final long REVEAL_MS = 700;

        static final Color EDGE = new Color(0x120E08);
        static final Color STONE = new Color(0x6E634B);
        static final Color STONE_LIGHT = new Color(0x9A8D6E);
        static final Color STONE_DARK = new Color(0x3F3726);
        static final Color RIVET = new Color(0xB9AB87);
        static final Color PANEL_BG = new Color(0x3E3529);
        static final Color INSET_BG = new Color(0x2F281F);
        static final Color SLOT_BG = new Color(0x2A231A);
        static final Color SLOT_LIGHT = new Color(0x5E513C);
        static final Color ORANGE = new Color(0xFF981F);
        static final Color YELLOW = new Color(0xFFFF00);
        static final Color GOLD = new Color(0xE0B040);

        private final Client client;
        private final ItemManager itemManager;
        private final Random random = new Random();
        private volatile Roll roll;
        private volatile Rectangle bounds;
        private volatile long lastDismiss;

        RouletteOverlay(LogRoulettePlugin plugin, Client client, ItemManager itemManager)
        {
            super(plugin);
            this.client = client;
            this.itemManager = itemManager;
            setPosition(OverlayPosition.DYNAMIC);
            setLayer(OverlayLayer.ABOVE_WIDGETS);
            setPriority(OverlayPriority.HIGH);
        }

        void cancel()
        {
            roll = null;
            bounds = null;
        }

        /** Closes the result panel. Only works once the roll has finished. */
        void dismiss()
        {
            Roll r = roll;
            if (r != null && r.finished)
            {
                roll = null;
                bounds = null;
                lastDismiss = System.nanoTime();
            }
        }

        boolean isOver(int x, int y)
        {
            Rectangle b = bounds;
            return roll != null && b != null && b.contains(x, y);
        }

        /** True while the finished result is up, and for a moment after it closes, so a closing SPACE is not typed. */
        boolean swallowSpace()
        {
            Roll r = roll;
            if (r != null && r.finished)
            {
                return true;
            }
            return (System.nanoTime() - lastDismiss) / 1e6 < 400;
        }

        void start(List<Candidate> pool, double[] weights, Candidate winner, Runnable onDone, int holdSeconds)
        {
            double sum = 0;
            for (double w : weights)
            {
                sum += w;
            }

            // The page is sized to the game screen: 6 slots wide (4 on a very narrow screen), up to 3 rows.
            int vw = client.getViewportWidth();
            int vh = client.getViewportHeight();
            int cols = vw >= 400 ? 6 : 4;
            int rows = Math.max(1, Math.min(3, (vh - 30 - CHROME_H + GAP) / (SLOT_H + GAP)));
            int count = cols * rows;
            int winnerSlot = random.nextInt(count);

            // Fill the page with a spread of the pool, avoiding repeats where the pool allows it.
            Set<String> used = new HashSet<>();
            List<Candidate> slots = new ArrayList<>(count);
            for (int i = 0; i < count; i++)
            {
                if (i == winnerSlot)
                {
                    slots.add(winner);
                    used.add(winner.name);
                    continue;
                }
                Candidate c = sample(pool, weights, sum);
                for (int tries = 0; tries < 12 && used.contains(c.name); tries++)
                {
                    c = sample(pool, weights, sum);
                }
                used.add(c.name);
                slots.add(c);
            }

            // The cursor's route: random hops that end on the winner.
            int steps = 30 + random.nextInt(6);
            int[] path = new int[steps + 1];
            path[0] = random.nextInt(count);
            for (int k = 1; k < steps; k++)
            {
                int next;
                do
                {
                    next = random.nextInt(count);
                }
                while (next == path[k - 1]);
                path[k] = next;
            }
            do
            {
                path[steps - 1] = random.nextInt(count);
            }
            while (path[steps - 1] == winnerSlot || path[steps - 1] == path[steps - 2]);
            path[steps] = winnerSlot;

            // Each hop waits a little longer than the last, so the cursor slows to a stop.
            double[] times = new double[steps + 1];
            double cumulative = 0;
            for (int k = 1; k <= steps; k++)
            {
                cumulative += 1 + 7 * Math.pow(k / (double) steps, 3);
                times[k] = cumulative;
            }
            for (int k = 1; k <= steps; k++)
            {
                times[k] = times[k] / cumulative * ROLL_MS;
            }

            Map<Integer, AsyncBufferedImage> images = new HashMap<>();
            for (Candidate c : slots)
            {
                int[] ids = c.previewIds();
                if (ids.length > 0 && !images.containsKey(ids[0]))
                {
                    images.put(ids[0], itemManager.getImage(ids[0]));
                }
            }

            lastDismiss = 0;
            roll = new Roll(slots, cols, rows, winnerSlot, path, times, System.nanoTime(),
                    holdSeconds * 1000L, winner, onDone, images);
        }

        private Candidate sample(List<Candidate> pool, double[] weights, double sum)
        {
            if (sum <= 0)
            {
                return pool.get(random.nextInt(pool.size()));
            }
            double pickAt = random.nextDouble() * sum;
            for (int i = 0; i < pool.size(); i++)
            {
                pickAt -= weights[i];
                if (pickAt < 0)
                {
                    return pool.get(i);
                }
            }
            return pool.get(pool.size() - 1);
        }

        private static double clamp(double v)
        {
            return Math.max(0, Math.min(1, v));
        }

        private static double easeOutCubic(double t)
        {
            return 1 - Math.pow(1 - t, 3);
        }

        private static Color blend(Color a, Color b, double t)
        {
            return new Color(
                    (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                    (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                    (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
        }

        /** Index into the cursor path for a given time since the roll started. */
        private static int cursorIndex(Roll r, double rollMs)
        {
            int idx = 0;
            for (int k = 0; k < r.times.length; k++)
            {
                if (r.times[k] <= rollMs)
                {
                    idx = k;
                }
            }
            return idx;
        }

        @Override
        public Dimension render(Graphics2D graphics)
        {
            Roll r = roll;
            if (r == null)
            {
                bounds = null;
                return null;
            }

            long now = System.nanoTime();
            double elapsed = (now - r.begin) / 1e6;
            double rollMs = elapsed - INTRO_MS;
            double revealT = clamp((rollMs - ROLL_MS) / REVEAL_MS);

            if (rollMs >= ROLL_MS && !r.finished)
            {
                r.finishedAt = now;
                r.finished = true;
                r.onDone.run();
            }
            if (r.finished && (now - r.finishedAt) / 1e6 > r.holdMs)
            {
                roll = null;
                bounds = null;
                return null;
            }

            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);

            int vx = client.getViewportXOffset();
            int vy = client.getViewportYOffset();
            int vw = client.getViewportWidth();
            int vh = client.getViewportHeight();

            int gridW = r.cols * (SLOT_W + GAP) - GAP;
            int gridH = r.rows * (SLOT_H + GAP) - GAP;
            int panelW = gridW + 2 * (FRAME + 14);
            int panelH = gridH + CHROME_H;
            int px = vx + (vw - panelW) / 2;
            int py = vy + (vh - panelH) / 2;
            bounds = new Rectangle(px, py, panelW, panelH);

            int centerX = px + panelW / 2;
            int gridX = px + (panelW - gridW) / 2;
            int gridY = py + 42;
            int captionY = gridY + gridH + 26;

            Font bold = FontManager.getRunescapeBoldFont();
            Font regular = FontManager.getRunescapeFont();
            Font small = FontManager.getRunescapeSmallFont();

            drawFrame(g, px, py, panelW, panelH);

            // title, with the usual dark and light rule under it
            g.setFont(bold);
            shadowCentered(g, "Collection Log Roulette", centerX, py + FRAME + 19, ORANGE);
            g.setColor(EDGE);
            g.drawLine(px + FRAME + 8, py + FRAME + 26, px + panelW - FRAME - 9, py + FRAME + 26);
            g.setColor(STONE_LIGHT);
            g.drawLine(px + FRAME + 8, py + FRAME + 27, px + panelW - FRAME - 9, py + FRAME + 27);

            // the sunken page the slots sit in
            g.setColor(INSET_BG);
            g.fillRect(gridX - 4, gridY - 4, gridW + 8, gridH + 8);
            g.setColor(EDGE);
            g.drawLine(gridX - 4, gridY - 4, gridX + gridW + 3, gridY - 4);
            g.drawLine(gridX - 4, gridY - 4, gridX - 4, gridY + gridH + 3);
            g.setColor(SLOT_LIGHT);
            g.drawLine(gridX - 4, gridY + gridH + 3, gridX + gridW + 3, gridY + gridH + 3);
            g.drawLine(gridX + gridW + 3, gridY - 4, gridX + gridW + 3, gridY + gridH + 3);

            // slots, which fade in one after another during the intro
            int count = r.slots.size();
            for (int i = 0; i < count; i++)
            {
                if (revealT > 0 && i == r.winnerSlot)
                {
                    continue;
                }
                double alpha = elapsed >= INTRO_MS
                        ? 1
                        : clamp(elapsed / INTRO_MS * 1.8 - (i / (double) count) * 0.8);
                if (alpha <= 0)
                {
                    continue;
                }
                int sx = gridX + (i % r.cols) * (SLOT_W + GAP);
                int sy = gridY + (i / r.cols) * (SLOT_H + GAP);
                Composite oldComposite = g.getComposite();
                if (alpha < 1)
                {
                    g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) alpha));
                }
                drawSlot(g, r, r.slots.get(i), sx, sy);
                g.setComposite(oldComposite);
            }

            if (rollMs >= 0 && revealT <= 0)
            {
                // the hopping cursor, with a short fading trail
                int idx = cursorIndex(r, rollMs);
                for (int t = 2; t >= 0 && idx - t >= 0; t--)
                {
                    int slot = r.path[idx - t];
                    int sx = gridX + (slot % r.cols) * (SLOT_W + GAP);
                    int sy = gridY + (slot / r.cols) * (SLOT_H + GAP);
                    int a = t == 0 ? 80 : (t == 1 ? 45 : 22);
                    g.setColor(new Color(255, 255, 0, a));
                    g.fillRect(sx, sy, SLOT_W, SLOT_H);
                    if (t == 0)
                    {
                        g.setColor(YELLOW);
                        g.setStroke(new BasicStroke(2f));
                        g.drawRect(sx + 1, sy + 1, SLOT_W - 2, SLOT_H - 2);
                    }
                }

                // the name of whatever the cursor is on, like a tooltip
                g.setFont(regular);
                FontMetrics fm = g.getFontMetrics();
                String hovered = r.slots.get(r.path[idx]).name;
                shadowCentered(g, ellipsize(hovered, fm, panelW - 40), centerX, captionY, Color.WHITE);
            }

            if (revealT > 0)
            {
                // dim the page, then the winning slot flies to the middle and grows
                g.setColor(new Color(10, 8, 5, (int) (185 * revealT)));
                g.fillRect(gridX - 4, gridY - 4, gridW + 8, gridH + 8);

                double e = easeOutCubic(revealT);
                double maxScale = Math.max(1.0, Math.min(2.6, gridH * 0.96 / SLOT_H));
                double scale = 1 + (maxScale - 1) * e;
                double fromX = gridX + (r.winnerSlot % r.cols) * (SLOT_W + GAP) + SLOT_W / 2.0;
                double fromY = gridY + (r.winnerSlot / r.cols) * (SLOT_H + GAP) + SLOT_H / 2.0;
                double toX = gridX + gridW / 2.0;
                double toY = gridY + gridH / 2.0;
                double cx = fromX + (toX - fromX) * e;
                double cy = fromY + (toY - fromY) * e;

                Color cat = categoryColor(r.winner.tab);
                double pulse = 0.5 + 0.5 * Math.sin(elapsed / 140.0);

                AffineTransform saved = g.getTransform();
                g.translate(cx, cy);
                g.scale(scale, scale);
                for (int i = 5; i >= 1; i--)
                {
                    g.setColor(new Color(cat.getRed(), cat.getGreen(), cat.getBlue(), 26));
                    g.setStroke(new BasicStroke(i * 1.6f));
                    g.drawRect(-SLOT_W / 2, -SLOT_H / 2, SLOT_W, SLOT_H);
                }
                drawSlot(g, r, r.winner, -SLOT_W / 2, -SLOT_H / 2);
                g.setColor(blend(GOLD, cat.brighter(), pulse));
                g.setStroke(new BasicStroke(1.5f));
                g.drawRect(-SLOT_W / 2, -SLOT_H / 2, SLOT_W, SLOT_H);
                g.setTransform(saved);

                // caption: the name, then where it drops from (or what is still missing)
                int alpha = (int) (255 * revealT);
                g.setFont(bold);
                FontMetrics fm = g.getFontMetrics();
                shadowCentered(g, ellipsize(r.winner.name, fm, panelW - 40), centerX, captionY,
                        new Color(ORANGE.getRed(), ORANGE.getGreen(), ORANGE.getBlue(), alpha));

                g.setFont(small);
                fm = g.getFontMetrics();
                int lineY = captionY + 18;
                for (String text : captionLines(r.winner))
                {
                    shadowCentered(g, ellipsize(text, fm, panelW - 40), centerX, lineY,
                            new Color(YELLOW.getRed(), YELLOW.getGreen(), YELLOW.getBlue(), alpha));
                    lineY += 15;
                }
                shadowCentered(g, "Left-click to close", centerX, lineY + 2, new Color(200, 192, 170, alpha));
            }

            g.dispose();
            return null;
        }

        /** The lines under the winner's name. The category is left out: the colour of the slot already shows it. */
        private static List<String> captionLines(Candidate c)
        {
            List<String> lines = new ArrayList<>();
            if (c.itemId > 0)
            {
                lines.add("Drops from: " + sourceText(c.sources, 3));
                return lines;
            }
            lines.add(c.obtained + " / " + c.total + " obtained");
            if (!c.missingItems.isEmpty())
            {
                List<String> names = new ArrayList<>();
                for (Item item : c.missingItems)
                {
                    names.add(item.name);
                }
                lines.add("Still missing: " + sourceText(names, 3));
            }
            return lines;
        }

        private static void drawFrame(Graphics2D g, int x, int y, int w, int h)
        {
            g.setColor(EDGE);
            g.fillRect(x, y, w, h);
            g.setColor(STONE);
            g.fillRect(x + 1, y + 1, w - 2, h - 2);
            g.setColor(STONE_LIGHT);
            g.drawLine(x + 1, y + 1, x + w - 2, y + 1);
            g.drawLine(x + 1, y + 1, x + 1, y + h - 2);
            g.setColor(STONE_DARK);
            g.drawLine(x + 1, y + h - 2, x + w - 2, y + h - 2);
            g.drawLine(x + w - 2, y + 1, x + w - 2, y + h - 2);

            g.setColor(EDGE);
            g.fillRect(x + FRAME - 1, y + FRAME - 1, w - 2 * FRAME + 2, h - 2 * FRAME + 2);
            g.setColor(PANEL_BG);
            g.fillRect(x + FRAME, y + FRAME, w - 2 * FRAME, h - 2 * FRAME);
            g.setPaint(new GradientPaint(0, y + FRAME, new Color(255, 255, 255, 14),
                    0, y + h - FRAME, new Color(0, 0, 0, 40)));
            g.fillRect(x + FRAME, y + FRAME, w - 2 * FRAME, h - 2 * FRAME);

            g.setColor(RIVET);
            g.fillRect(x + 2, y + 2, 2, 2);
            g.fillRect(x + w - 4, y + 2, 2, 2);
            g.fillRect(x + 2, y + h - 4, 2, 2);
            g.fillRect(x + w - 4, y + h - 4, 2, 2);
        }

        /** One inventory-style slot holding a picture of the item, with a small square in the category colour. */
        private void drawSlot(Graphics2D g, Roll r, Candidate c, int x, int y)
        {
            g.setColor(SLOT_BG);
            g.fillRect(x, y, SLOT_W, SLOT_H);
            g.setColor(EDGE);
            g.drawLine(x, y, x + SLOT_W - 1, y);
            g.drawLine(x, y, x, y + SLOT_H - 1);
            g.setColor(SLOT_LIGHT);
            g.drawLine(x, y + SLOT_H - 1, x + SLOT_W - 1, y + SLOT_H - 1);
            g.drawLine(x + SLOT_W - 1, y, x + SLOT_W - 1, y + SLOT_H - 1);

            int[] ids = c.previewIds();
            AsyncBufferedImage img = ids.length > 0 ? r.images.get(ids[0]) : null;
            if (img != null)
            {
                g.drawImage(img, x + (SLOT_W - img.getWidth()) / 2, y + (SLOT_H - img.getHeight()) / 2, null);
            }
            else
            {
                g.setFont(FontManager.getRunescapeBoldFont());
                String letter = c.name.isEmpty() ? "?" : c.name.substring(0, 1).toUpperCase();
                shadowCentered(g, letter, x + SLOT_W / 2, y + SLOT_H / 2 + 6, ORANGE);
            }

            g.setColor(Color.BLACK);
            g.fillRect(x + 3, y + 3, 7, 7);
            g.setColor(categoryColor(c.tab).brighter());
            g.fillRect(x + 4, y + 4, 5, 5);
        }

        /** Text with the black drop shadow used all over the game. */
        private static void shadowCentered(Graphics2D g, String text, int centerX, int baseline, Color color)
        {
            FontMetrics fm = g.getFontMetrics();
            int x = centerX - fm.stringWidth(text) / 2;
            g.setColor(new Color(0, 0, 0, color.getAlpha()));
            g.drawString(text, x + 1, baseline + 1);
            g.setColor(color);
            g.drawString(text, x, baseline);
        }

        private static String ellipsize(String s, FontMetrics fm, int maxWidth)
        {
            if (fm.stringWidth(s) <= maxWidth)
            {
                return s;
            }
            String ell = "\u2026";
            while (s.length() > 1 && fm.stringWidth(s + ell) > maxWidth)
            {
                s = s.substring(0, s.length() - 1);
            }
            return s + ell;
        }
    }

    // ------------------------------------------------------------------
    // Side panel
    // ------------------------------------------------------------------

    static class LogRoulettePanel extends PluginPanel
    {
        private static final Color ERROR_RED = new Color(0xE74C3C);

        private final LogRoulettePlugin plugin;

        private final JTextField usernameField;
        private final JButton loadButton = new JButton("Load");
        private final JLabel summaryLabel = new JLabel();
        private final JLabel resultLabel = new JLabel(" ", SwingConstants.CENTER);
        private final JLabel detailLabel = new JLabel(" ", SwingConstants.CENTER);
        private final JLabel singleIcon = new JLabel();
        private final JLabel missingCaption = new JLabel(" ", SwingConstants.CENTER);
        private final JPanel iconGrid = new JPanel(new GridLayout(0, 5, 2, 2));
        private final JPanel gridHolder = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        private final JLabel statusLabel = new JLabel();
        private final JButton spinButton = new JButton("Spin");
        private final JButton wikiButton = new JButton("Open wiki page");
        private final JButton advancedButton = new JButton("Advanced \u25B8");
        private final JPanel advancedPanel = new JPanel();
        private final JRadioButton activityMode = new JRadioButton("Activity");
        private final JRadioButton itemMode = new JRadioButton("Specific item");

        private Candidate current;
        private boolean spinning;
        private Timer watchdog;

        LogRoulettePanel(LogRoulettePlugin plugin)
        {
            this.plugin = plugin;
            this.usernameField = new JTextField(plugin.savedUsername());

            setLayout(new BorderLayout());
            setBorder(new EmptyBorder(10, 10, 10, 10));

            JPanel body = new JPanel();
            body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));

            JLabel title = new JLabel("Collection Log Roulette", SwingConstants.CENTER);
            title.setFont(title.getFont().deriveFont(Font.BOLD, 14f));
            title.setAlignmentX(Component.CENTER_ALIGNMENT);

            // ---- RuneProfile name ----
            JLabel nameHeader = new JLabel("RuneProfile name");
            nameHeader.setFont(nameHeader.getFont().deriveFont(Font.BOLD));
            nameHeader.setAlignmentX(Component.LEFT_ALIGNMENT);

            usernameField.setToolTipText("The player whose collection log you want to roll for");
            usernameField.addActionListener(e -> load());
            loadButton.addActionListener(e -> load());

            JPanel nameRow = new JPanel(new BorderLayout(4, 0));
            nameRow.add(usernameField, BorderLayout.CENTER);
            nameRow.add(loadButton, BorderLayout.EAST);
            nameRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            nameRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

            JPanel nameBlock = new JPanel();
            nameBlock.setLayout(new BoxLayout(nameBlock, BoxLayout.Y_AXIS));
            nameBlock.setAlignmentX(Component.CENTER_ALIGNMENT);
            nameBlock.add(nameHeader);
            nameBlock.add(Box.createVerticalStrut(2));
            nameBlock.add(nameRow);

            // ---- mode ----
            JLabel modeHeader = new JLabel("Land on");
            modeHeader.setFont(modeHeader.getFont().deriveFont(Font.BOLD));
            modeHeader.setAlignmentX(Component.LEFT_ALIGNMENT);

            ButtonGroup modeGroup = new ButtonGroup();
            modeGroup.add(activityMode);
            modeGroup.add(itemMode);
            boolean startInItemMode = plugin.isItemMode();
            activityMode.setSelected(!startInItemMode);
            itemMode.setSelected(startInItemMode);
            activityMode.setToolTipText("Pick a collection log page, such as Maggot King");
            itemMode.setToolTipText("Pick one specific item you are missing, such as Elder venator fang");
            activityMode.addActionListener(e -> changeMode());
            itemMode.addActionListener(e -> changeMode());

            JPanel modePanel = new JPanel(new GridLayout(1, 2, 4, 0));
            modePanel.add(activityMode);
            modePanel.add(itemMode);
            modePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
            modePanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));

            JPanel modeBlock = new JPanel();
            modeBlock.setLayout(new BoxLayout(modeBlock, BoxLayout.Y_AXIS));
            modeBlock.setAlignmentX(Component.CENTER_ALIGNMENT);
            modeBlock.add(modeHeader);
            modeBlock.add(modePanel);

            summaryLabel.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
            summaryLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

            // ---- category checkboxes ----
            JLabel categoriesHeader = new JLabel("Include categories");
            categoriesHeader.setFont(categoriesHeader.getFont().deriveFont(Font.BOLD));
            categoriesHeader.setAlignmentX(Component.LEFT_ALIGNMENT);

            JPanel categoriesPanel = new JPanel();
            categoriesPanel.setLayout(new BoxLayout(categoriesPanel, BoxLayout.Y_AXIS));
            categoriesPanel.setAlignmentX(Component.CENTER_ALIGNMENT);
            categoriesPanel.add(categoriesHeader);
            for (String tab : TABS)
            {
                JCheckBox box = new JCheckBox(tab, plugin.isTabEnabled(tab));
                box.setForeground(categoryColor(tab).brighter());
                box.setAlignmentX(Component.LEFT_ALIGNMENT);
                box.addActionListener(e ->
                {
                    plugin.setTabEnabled(tab, box.isSelected());
                    updateSummary();
                });
                categoriesPanel.add(box);
            }

            JCheckBox equalBox = new JCheckBox("Equal chance per category", plugin.isEqualCategories());
            equalBox.setToolTipText("Every category is equally likely, however many pages or items it has");
            equalBox.setAlignmentX(Component.LEFT_ALIGNMENT);
            equalBox.addActionListener(e ->
            {
                plugin.setEqualCategories(equalBox.isSelected());
                updateSummary();
            });
            categoriesPanel.add(Box.createVerticalStrut(4));
            categoriesPanel.add(equalBox);

            // ---- advanced: per-category chance multipliers ----
            advancedButton.setAlignmentX(Component.CENTER_ALIGNMENT);
            advancedButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));

            advancedPanel.setLayout(new BoxLayout(advancedPanel, BoxLayout.Y_AXIS));
            advancedPanel.setAlignmentX(Component.CENTER_ALIGNMENT);
            advancedPanel.setVisible(false);

            JLabel hint = new JLabel("<html><div style='width:170px'>Chance multiplier for a category. "
                    + "1.0 is normal, 2.0 is twice as likely, 0 removes it. With equal chance turned off, "
                    + "it applies to each page or item instead.</div></html>");
            hint.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
            hint.setAlignmentX(Component.LEFT_ALIGNMENT);
            advancedPanel.add(hint);
            advancedPanel.add(Box.createVerticalStrut(6));

            for (String tab : TABS)
            {
                JPanel row = new JPanel(new BorderLayout());
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

                JSpinner spinner = new JSpinner(new SpinnerNumberModel(plugin.getTabWeight(tab), 0.0, 10.0, 0.25));
                spinner.setPreferredSize(new Dimension(70, spinner.getPreferredSize().height));
                spinner.addChangeListener(e ->
                {
                    plugin.setTabWeight(tab, ((Number) spinner.getValue()).doubleValue());
                    updateSummary();
                });

                JLabel name = new JLabel(tab);
                name.setForeground(categoryColor(tab).brighter());
                row.add(name, BorderLayout.WEST);
                row.add(spinner, BorderLayout.EAST);
                advancedPanel.add(row);
                advancedPanel.add(Box.createVerticalStrut(4));
            }

            advancedButton.addActionListener(e ->
            {
                boolean show = !advancedPanel.isVisible();
                advancedPanel.setVisible(show);
                advancedButton.setText("Advanced " + (show ? "\u25BE" : "\u25B8"));
                revalidate();
                repaint();
            });

            // ---- result card ----
            resultLabel.setFont(resultLabel.getFont().deriveFont(Font.BOLD, 16f));
            resultLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

            detailLabel.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
            detailLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

            singleIcon.setHorizontalAlignment(SwingConstants.CENTER);
            singleIcon.setAlignmentX(Component.CENTER_ALIGNMENT);
            singleIcon.setVisible(false);

            missingCaption.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
            missingCaption.setAlignmentX(Component.CENTER_ALIGNMENT);
            missingCaption.setVisible(false);

            gridHolder.add(iconGrid);
            gridHolder.setAlignmentX(Component.CENTER_ALIGNMENT);
            gridHolder.setVisible(false);

            statusLabel.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
            statusLabel.setAlignmentX(Component.CENTER_ALIGNMENT);

            for (JButton b : new JButton[]{spinButton, wikiButton})
            {
                b.setAlignmentX(Component.CENTER_ALIGNMENT);
                b.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
            }
            spinButton.setFont(spinButton.getFont().deriveFont(Font.BOLD));
            spinButton.setFocusable(false);
            wikiButton.setEnabled(false);

            spinButton.addActionListener(e -> spin());
            wikiButton.addActionListener(e -> openWiki());

            body.add(title);
            body.add(Box.createVerticalStrut(10));
            body.add(nameBlock);
            body.add(Box.createVerticalStrut(10));
            body.add(modeBlock);
            body.add(Box.createVerticalStrut(10));
            body.add(categoriesPanel);
            body.add(Box.createVerticalStrut(8));
            body.add(advancedButton);
            body.add(Box.createVerticalStrut(6));
            body.add(advancedPanel);
            body.add(Box.createVerticalStrut(10));
            body.add(summaryLabel);
            body.add(Box.createVerticalStrut(6));
            body.add(spinButton);
            body.add(Box.createVerticalStrut(12));
            body.add(resultLabel);
            body.add(Box.createVerticalStrut(4));
            body.add(detailLabel);
            body.add(Box.createVerticalStrut(6));
            body.add(singleIcon);
            body.add(missingCaption);
            body.add(Box.createVerticalStrut(4));
            body.add(gridHolder);
            body.add(Box.createVerticalStrut(10));
            body.add(wikiButton);
            body.add(Box.createVerticalStrut(12));
            body.add(statusLabel);

            add(body, BorderLayout.NORTH);

            setStatus("Enter a RuneProfile name and press Load.", false);
            updateSummary();
        }

        private static String html(String text)
        {
            String safe = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            return "<html><div style='text-align:center;width:170px'>" + safe + "</div></html>";
        }

        void setStatus(String message, boolean error)
        {
            SwingUtilities.invokeLater(() ->
            {
                statusLabel.setForeground(error ? ERROR_RED : ColorScheme.LIGHT_GRAY_COLOR);
                statusLabel.setText(html(message));
            });
        }

        void updateSummary()
        {
            SwingUtilities.invokeLater(() ->
            {
                List<Candidate> pool = plugin.getCandidates();
                String noun = plugin.isItemMode() ? "item" : "page";
                summaryLabel.setText(html(pool.size() + " " + noun + (pool.size() == 1 ? "" : "s") + " on the wheel"));
            });
        }

        private void load()
        {
            if (spinning)
            {
                return;
            }
            clearResult();
            plugin.loadProfile(usernameField.getText(), null);
        }

        private void changeMode()
        {
            plugin.setItemMode(itemMode.isSelected());
            clearResult();
            updateSummary();
        }

        private void clearResult()
        {
            current = null;
            resultLabel.setText(" ");
            detailLabel.setText(" ");
            singleIcon.setIcon(null);
            singleIcon.setVisible(false);
            missingCaption.setVisible(false);
            iconGrid.removeAll();
            gridHolder.setVisible(false);
            wikiButton.setEnabled(false);
            revalidate();
            repaint();
        }

        private void spin()
        {
            if (spinning)
            {
                return;
            }
            String typed = usernameField.getText();
            if (normalizeName(typed).isEmpty())
            {
                clearResult();
                setStatus(ERROR_NO_USERNAME, true);
                return;
            }
            if (!plugin.hasDataFor(typed))
            {
                clearResult();
                plugin.loadProfile(typed, this::spin);
                return;
            }

            List<Candidate> pool = plugin.getCandidates();
            clearResult();
            if (pool.isEmpty())
            {
                detailLabel.setText(html("Nothing to spin. Turn on more categories, or everything in them is already obtained."));
                return;
            }

            Candidate winner = plugin.pick(pool);
            spinning = true;
            spinButton.setEnabled(false);

            // Safety net: never leave the Spin button disabled if the roll cannot finish.
            watchdog = new Timer(25000, e -> finishRoll(winner));
            watchdog.setRepeats(false);
            watchdog.start();

            plugin.startRoll(pool, winner, () -> SwingUtilities.invokeLater(() -> finishRoll(winner)));
        }

        private void finishRoll(Candidate winner)
        {
            if (!spinning)
            {
                return;
            }
            spinning = false;
            if (watchdog != null)
            {
                watchdog.stop();
            }
            spinButton.setEnabled(true);
            showResult(winner);
            updateSummary();
        }

        private void showResult(Candidate winner)
        {
            current = winner;
            resultLabel.setText(html(winner.name));
            iconGrid.removeAll();

            if (winner.itemId > 0)
            {
                detailLabel.setText(html(winner.tab + " \u00B7 " + sourceText(winner.sources, 3)));
                singleIcon.setIcon(null);
                plugin.attachIcon(winner.itemId, singleIcon, winner.name);
                singleIcon.setVisible(true);
                missingCaption.setVisible(false);
                gridHolder.setVisible(false);
            }
            else
            {
                detailLabel.setText(html(winner.tab + " \u00B7 " + winner.obtained + " / " + winner.total));
                singleIcon.setVisible(false);

                int totalMissing = winner.missingItems.size();
                int shown = Math.min(15, totalMissing);
                for (int i = 0; i < shown; i++)
                {
                    Item item = winner.missingItems.get(i);
                    JLabel icon = new JLabel();
                    icon.setHorizontalAlignment(SwingConstants.CENTER);
                    plugin.attachIcon(item.id, icon, item.name);
                    iconGrid.add(icon);
                }
                String caption = "Still missing" + (totalMissing > shown
                        ? " (showing " + shown + " of " + totalMissing + ")" : "");
                missingCaption.setText(html(caption));
                missingCaption.setVisible(shown > 0);
                gridHolder.setVisible(shown > 0);
            }

            wikiButton.setEnabled(true);
            revalidate();
            repaint();
        }

        private void openWiki()
        {
            if (current == null)
            {
                return;
            }
            String query = URLEncoder.encode(current.name, StandardCharsets.UTF_8);
            LinkBrowser.browse("https://oldschool.runescape.wiki/?search=" + query);
        }
    }
}
