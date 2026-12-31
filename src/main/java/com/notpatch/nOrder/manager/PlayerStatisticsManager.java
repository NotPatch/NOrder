package com.notpatch.nOrder.manager;

import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.database.DatabaseManager;
import com.notpatch.nOrder.model.PlayerStatistics;
import com.notpatch.nlib.util.NLogger;
import lombok.Getter;
import org.bukkit.Bukkit;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class PlayerStatisticsManager {

    private final NOrder main;
    private final DatabaseManager databaseManager;

    @Getter
    private final Map<UUID, PlayerStatistics> statisticsMap = new ConcurrentHashMap<>();

    public PlayerStatisticsManager(NOrder main) {
        this.main = main;
        this.databaseManager = main.getDatabaseManager();
    }

    public void loadStatistics() {
        if (!databaseManager.isConnectionValid()) {
            NLogger.error("Database connection is null or invalid. Cannot load player statistics.");
            return;
        }
        String query = "SELECT * FROM player_stats";

        try (Connection conn = databaseManager.getDataSource().getConnection();
             PreparedStatement stmt = conn.prepareStatement(query);
             ResultSet rs = stmt.executeQuery()) {

            statisticsMap.clear();

            while (rs.next()) {
                UUID playerId = UUID.fromString(rs.getString("player_id"));
                PlayerStatistics stats = new PlayerStatistics(playerId, rs.getString("player_name"));
                stats.setDeliveredItems(rs.getInt("delivered_items"));
                stats.setCollectedItems(rs.getInt("collected_items"));
                stats.setTotalOrders(rs.getInt("total_orders"));
                stats.setTotalEarnings(rs.getDouble("total_earnings"));
                statisticsMap.put(playerId, stats);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * Queues a save of all statistics. {@link DatabaseManager#disconnect()} waits for it to finish.
     */
    public void saveStatistics() {
        databaseManager.submit(this::writeStatistics);
    }

    private void writeStatistics() {
        if (!databaseManager.isConnectionValid()) {
            NLogger.error("Database connection is null or invalid. Cannot save player statistics.");
            return;
        }

        String query = databaseManager.isUsingSQLite()
                ? """
                INSERT INTO player_stats (player_id, player_name, delivered_items, collected_items, total_orders, total_earnings)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(player_id) DO UPDATE SET
                player_name = excluded.player_name,
                delivered_items = excluded.delivered_items,
                collected_items = excluded.collected_items,
                total_orders = excluded.total_orders,
                total_earnings = excluded.total_earnings
                """
                : """
                INSERT INTO player_stats (player_id, player_name, delivered_items, collected_items, total_orders, total_earnings)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                player_name = VALUES(player_name),
                delivered_items = VALUES(delivered_items),
                collected_items = VALUES(collected_items),
                total_orders = VALUES(total_orders),
                total_earnings = VALUES(total_earnings)
                """;

        try (Connection conn = databaseManager.getDataSource().getConnection();
             PreparedStatement stmt = conn.prepareStatement(query)) {

            for (PlayerStatistics stats : statisticsMap.values()) {
                String playerName = stats.getPlayerName();

                stmt.setString(1, stats.getPlayerId().toString());
                stmt.setString(2, playerName == null ? "" : playerName);
                stmt.setInt(3, stats.getDeliveredItems());
                stmt.setInt(4, stats.getCollectedItems());
                stmt.setInt(5, stats.getTotalOrders());
                stmt.setDouble(6, stats.getTotalEarnings());

                stmt.addBatch();
            }
            stmt.executeBatch();

        } catch (Exception e) {
            NLogger.error("Failed to save player statistics: " + e.getMessage());
        }
    }

    public void updatePlayerName(UUID playerId, String playerName) {
        PlayerStatistics stats = statisticsMap.get(playerId);
        if (stats != null) stats.setPlayerName(playerName);
    }

    public PlayerStatistics getStatistics(UUID playerId) {
        return statisticsMap.computeIfAbsent(playerId, id -> new PlayerStatistics(id, Bukkit.getOfflinePlayer(id).getName()));
    }

    public void addStatistics(PlayerStatistics stats) {
        statisticsMap.put(stats.getPlayerId(), stats);
    }

    public PlayerStatistics getStatisticsByName(String playerName) {
        for (PlayerStatistics stats : statisticsMap.values()) {
            if (playerName.equalsIgnoreCase(stats.getPlayerName())) {
                return stats;
            }
        }
        return null;
    }

}
