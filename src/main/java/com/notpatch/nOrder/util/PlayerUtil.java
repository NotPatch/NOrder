package com.notpatch.nOrder.util;

import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.Settings;
import com.notpatch.nOrder.hook.LuckPermsHook;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.util.Locale;

public class PlayerUtil {

    public static Player getPlayer(OfflinePlayer offlinePlayer) {
        if (offlinePlayer instanceof Player player) {
            if (player.isOnline()) return player;
        }
        return null;
    }

    /**
     * Runs a task on the thread that owns the player (the main thread on Paper, the region thread on Folia).
     * The task is dropped if the player leaves first.
     */
    public static void run(Player player, Runnable task) {
        NOrder.getInstance().getMorePaperLib().scheduling().entitySpecificScheduler(player)
                .run(() -> runIfOnline(player, task), null);
    }

    public static void runDelayed(Player player, Runnable task, long delayTicks) {
        NOrder.getInstance().getMorePaperLib().scheduling().entitySpecificScheduler(player)
                .runDelayed(() -> runIfOnline(player, task), null, delayTicks);
    }

    private static void runIfOnline(Player player, Runnable task) {
        if (player.isOnline()) task.run();
    }

    /**
     * Gives an item to the player and drops whatever does not fit.
     */
    public static void giveOrDrop(Player player, ItemStack item) {
        player.getInventory().addItem(item).values().forEach(leftover ->
                player.getWorld().dropItemNaturally(player.getLocation(), leftover));
    }

    public static int getPlayerOrderLimit(Player player) {
        return getPermissionValue(player, Settings.ORDER_LIMIT_PERMISSION, 5, true);
    }

    public static int getPlayerOrderExpiration(Player player) {
        return getPermissionValue(player, Settings.ORDER_EXPIRATION_PERMISSION, 7, false);
    }

    public static boolean isPlayerAdmin(Player player) {
        if (player == null) return false;
        return player.hasPermission(Settings.ORDER_ADMIN_PERMISSION) || player.isOp();
    }

    /**
     * Gets the permission value for a player using LuckPerms if available, otherwise falls back to Bukkit permissions
     *
     * @param player           The player to check
     * @param permissionPrefix The permission prefix (e.g., "norder.limit")
     * @param defaultValue     The default value to return if no permission is found
     * @param isLimit          Whether this is for order limit (true) or expiration (false)
     * @return The highest permission value found
     */
    private static int getPermissionValue(Player player, String permissionPrefix, int defaultValue, boolean isLimit) {
        if (player == null) return defaultValue;

        // Try LuckPerms first
        LuckPermsHook luckPermsHook = NOrder.getInstance().getLuckPermsHook();
        if (luckPermsHook != null && luckPermsHook.isAvailable()) {
            return isLimit
                    ? luckPermsHook.getOrderLimit(player, defaultValue)
                    : luckPermsHook.getOrderExpiration(player, defaultValue);
        }

        // Fallback to Bukkit permissions
        return findHighestBukkitPermission(player, permissionPrefix, defaultValue);
    }

    /**
     * Finds the highest numeric permission value from Bukkit's permission system
     *
     * @param player           The player to check
     * @param permissionPrefix The permission prefix
     * @param defaultValue     The default value
     * @return The highest value found
     */
    private static int findHighestBukkitPermission(Player player, String permissionPrefix, int defaultValue) {
        final String prefix = (permissionPrefix + ".").toLowerCase(Locale.ROOT);
        int highest = defaultValue;

        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            if (!info.getValue()) continue;

            String permission = info.getPermission().toLowerCase(Locale.ROOT);
            if (permission.startsWith(prefix)) {
                String numberPart = permission.substring(prefix.length());
                try {
                    int value = Integer.parseInt(numberPart);
                    if (value > highest) {
                        highest = value;
                    }
                } catch (NumberFormatException ignored) {
                    // Invalid number in permission node, skip it
                }
            }
        }

        return highest;
    }


}
