package com.notpatch.nOrder.listener;

import com.notpatch.nOrder.NOrder;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

public class PlayerJoinListener implements Listener {

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player player = e.getPlayer();
        // Performans için sadece isim değiştiyse güncelle
        String currentName = player.getName();
        if (currentName != null && !currentName.isEmpty()) {
            NOrder main = NOrder.getInstance();
            // Update memory too, otherwise the next save writes the old name back
            main.getOrderManager().updatePlayerName(player.getUniqueId(), currentName);
            main.getPlayerStatsManager().updatePlayerName(player.getUniqueId(), currentName);
            main.getDatabaseManager().updatePlayerName(player.getUniqueId(), currentName);
        }

    }

}
