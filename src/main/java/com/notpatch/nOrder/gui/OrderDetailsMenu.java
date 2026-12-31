package com.notpatch.nOrder.gui;

import com.notpatch.nOrder.LanguageLoader;
import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.model.Order;
import com.notpatch.nOrder.model.OrderStatus;
import com.notpatch.nOrder.util.EconomyUtil;
import com.notpatch.nOrder.util.ItemStackHelper;
import com.notpatch.nOrder.util.PlayerUtil;
import com.notpatch.nOrder.util.StringUtil;
import com.notpatch.nlib.effect.NSound;
import com.notpatch.nlib.fastinv.FastInv;
import com.notpatch.nlib.util.ColorUtil;
import lombok.Getter;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.ShulkerBox;
import org.bukkit.configuration.Configuration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

import java.util.ArrayList;
import java.util.List;

public class OrderDetailsMenu extends FastInv {

    private final NOrder main;

    private final Order order;

    @Getter
    private int itemsDelivered = 0;

    @Getter
    private double totalEarning = 0;

    private boolean processed = false;
    private final boolean backOnClose;
    private final String parentMenuId;
    private boolean closedByAction = false;

    public OrderDetailsMenu(Order order) {
        super(54, ColorUtil.hexColor(NOrder.getInstance().getConfigurationManager().getMenuConfiguration().getConfiguration().getString("order-details-menu.title")));
        main = NOrder.getInstance();
        this.order = order;
        Configuration config = main.getConfigurationManager().getMenuConfiguration().getConfiguration();
        this.backOnClose = config.getBoolean("order-details-menu.back-on-close", false);
        this.parentMenuId = config.getString("order-details-menu.parent-menu-id", null);
    }

    @Override
    protected void onClose(InventoryCloseEvent e) {
        super.onClose(e);

        if (processed) {
            return;
        }
        processed = true;

        Player player = (Player) e.getPlayer();
        processDelivery(player);

        if (closedByAction) return;
        if (!backOnClose) return;
        if (parentMenuId == null || parentMenuId.isEmpty()) return;

        main.getDynamicMenuManager().openMenuById(player, parentMenuId);
    }

    /**
     * Gives back everything in the menu without delivering it. Needed when the plugin is disabled, because
     * the server no longer calls {@link #onClose} at that point.
     */
    public void returnItems(Player player) {
        if (processed) return;
        processed = true;
        returnMenuItems(player);
    }

    private void returnMenuItems(Player player) {
        for (int i = 0; i < getInventory().getSize(); i++) {
            ItemStack item = getInventory().getItem(i);
            if (item != null && !item.getType().isAir()) {
                getInventory().clear(i);
                PlayerUtil.giveOrDrop(player, item);
            }
        }
    }

    private void rejectDelivery(Player player, String messageKey) {
        returnMenuItems(player);
        player.sendMessage(LanguageLoader.getMessage(messageKey));
        NSound.error(player);
    }

    private void processDelivery(Player player) {
        if (!order.tryLock()) {
            rejectDelivery(player, "order-processing");
            return;
        }

        try {
            if (order.getStatus() != OrderStatus.ACTIVE) {
                rejectDelivery(player, "order-not-active");
                return;
            }
            if (!main.getOrderManager().canCompareItem(order)) {
                rejectDelivery(player, "custom-item-unavailable");
                return;
            }
            if (!EconomyUtil.isAvailable()) {
                rejectDelivery(player, "economy-unavailable");
                return;
            }

            List<ItemStack> validItems = new ArrayList<>();
            List<ItemStack> invalidItems = new ArrayList<>();
            collectMenuItems(validItems, invalidItems);

            for (ItemStack item : invalidItems) {
                PlayerUtil.giveOrDrop(player, item);
            }

            if (!invalidItems.isEmpty()) {
                player.sendMessage(LanguageLoader.getMessage("delivery-wrong-item").replace("%material%", order.getMaterial().name()));
            }

            if (!validItems.isEmpty()) {
                deliver(player, validItems);
            } else if (invalidItems.isEmpty()) {
                NSound.error(player);
            }
        } finally {
            order.unlock();
        }
    }

