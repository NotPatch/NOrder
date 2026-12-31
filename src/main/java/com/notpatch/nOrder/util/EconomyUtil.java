package com.notpatch.nOrder.util;

import com.notpatch.nOrder.NOrder;
import com.notpatch.nlib.util.NLogger;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.OfflinePlayer;

/**
 * Economy calls that report failure instead of silently ignoring it.
 */
public class EconomyUtil {

    public static boolean isAvailable() {
        return NOrder.getInstance().getEconomy() != null;
    }

    public static boolean has(OfflinePlayer player, double amount) {
        Economy economy = NOrder.getInstance().getEconomy();
        // Written so that a NaN balance or amount counts as "not enough money"
        return economy != null && economy.getBalance(player) >= amount;
    }

    public static boolean withdraw(OfflinePlayer player, double amount) {
        return execute("withdraw", player, amount);
    }

    public static boolean deposit(OfflinePlayer player, double amount) {
        return execute("deposit", player, amount);
    }

    private static boolean execute(String type, OfflinePlayer player, double amount) {
        Economy economy = NOrder.getInstance().getEconomy();
        if (economy == null || !Double.isFinite(amount) || amount < 0) return false;

        try {
            EconomyResponse response = type.equals("deposit")
                    ? economy.depositPlayer(player, amount)
                    : economy.withdrawPlayer(player, amount);
            if (response != null && response.transactionSuccess()) return true;

            NLogger.error("Economy " + type + " of " + amount + " failed for " + player.getUniqueId()
                    + ": " + (response == null ? "no response" : response.errorMessage));
        } catch (RuntimeException e) {
            NLogger.error("Economy " + type + " of " + amount + " failed for " + player.getUniqueId() + ": " + e);
        }
        return false;
    }

}
