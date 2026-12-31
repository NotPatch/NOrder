package com.notpatch.nOrder.model;

import lombok.Data;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
public class Order {

    private final String id;
    private final UUID playerId;
    @Deprecated
    private volatile String playerName;
    private volatile ItemStack item;
    private final String customItemId;
    private final int amount;
    private final double price;
    private volatile int delivered;
    private volatile int collected;
    private final LocalDateTime createdAt;
    private final LocalDateTime expirationDate;
    private final boolean highlight;
    private volatile OrderStatus status;

    /**
     * False when the creator was never charged (admin orders). Unpaid orders must never be refunded.
     */
    private volatile boolean paid = true;

    /**
     * False when a custom item could not be restored exactly and {@link #item} is only its base material.
     */
    private volatile boolean itemExact = true;

    /**
     * Base64 form of {@link #item} for the database, or null when the item is not exact.
     */
    private volatile String itemData;

    private volatile boolean processing = false;

    public Order(String id, UUID playerId, String playerName, ItemStack item, String customItemId, int amount,
                 double price, LocalDateTime createdAt, LocalDateTime expirationDate, boolean highlight) {
        this.id = id;
        this.playerId = playerId;
        this.playerName = playerName;
        this.item = item;
        this.customItemId = customItemId;
        this.amount = amount;
        this.price = price;
        this.createdAt = createdAt;
        this.expirationDate = expirationDate;
        this.highlight = highlight;
    }

    public boolean isCustomItem() {
        return customItemId != null && !customItemId.isEmpty();
    }


    public int getRemaining() {
        return amount - delivered;
    }

    public void addDelivered(int quantity) {
        this.delivered += quantity;
        if (delivered > amount) {
            delivered = amount;
        }
    }

    public void addCollected(int quantity) {
        this.collected += quantity;
        if (collected > delivered) {
            collected = delivered;
        }
    }

    public Material getMaterial() {
        return item.getType();
    }

    public void removeDelivered(int quantity) {
        this.delivered -= quantity;
        if (this.delivered < 0) {
            this.delivered = 0;
        }
    }

    public boolean isOwner(Player player) {
        return this.playerId.equals(player.getUniqueId());
    }

    public boolean isExpired() {
        return LocalDateTime.now().isAfter(expirationDate);
    }

    public long getRemainingHours() {
        return Duration.between(LocalDateTime.now(), expirationDate).toHours();
    }

    public boolean tryLock() {
        synchronized (this) {
            if (processing) {
                return false;
            }
            processing = true;
            return true;
        }
    }

    public void unlock() {
        synchronized (this) {
            processing = false;
        }
    }

}
