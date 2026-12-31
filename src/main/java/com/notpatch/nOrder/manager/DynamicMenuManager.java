package com.notpatch.nOrder.manager;

import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.gui.DynamicMenu;
import com.notpatch.nOrder.gui.MainOrderMenu;
import com.notpatch.nOrder.gui.YourOrdersMenu;
import com.notpatch.nOrder.util.PlayerUtil;
import com.notpatch.nlib.util.NLogger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class DynamicMenuManager {

    private final NOrder main;
    private final Map<String, ConfigurationSection> menuConfigs = new HashMap<>();

    public DynamicMenuManager(NOrder main) {
        this.main = main;
        loadMenus();
    }

    public void loadMenus() {
        menuConfigs.clear();

        ConfigurationSection section = main.getConfigurationManager()
                .getMenuConfiguration().getConfiguration()
                .getConfigurationSection("dynamic-menus");

        if (section == null) {
            NLogger.info("No dynamic-menus section found in menu.yml — skipping.");
            return;
        }

        for (String key : section.getKeys(false)) {
            ConfigurationSection menuSection = section.getConfigurationSection(key);
            if (menuSection != null) {
                menuConfigs.put(key, menuSection);
            }
        }

        NLogger.info("Loaded " + menuConfigs.size() + " dynamic menu(s).");
    }

    public ConfigurationSection getMenuConfig(String menuId) {
        return menuConfigs.get(menuId);
    }

    public boolean hasMenu(String menuId) {
        return menuConfigs.containsKey(menuId);
    }

    public Set<String> getMenuIds() {
        return menuConfigs.keySet();
    }

    public void openMenuById(Player player, String menuId) {
        if (menuId == null || menuId.isEmpty() || menuId.equalsIgnoreCase("none")) return;

        PlayerUtil.run(player, () -> {
            switch (menuId.toLowerCase(Locale.ROOT)) {
                case "main-orders" -> new MainOrderMenu(player).open(player);
                case "your-orders" -> new YourOrdersMenu(player).open(player);
                case "new-order" -> main.getNewOrderMenuManager().getOrCreateMenu(player).open(player);
                default -> {
                    if (hasMenu(menuId)) {
                        new DynamicMenu(menuId, getMenuConfig(menuId)).open(player);
                    } else {
                        NLogger.warn("Attempted to open unknown menu ID: " + menuId);
                    }
                }
            }
        });
    }

}
