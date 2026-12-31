package com.notpatch.nOrder.gui;

import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.util.ItemStackHelper;
import com.notpatch.nlib.effect.NSound;
import com.notpatch.nlib.fastinv.FastInv;
import com.notpatch.nlib.util.ColorUtil;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

public class DynamicMenu extends FastInv {

    private final NOrder main = NOrder.getInstance();
    private final ConfigurationSection section;
    private final String menuId;
    private final boolean backOnClose;
    private final String parentMenuId;
    private boolean closedByAction = false;

    public DynamicMenu(String menuId, ConfigurationSection section) {
        super(section.getInt("size", 27), ColorUtil.hexColor(section.getString("title", "&lMenu")));
        this.section = section;
        this.menuId = menuId;
        this.backOnClose = section.getBoolean("back-on-close", false);
        this.parentMenuId = section.getString("parent-menu-id", null);
        buildMenu();
    }

    private void buildMenu() {
        ConfigurationSection itemsSection = section.getConfigurationSection("items");
        if (itemsSection == null) return;

        for (String key : itemsSection.getKeys(false)) {
            ConfigurationSection itemSection = itemsSection.getConfigurationSection(key);
            if (itemSection == null) continue;

            String action = itemSection.getString("action", "");

            if (itemSection.contains("slot")) {
                int slot = itemSection.getInt("slot");
                ItemStack item = ItemStackHelper.fromSection(itemSection);
                setItem(slot, item, e -> handleAction(action, (Player) e.getWhoClicked()));
            } else if (itemSection.contains("slots")) {
                List<Integer> slots = parseSlots(itemSection.getString("slots", ""));
                ItemStack item = ItemStackHelper.fromSection(itemSection);
                for (int slot : slots) {
                    setItem(slot, item, e -> handleAction(action, (Player) e.getWhoClicked()));
                }
            }
        }
    }

    private void handleAction(String action, Player player) {
        if (action == null || action.isEmpty() || action.equals("none")) return;

        closedByAction = true;

        if (action.startsWith("open-menu:")) {
            String targetId = action.substring("open-menu:".length()).trim();
            player.closeInventory();
            main.getDynamicMenuManager().openMenuById(player, targetId);
        } else {
            player.closeInventory();
            main.getDynamicMenuManager().openMenuById(player, action);
        }
    }

    @Override
    protected void onClose(InventoryCloseEvent event) {
        super.onClose(event);
        if (closedByAction) return;
        if (!backOnClose) return;
        if (parentMenuId == null || parentMenuId.isEmpty()) return;

        Player player = (Player) event.getPlayer();
        main.getDynamicMenuManager().openMenuById(player, parentMenuId);
    }

    @Override
    protected void onClick(InventoryClickEvent event) {
        event.setCancelled(true);
        Player player = (Player) event.getWhoClicked();
        if (event.getCursor().getType() != Material.AIR) {
            NSound.click(player);
        }
    }

    @Override
    protected void onDrag(InventoryDragEvent event) {
        event.setCancelled(true);
    }

    private List<Integer> parseSlots(String slotsString) {
        List<Integer> slots = new ArrayList<>();
        if (slotsString == null || slotsString.isBlank()) return slots;

        slotsString = slotsString.replace("[", "").replace("]", "");

        for (String part : slotsString.split(",")) {
            part = part.trim();
            if (part.contains("-")) {
                String[] range = part.split("-");
                try {
                    int start = Integer.parseInt(range[0].trim());
                    int end = Integer.parseInt(range[1].trim());
                    for (int i = start; i <= end; i++) {
                        slots.add(i);
                    }
                } catch (NumberFormatException ignored) {
                }
            } else {
                try {
                    slots.add(Integer.parseInt(part));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        return slots;
    }

}