    /**
     * Empties the menu and sorts its content into items that match the order and items that do not.
     */
    private void collectMenuItems(List<ItemStack> validItems, List<ItemStack> invalidItems) {
        for (int i = 0; i < getInventory().getSize(); i++) {
            ItemStack item = getInventory().getItem(i);
            if (item == null || item.getType().isAir()) continue;
            item = item.clone();
            getInventory().clear(i);

            // Checked before unpacking, because the shulker box itself can be the ordered item
            if (isSameItem(item, order.getItem())) {
                validItems.add(item);
                continue;
            }

            if (item.getType() == Material.SHULKER_BOX
                    && item.getItemMeta() instanceof BlockStateMeta meta
                    && meta.getBlockState() instanceof ShulkerBox shulkerBox) {
                List<ItemStack> nonMatching = new ArrayList<>();

                for (ItemStack shulkerItem : shulkerBox.getInventory().getContents()) {
                    if (shulkerItem == null || shulkerItem.getType().isAir()) continue;
                    if (isSameItem(shulkerItem, order.getItem())) {
                        validItems.add(shulkerItem.clone());
                    } else {
                        nonMatching.add(shulkerItem.clone());
                    }
                }

                shulkerBox.getInventory().clear();
                for (int idx = 0; idx < nonMatching.size(); idx++) {
                    shulkerBox.getInventory().setItem(idx, nonMatching.get(idx));
                }
                meta.setBlockState(shulkerBox);
                item.setItemMeta(meta);
            }

            invalidItems.add(item);
        }
    }

    private void deliver(Player player, List<ItemStack> validItems) {
        int offered = validItems.stream().mapToInt(ItemStack::getAmount).sum();
        int accepted = Math.min(offered, Math.max(0, order.getRemaining()));
        double earning = accepted * order.getPrice();

        // Pay first: if that fails, the player still gets every item back
        if (accepted > 0 && !EconomyUtil.deposit(player, earning)) {
            validItems.forEach(item -> PlayerUtil.giveOrDrop(player, item));
            player.sendMessage(LanguageLoader.getMessage("economy-error"));
            NSound.error(player);
            return;
        }

        if (accepted > 0) {
            order.addDelivered(accepted);
            if (order.getRemaining() <= 0) {
                order.setStatus(OrderStatus.COMPLETED);
            }
            main.getOrderManager().saveOrder(order);
        }

        returnSurplus(player, validItems, accepted);

        if (offered > accepted) {
            player.sendMessage(LanguageLoader.getMessage("delivery-excess-items").replace("%amount%", String.valueOf(offered - accepted)));
        }
        if (accepted <= 0) return;

        player.sendMessage(LanguageLoader.getMessage("delivery-success").replace("%material%", order.getMaterial().name()).replace("%amount%", String.valueOf(accepted)));
        player.sendMessage(LanguageLoader.getMessage("delivery-earnings").replace("%amount%", String.format("%.2f", earning)));

        main.getPlayerStatsManager().getStatistics(player.getUniqueId()).addDeliveredItems(accepted);
        main.getPlayerStatsManager().getStatistics(player.getUniqueId()).addTotalEarnings(earning);
        main.getPlayerStatsManager().getStatistics(order.getPlayerId()).addCollectedItems(accepted);

        main.getOrderLogger().logOrderDelivery(order, player.getName(), accepted, earning);

        NSound.success(player);

        Player orderOwner = Bukkit.getPlayer(order.getPlayerId());
        if (orderOwner != null && orderOwner.isOnline()) {
            orderOwner.sendMessage(LanguageLoader.getMessage("order-progress")
                    .replace("%player%", player.getName())
                    .replace("%amount%", String.valueOf(accepted))
                    .replace("%material%", StringUtil.formatMaterialName(order.getMaterial())));
        }

        if (order.getStatus() == OrderStatus.COMPLETED) {
            main.getOrderLogger().logOrderCompleted(order);

            if (orderOwner != null && orderOwner.isOnline()) {
                orderOwner.sendMessage(LanguageLoader.getMessage("delivery-completed").replace("%material%", order.getMaterial().name()));
            }
        }
    }

    /**
     * Hands back the player's own stacks, never fresh copies of the ordered item.
     */
    private void returnSurplus(Player player, List<ItemStack> items, int accepted) {
        int toTake = accepted;
        for (ItemStack item : items) {
            int taken = Math.min(toTake, item.getAmount());
            toTake -= taken;
            if (taken < item.getAmount()) {
                item.setAmount(item.getAmount() - taken);
                PlayerUtil.giveOrDrop(player, item);
            }
        }
    }

    @Override
    protected void onClick(InventoryClickEvent event) {
        event.setCancelled(false);
        if (event.getCursor().getType() != Material.AIR) {
            NSound.click((Player) event.getWhoClicked());
        }

    }

    @Override
    protected void onDrag(InventoryDragEvent event) {
        event.setCancelled(false);
    }

    private boolean isSameItem(ItemStack item1, ItemStack item2) {
        return ItemStackHelper.isSameItem(item1, item2);
    }


}