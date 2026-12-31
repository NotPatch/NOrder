package com.notpatch.nOrder;

import com.notpatch.nOrder.command.OrderAdminCommand;
import com.notpatch.nOrder.command.OrderCommand;
import com.notpatch.nOrder.database.DatabaseManager;
import com.notpatch.nOrder.gui.NewOrderMenu;
import com.notpatch.nOrder.gui.OrderDetailsMenu;
import com.notpatch.nOrder.hook.LuckPermsHook;
import com.notpatch.nOrder.hook.Metrics;
import com.notpatch.nOrder.hook.PlaceholderHook;
import com.notpatch.nOrder.listener.ChatInputListener;
import com.notpatch.nOrder.listener.PlayerJoinListener;
import com.notpatch.nOrder.manager.*;
import com.notpatch.nlib.NLib;
import com.notpatch.nlib.compatibility.NCompatibility;
import com.notpatch.nlib.fastinv.FastInv;
import com.notpatch.nlib.libs.morepaperlib.MorePaperLib;
import lombok.Getter;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class NOrder extends JavaPlugin {

    @Getter
    private static NOrder instance;

    @Getter
    private DatabaseManager databaseManager;

    @Getter
    private OrderManager orderManager;

    @Getter
    private PlayerStatisticsManager playerStatsManager;

    @Getter
    private ConfigurationManager configurationManager;

    private Economy economy;

    @Getter
    private LanguageLoader languageLoader;

    @Getter
    private ChatInputManager chatInputManager;

    @Getter
    private NewOrderMenuManager newOrderMenuManager;

    @Getter
    private WebhookManager webhookManager;

    @Getter
    private Metrics metrics;

    @Getter
    private MorePaperLib morePaperLib;

    @Getter
    private OrderLogger orderLogger;

    @Getter
    private LuckPermsHook luckPermsHook;

    @Getter
    private CustomItemManager customItemManager;

    @Getter
    private DynamicMenuManager dynamicMenuManager;

    @Override
    public void onEnable() {
        instance = this;

        NLib.initialize(this);
        morePaperLib = NLib.getMorePaperLib();
        NCompatibility compatibility = new NCompatibility();
        compatibility.
                checkBukkit("Paper", "Purpur", "Leaf", "Folia")
                .checkVersion("1.21.4", "26.4")
                .checkPlugin("PlaceholderAPI", false)
                .onSuccess(() -> {
                    new PlaceholderHook(this).register();
                })
                .checkPlugin("Vault", true)
                .onSuccess(() -> {
                    if (NLib.getInstance().getPlugin().getServer().getPluginManager().getPlugin("Vault") == null) {
                        return;
                    }
                    RegisteredServiceProvider<net.milkbowl.vault.economy.Economy> rsp = NLib.getInstance().getPlugin().getServer().getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
                    if (rsp == null) {
                        return;
                    }
                    economy = rsp.getProvider();
                })
                .checkPlugin("LuckPerms", false)
                .onSuccess(() -> {
                    luckPermsHook = new LuckPermsHook();
                });

        saveDefaultConfig();
        saveConfig();

        configurationManager = new ConfigurationManager();
        configurationManager.loadConfigurations();

        databaseManager = new DatabaseManager(this);
        databaseManager.connect();
        databaseManager.createTables();

        orderLogger = new OrderLogger(this);

        languageLoader = new LanguageLoader();
        languageLoader.loadLangs();

        Settings.loadSettings();

        orderManager = new OrderManager(this);
        orderManager.loadOrders();

        playerStatsManager = new PlayerStatisticsManager(this);
        playerStatsManager.loadStatistics();

        orderManager.startCleanupTask();
        orderManager.startAutoSaveTask();

        webhookManager = new WebhookManager(this);
        webhookManager.loadWebhooks();

        compatibility.validate();
        if (!isEnabled()) {
            // A required check failed and the plugin was disabled
            return;
        }

        customItemManager = new CustomItemManager();

        Settings.loadCustomItems();

        dynamicMenuManager = new DynamicMenuManager(this);

        chatInputManager = new ChatInputManager();
        newOrderMenuManager = new NewOrderMenuManager();

        getServer().getPluginManager().registerEvents(new NewOrderMenu(), this);
        getServer().getPluginManager().registerEvents(new PlayerJoinListener(), this);

        registerCommand("order", Settings.ORDER_ALIASES, new OrderCommand());
        registerCommand("orderadmin", Settings.ORDER_ADMIN_ALIASES, new OrderAdminCommand());

        getServer().getPluginManager().registerEvents(new ChatInputListener(this), this);

        metrics = new Metrics(this, 27885);

        UpdateChecker updateChecker = new UpdateChecker(this);
        updateChecker.checkUpdates();


    }

    @Override
    public void onDisable() {
        closeOpenMenus();
        // disconnect() below waits until these saves are written
        if (orderManager != null) orderManager.saveOrders();
        if (playerStatsManager != null) playerStatsManager.saveStatistics();
        if (databaseManager != null) databaseManager.disconnect();
        if (configurationManager != null) configurationManager.saveConfigurations();
        if (morePaperLib != null) morePaperLib.scheduling().cancelGlobalTasks();
        if (metrics != null) metrics.shutdown();
    }

    /**
     * The server skips a plugin's own event handlers while it is being disabled, so closing the menus is not
     * enough: items waiting in a delivery menu have to be handed back here.
     */
    private void closeOpenMenus() {
        for (Player player : getServer().getOnlinePlayers()) {
            try {
                InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder();
                if (!(holder instanceof FastInv)) continue;
                if (holder instanceof OrderDetailsMenu menu) menu.returnItems(player);
                player.closeInventory();
            } catch (RuntimeException e) {
                getLogger().warning("Could not close the open menu of " + player.getName() + ": " + e);
            }
        }
    }

    /**
     * Looked up again while missing, because the economy plugin may be enabled after NOrder.
     *
     * @return the economy, or null if none is registered
     */
    public Economy getEconomy() {
        if (economy == null) {
            RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
            if (rsp != null) economy = rsp.getProvider();
        }
        return economy;
    }

}
