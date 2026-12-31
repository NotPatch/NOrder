package com.notpatch.nOrder.listener;

import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.util.PlayerUtil;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;

public class ChatInputListener implements Listener {

    private final NOrder plugin;

    public ChatInputListener(NOrder plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        if (plugin.getChatInputManager().isAwaitingInput(event.getPlayer())) {
            event.setCancelled(true);
            Player player = event.getPlayer();
            String message = event.getMessage();
            // Chat is async: orders, economy and menus must be handled on the player's own thread
            PlayerUtil.run(player, () -> plugin.getChatInputManager().handleInput(player, message));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        plugin.getChatInputManager().cancelInput(event.getPlayer());
    }
}