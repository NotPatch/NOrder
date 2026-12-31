package com.notpatch.nOrder.hook;

import com.notpatch.nOrder.Settings;
import lombok.Getter;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.cacheddata.CachedPermissionData;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

public class LuckPermsHook {

    private LuckPerms api;
    @Getter
    private boolean isAvailable;

    public LuckPermsHook() {
        try {
            RegisteredServiceProvider<LuckPerms> rsp = Bukkit.getServicesManager().getRegistration(LuckPerms.class);
            if (rsp != null) {
                this.api = rsp.getProvider();
                this.isAvailable = true;
            } else {
                this.isAvailable = false;
            }
        } catch (Throwable t) {
            this.isAvailable = false;
        }
    }

    public int getOrderLimit(Player player, int defaultLimit) {
        return getPermissionValue(player, Settings.ORDER_LIMIT_PERMISSION, defaultLimit);
    }

    public int getOrderExpiration(Player player, int defaultLimit) {
        return getPermissionValue(player, Settings.ORDER_EXPIRATION_PERMISSION, defaultLimit);
    }

    private int getPermissionValue(Player player, String permissionPrefix, int defaultValue) {
        if (!isAvailable || api == null) {
            return findByBukkit(player, permissionPrefix, defaultValue);
        }

        try {
            UUID uuid = player.getUniqueId();
            User user = api.getUserManager().getUser(uuid);

            if (user == null) {
                user = api.getUserManager().loadUser(uuid).join();
            }

            if (user == null) {
                return findByBukkit(player, permissionPrefix, defaultValue);
            }

            QueryOptions queryOptions = api.getContextManager().getQueryOptions(user).orElse(
                    api.getContextManager().getStaticQueryOptions()
            );

            CachedPermissionData permissions = user.getCachedData().getPermissionData(queryOptions);
            return findHighest(permissions.getPermissionMap(), permissionPrefix,
                    node -> permissions.checkPermission(node).asBoolean(), defaultValue);
        } catch (Throwable e) {
            return findByBukkit(player, permissionPrefix, defaultValue);
        }
    }

    private int findByBukkit(Player player, String permissionPrefix, int defaultValue) {
        Map<String, Boolean> permissions = new HashMap<>();
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            permissions.put(info.getPermission(), info.getValue());
        }
        return findHighest(permissions, permissionPrefix, player::hasPermission, defaultValue);
    }

    /**
     * Reads the number from the nodes the player really has, so there is no upper limit. Values from 1 to 100
     * are also checked one by one, because a wildcard such as norder.limit.* contains no number.
     */
    static int findHighest(Map<String, Boolean> permissions, String permissionPrefix,
                           Predicate<String> hasPermission, int defaultValue) {
        String prefix = permissionPrefix.toLowerCase(Locale.ROOT) + ".";
        int highest = 0;

        for (Map.Entry<String, Boolean> entry : permissions.entrySet()) {
            String node = entry.getKey().toLowerCase(Locale.ROOT);
            if (!entry.getValue() || !node.startsWith(prefix)) continue;
            try {
                highest = Math.max(highest, Integer.parseInt(node.substring(prefix.length())));
            } catch (NumberFormatException ignored) {
                // Not a number, for example a wildcard
            }
        }

        for (int i = 100; i > highest; i--) {
            if (hasPermission.test(permissionPrefix + "." + i)) return i;
        }
        return highest > 0 ? highest : defaultValue;
    }
}