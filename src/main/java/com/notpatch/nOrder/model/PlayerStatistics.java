package com.notpatch.nOrder.model;

import lombok.Data;

import java.util.UUID;

@Data
public class PlayerStatistics {

    private final UUID playerId;
    private volatile String playerName;
    private int deliveredItems;
    private int collectedItems;

    private int totalOrders;

    private double totalEarnings;

    public PlayerStatistics(UUID playerId, String playerName) {
        this.playerId = playerId;
        this.playerName = playerName;
    }

    public synchronized void addDeliveredItems(int amount) {
        this.deliveredItems += amount;
    }

    public synchronized void addCollectedItems(int amount) {
        this.collectedItems += amount;
    }

    public synchronized void addTotalOrders(int amount) {
        this.totalOrders += amount;
    }

    public synchronized void addTotalEarnings(double amount) {
        this.totalEarnings += amount;
    }

}
