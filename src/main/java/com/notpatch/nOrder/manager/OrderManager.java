package com.notpatch.nOrder.manager;

import com.notpatch.nOrder.LanguageLoader;
import com.notpatch.nOrder.NOrder;
import com.notpatch.nOrder.Settings;
import com.notpatch.nOrder.model.DiscordWebhook;
import com.notpatch.nOrder.model.Order;
import com.notpatch.nOrder.model.OrderStatus;
import com.notpatch.nOrder.model.PlayerStatistics;
import com.notpatch.nOrder.util.EconomyUtil;
import com.notpatch.nOrder.util.PlayerUtil;
import com.notpatch.nOrder.util.StringUtil;
import com.notpatch.nlib.effect.NSound;
import com.notpatch.nlib.util.NLogger;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

import java.io.IOException;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

public class OrderManager {

    private final NOrder main;

    private final Map<UUID, List<Order>> ordersByPlayer = new ConcurrentHashMap<>();

    /**
     * Every ID that is in memory or in the database, including rows that could not be loaded.
     */
    private final Set<String> usedIds = ConcurrentHashMap.newKeySet();

    /**
     * Removed orders whose database row still has to be deleted. Failed deletes are retried on auto-save.
     */
    private final Set<String> pendingDeletes = ConcurrentHashMap.newKeySet();

    public enum CloseResult {
        CLOSED,
        /** Refunded, but kept until the owner collects the delivered items */
        KEPT_FOR_COLLECTION,
        BUSY,
        NOT_ACTIVE,
        PAYMENT_FAILED
    }

    public OrderManager(NOrder main) {
        this.main = main;
    }

    public void loadOrders() {
        if (!main.getDatabaseManager().isConnectionValid()) {
            NLogger.error("Database connection is null. Cannot load orders.");
            return;
        }

        try (Connection conn = main.getDatabaseManager().getDataSource().getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT * FROM orders");
             ResultSet rs = stmt.executeQuery()) {

            while (rs.next()) {
                String orderId = rs.getString("order_id");
                usedIds.add(orderId);

                try {
                    Order order = readOrder(rs, orderId);
                    if (order != null) addOrderAdmin(order);
                } catch (Exception e) {
                    NLogger.error("Skipping unreadable order " + orderId + " (it stays in the database): " + e);
                }
            }

            NLogger.info("Total " + getAllOrders().size() + " orders loaded successfully.");

        } catch (SQLException e) {
            NLogger.error("An error occurred while loading orders: " + e.getMessage());
        }
    }

    private Order readOrder(ResultSet rs, String orderId) throws SQLException {
        String status = rs.getString("status");
        if (status.equalsIgnoreCase("ARCHIVED") || status.equalsIgnoreCase("CANCELLED")) return null;

        double price = rs.getDouble("price");
        if (!Double.isFinite(price)) throw new IllegalArgumentException("invalid price " + price);

        String customItemId = rs.getString("custom_item_id");
        boolean custom = customItemId != null && !customItemId.isEmpty();

        String itemData = rs.getString("item_data");
        ItemStack item = decodeItem(itemData, orderId);
        boolean exact = item != null || !custom;
        if (item == null) {
            itemData = null;
            item = readPlainItem(rs, orderId);
        }

        Order order = new Order(orderId, UUID.fromString(rs.getString("player_id")), rs.getString("player_name"),
                item, customItemId, rs.getInt("amount"), price,
                rs.getTimestamp("created_at").toLocalDateTime(), rs.getTimestamp("expires_at").toLocalDateTime(),
                rs.getBoolean("highlight"));
        order.setStatus(OrderStatus.valueOf(status));
        order.setDelivered(rs.getInt("delivered"));
        order.setCollected(rs.getInt("collected"));
        order.setPaid(rs.getBoolean("paid"));
        order.setItemExact(exact);
        order.setItemData(itemData);
        return order;
    }

    /**
     * Rebuilds an item from its material and enchantments, for orders saved before item_data existed.
     */
    private ItemStack readPlainItem(ResultSet rs, String orderId) throws SQLException {
        Material material = Material.valueOf(rs.getString("material"));
        ItemStack item = new ItemStack(material);

        String enchantmentsStr = rs.getString("enchantments");
        if (enchantmentsStr == null || enchantmentsStr.isEmpty()) return item;

        try {
            for (String pair : enchantmentsStr.split(",")) {
                String[] parts = pair.split(":");
                if (parts.length != 2) continue;

                Enchantment enchant = Enchantment.getByKey(org.bukkit.NamespacedKey.minecraft(parts[0]));
                int level = Integer.parseInt(parts[1]);
                if (enchant == null) continue;

                if (material == Material.ENCHANTED_BOOK) {
                    EnchantmentStorageMeta meta = (EnchantmentStorageMeta) item.getItemMeta();
                    if (meta != null) {
                        meta.addStoredEnchant(enchant, level, true);
                        item.setItemMeta(meta);
                    }
                } else {
                    item.addEnchantment(enchant, level);
                }
            }
        } catch (Exception e) {
            NLogger.warn("Error parsing enchantments for order " + orderId + ": " + e.getMessage());
        }
        return item;
    }

    private String encodeItem(ItemStack item) {
        try {
            return Base64.getEncoder().encodeToString(item.serializeAsBytes());
        } catch (RuntimeException e) {
            NLogger.warn("Could not serialize order item " + item.getType() + ": " + e.getMessage());
            return null;
        }
    }

    private ItemStack decodeItem(String data, String orderId) {
        if (data == null || data.isEmpty()) return null;
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(data));
        } catch (RuntimeException e) {
            NLogger.warn("Could not read the saved item of order " + orderId + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Makes sure a custom item order holds the real custom item and not just its base material.
     *
     * @return false if the item plugin cannot provide the item (yet)
     */
    public boolean resolveItem(Order order) {
        if (!order.isCustomItem() || order.isItemExact()) return true;

        CustomItemManager customItems = main.getCustomItemManager();
        ItemStack item = customItems == null ? null : customItems.getCustomItem(order.getCustomItemId());
        if (item == null) return false;

        item = item.clone();
        item.setAmount(1);
        order.setItem(item);
        order.setItemData(encodeItem(item));
        order.setItemExact(true);
        saveOrder(order);
        return true;
    }

    /**
     * Deliveries to custom item orders need the item plugin, otherwise items cannot be told apart.
     */
    public boolean canCompareItem(Order order) {
        if (!order.isCustomItem()) return true;
        return resolveItem(order) && main.getCustomItemManager() != null
                && main.getCustomItemManager().isCustomItem(order.getItem());
    }

    /**
     * Queues a save of one order. Call this after every change so a crash cannot undo it.
     */
    public void saveOrder(Order order) {
        main.getDatabaseManager().submit(() -> {
            if (isTracked(order)) writeOrders(List.of(order));
        });
    }

    /**
     * Queues a save of all orders. {@link com.notpatch.nOrder.database.DatabaseManager#disconnect()} waits for it.
     */
    public void saveOrders() {
        main.getDatabaseManager().submit(() -> {
            for (String orderId : pendingDeletes) {
                deleteFromDatabase(orderId);
            }

            List<Order> orders = ordersByPlayer.values().stream().flatMap(List::stream).toList();
            if (writeOrders(orders)) {
                NLogger.info("Orders saved successfully.");
            }
        });
    }

    private boolean isTracked(Order order) {
        List<Order> orders = ordersByPlayer.get(order.getPlayerId());
        return orders != null && orders.stream().anyMatch(o -> o == order);
    }

    private boolean writeOrders(List<Order> orders) {
        String sql = main.getDatabaseManager().isUsingSQLite()
                ? """
                INSERT OR REPLACE INTO orders (order_id, player_id, player_name, material, custom_item_id, item_data, paid, enchantments, amount, price, delivered, collected, created_at, expires_at, highlight, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """
                : """
                INSERT INTO orders (order_id, player_id, player_name, material, custom_item_id, item_data, paid, enchantments, amount, price, delivered, collected, created_at, expires_at, highlight, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                player_name = VALUES(player_name),
                item_data = VALUES(item_data),
                delivered = VALUES(delivered),
                collected = VALUES(collected),
                status = VALUES(status)
                """;

        if (main.getDatabaseManager().getDataSource() == null) {
            NLogger.error("Database connection is null. Cannot save orders.");
            return false;
        }

        try (Connection conn = main.getDatabaseManager().getDataSource().getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {

            for (Order order : orders) {
                stmt.setString(1, order.getId());
                stmt.setString(2, order.getPlayerId().toString());
                stmt.setString(3, order.getPlayerName());
                stmt.setString(4, order.getMaterial().name());
                stmt.setString(5, order.getCustomItemId());
                stmt.setString(6, order.getItemData());
                stmt.setBoolean(7, order.isPaid());
                stmt.setString(8, formatEnchantments(order.getItem()));
                stmt.setInt(9, order.getAmount());
                stmt.setDouble(10, order.getPrice());
                stmt.setInt(11, order.getDelivered());
                stmt.setInt(12, order.getCollected());
                stmt.setTimestamp(13, Timestamp.valueOf(order.getCreatedAt()));
                stmt.setTimestamp(14, Timestamp.valueOf(order.getExpirationDate()));
                stmt.setBoolean(15, order.isHighlight());
                stmt.setString(16, order.getStatus().name());

                stmt.addBatch();
            }

            stmt.executeBatch();
            return true;

        } catch (SQLException e) {
            NLogger.error("Failed to save orders: " + e.getMessage());
            return false;
        }
    }

    private String formatEnchantments(ItemStack item) {
        if (item == null) return "";

        Map<Enchantment, Integer> enchants;
        if (item.getType() == Material.ENCHANTED_BOOK) {
            EnchantmentStorageMeta meta = (EnchantmentStorageMeta) item.getItemMeta();
            if (meta != null) {
                enchants = meta.getStoredEnchants();
            } else {
                return "";
            }
        } else {
            enchants = item.getEnchantments();
        }

        if (enchants.isEmpty()) return "";

        return enchants.entrySet().stream()
                .map(entry -> entry.getKey().getKey().getKey() + ":" + entry.getValue())
                .collect(Collectors.joining(","));
    }


    public List<Order> getPlayerOrders(UUID playerId) {
        return new ArrayList<>(ordersByPlayer.getOrDefault(playerId, List.of()));
    }

    public List<Order> getPlayerOrders(String playerName) {
        UUID playerId = resolvePlayerId(playerName);
        if (playerId == null) return new ArrayList<>();
        return getPlayerOrders(playerId).stream()
                .filter(order -> order.getStatus() == OrderStatus.ACTIVE)
                .collect(Collectors.toList());
    }

    public List<Order> getPlayerOrdersIncludingCompleted(UUID playerId) {
        return getPlayerOrders(playerId);
    }

    public List<Order> getPlayerOrdersIncludingCompleted(String playerName) {
        UUID playerId = resolvePlayerId(playerName);
        if (playerId == null) return new ArrayList<>();
        return getPlayerOrders(playerId).stream()
                .filter(order -> order.getStatus() != OrderStatus.CANCELLED)
                .collect(Collectors.toList());
    }

    /**
     * Finds a player by name using only data that is already loaded. Unlike
     * {@link Bukkit#getOfflinePlayer(String)} this never sends a web request.
     *
     * @return the UUID, or null if the player is unknown
     */
    public UUID resolvePlayerId(String playerName) {
        Player online = Bukkit.getPlayerExact(playerName);
        if (online != null) return online.getUniqueId();

        for (List<Order> orders : ordersByPlayer.values()) {
            for (Order order : orders) {
                if (playerName.equalsIgnoreCase(order.getPlayerName())) return order.getPlayerId();
            }
        }

        PlayerStatistics stats = main.getPlayerStatsManager().getStatisticsByName(playerName);
        if (stats != null) return stats.getPlayerId();

        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(playerName);
        return cached == null ? null : cached.getUniqueId();
    }

    public void updatePlayerName(UUID playerId, String playerName) {
        for (Order order : getPlayerOrders(playerId)) {
            order.setPlayerName(playerName);
        }
    }

    public List<Order> getOrdersByMaterial(String material) {
        return getAllOrders().stream()
                .filter(o -> o.getMaterial().name().toUpperCase(Locale.ROOT).contains(material.toUpperCase(Locale.ROOT)))
                .collect(Collectors.toList());
    }

    public void addOrderAdmin(Order order) {
        if (order.isItemExact() && order.getItemData() == null) {
            order.setItemData(encodeItem(order.getItem()));
        }
        ordersByPlayer.compute(order.getPlayerId(), (id, orders) -> {
            List<Order> list = orders == null ? new CopyOnWriteArrayList<>() : orders;
            list.add(order);
            return list;
        });
    }

    public int getPlayerOrderCount(UUID playerId) {
        return getPlayerOrders(playerId).size();
    }

    public List<Order> getHighlightedOrdersFirst() {
        return getAllOrders().stream()
                .sorted(Comparator.comparing(Order::isHighlight).reversed())
                .collect(Collectors.toList());
    }

    public void addOrder(Order order) {
        if (!createOrder(order)) {
            usedIds.remove(order.getId());
        }
    }

    private boolean createOrder(Order order) {
        double totalPrice = order.getPrice() * order.getAmount();

        if (order.isHighlight() && Settings.HIGHLIGHT_FEE > 0) {
            totalPrice += totalPrice * Settings.HIGHLIGHT_FEE / 100;
        }

        OfflinePlayer offlinePlayer = main.getServer().getOfflinePlayer(order.getPlayerId());
        if (PlayerUtil.getPlayer(offlinePlayer) == null) {
            return false;
        }

        Player player = PlayerUtil.getPlayer(offlinePlayer);

        // Last line of defence for every way of creating an order. NaN passes ordinary comparisons.
        if (!Double.isFinite(totalPrice) || order.getPrice() <= 0) {
            player.sendMessage(LanguageLoader.getMessage("invalid-price"));
            NSound.error(player);
            return false;
        }

        if (order.getAmount() <= 0) {
            player.sendMessage(LanguageLoader.getMessage("invalid-quantity"));
            NSound.error(player);
            return false;
        }

        if (!isFillable(order.getItem())) {
            player.sendMessage(LanguageLoader.getMessage("invalid-item").replace("%item%", order.getMaterial().name()));
            NSound.error(player);
            return false;
        }

        order.setStatus(OrderStatus.ACTIVE);

        if (PlayerUtil.isPlayerAdmin(player)) {
            // Admins are not charged, so this order must never be refunded
            order.setPaid(false);
            addOrderAdmin(order);
            saveOrder(order);
            player.sendMessage(LanguageLoader.getMessage("order-created")
                    .replace("%material%", order.getMaterial().name())
                    .replace("%amount%", String.valueOf(order.getAmount()))
                    .replace("%total_price%", String.format("%.2f", totalPrice))
                    .replace("%price%", String.valueOf(order.getPrice())));
            main.getPlayerStatsManager().getStatistics(order.getPlayerId()).addTotalOrders(1);
            main.getOrderLogger().logOrderCreated(order, totalPrice);
            NSound.success(player);
            return true;
        }

        int playerOrderLimit = PlayerUtil.getPlayerOrderLimit(player);

        if (getPlayerOrderCount(order.getPlayerId()) >= playerOrderLimit) {
            player.sendMessage(LanguageLoader.getMessage("order-limit-reached")
                    .replace("%limit%", String.valueOf(playerOrderLimit)));
            NSound.error(player);
            return false;
        }

        if (!EconomyUtil.isAvailable()) {
            player.sendMessage(LanguageLoader.getMessage("economy-unavailable"));
            NSound.error(player);
            return false;
        }

        if (!EconomyUtil.has(offlinePlayer, totalPrice)) {
            player.sendMessage(LanguageLoader.getMessage("not-enough-money"));
            NSound.error(player);
            return false;
        }

        if (!EconomyUtil.withdraw(offlinePlayer, totalPrice)) {
            player.sendMessage(LanguageLoader.getMessage("economy-error"));
            NSound.error(player);
            return false;
        }

        addOrderAdmin(order);
        saveOrder(order);
        player.sendMessage(LanguageLoader.getMessage("order-created")
                .replace("%material%", order.getMaterial().name())
                .replace("%amount%", String.valueOf(order.getAmount()))
                .replace("%total_price%", String.format("%.2f", totalPrice))
                .replace("%price%", String.valueOf(order.getPrice())));

        if (Settings.BROADCAST_ENABLED) {
            if (totalPrice >= Settings.BROADCAST_MIN_TOTAL_PRICE) {
                String playerName = player.getName();
                if (playerName.isEmpty()) {
                    playerName = offlinePlayer.getName();
                    if (playerName == null) {
                        playerName = "";
                    }
                }

                String message = LanguageLoader.getMessage("order-broadcast")
                        .replace("%player%", playerName)
                        .replace("%material%", StringUtil.formatMaterialName(order.getMaterial()))
                        .replace("%amount%", String.valueOf(order.getAmount()))
                        .replace("%price%", String.format("%.2f", order.getPrice()))
                        .replace("%total_price%", String.format("%.2f", totalPrice));

                main.getServer().broadcast(LegacyComponentSerializer.legacyAmpersand().deserialize(message));
            }
        }

        main.getPlayerStatsManager().getStatistics(order.getPlayerId()).addTotalOrders(1);
        main.getOrderLogger().logOrderCreated(order, totalPrice);
        NSound.success(player);
        DiscordWebhook webhook = main.getWebhookManager().getWebhooks().get("order-create");
        if (webhook != null) {
            DiscordWebhook clonedWebhook = webhook.clone();

            String content = clonedWebhook.getContent()
                    .replace("%player%", order.getPlayerName());

            clonedWebhook.setContent(content);

            for (DiscordWebhook.EmbedObject embed : clonedWebhook.getEmbeds()) {
                embed.setDescription(embed.getDescription()
                        .replace("%player%", order.getPlayerName()));
                embed.setTitle(embed.getTitle().replace("%material%", order.getMaterial().name()));
                embed.setThumbnail("https://mc.nerothe.com/img/1.21.8/minecraft_" + order.getMaterial().name().toLowerCase(Locale.ROOT) + ".png");
                embed.setAuthor(player.getName(), null, "https://api.mcheads.org/head/" + player.getName());
                for (int i = 0; i < embed.getFields().size(); i++) {
                    DiscordWebhook.EmbedObject.Field field = embed.getFields().get(i);
                    String value = field.getValue()
                            .replace("%material%", order.getMaterial().name())
                            .replace("%amount%", String.valueOf(order.getAmount()))
                            .replace("%price%", String.format("%.2f", order.getPrice()))
                            .replace("%total_price%", String.format("%.2f", order.getPrice() * order.getAmount()))
                            .replace("%enchantments%", formatEnchantmentsForWebhook(order.getItem()))
                            .replace("%duration%", order.getRemainingHours() + " saat");

                    embed.getFields().set(i, new DiscordWebhook.EmbedObject.Field(
                            field.getName(),
                            value,
                            field.isInline()
                    ));
                }
            }

            try {
                clonedWebhook.execute();
            } catch (IOException e) {
                NLogger.error("An error occurred while sending order creation webhook: " + e.getMessage());
            }
        }
        return true;
    }

    /**
     * An enchanted book without a stored enchantment does not exist in survival, so nobody could deliver it.
     */
    private boolean isFillable(ItemStack item) {
        return item.getType() != Material.ENCHANTED_BOOK
                || !(item.getItemMeta() instanceof EnchantmentStorageMeta meta)
                || meta.hasStoredEnchants();
    }

    private String formatEnchantmentsForWebhook(ItemStack item) {
        if (item == null) return "-";

        Map<Enchantment, Integer> enchants;
        if (item.getType() == Material.ENCHANTED_BOOK) {
            EnchantmentStorageMeta meta = (EnchantmentStorageMeta) item.getItemMeta();
            if (meta != null) {
                enchants = meta.getStoredEnchants();
            } else {
                return "-";
            }
        } else {
            enchants = item.getEnchantments();
        }

        if (enchants.isEmpty()) return "-";

        return enchants.entrySet().stream()
                .map(entry -> entry.getKey().getKey().getKey() + " " + entry.getValue())
                .collect(Collectors.joining(", "));
    }

    public void cancelOrder(Order order) {
        OfflinePlayer offlinePlayer = main.getServer().getOfflinePlayer(order.getPlayerId());
        Player player = PlayerUtil.getPlayer(offlinePlayer);

        if (player == null) {
            return;
        }

        if (!player.hasPermission(Settings.ORDER_CANCEL_PERMISSION)) {
            return;
        }

        if (!order.tryLock()) {
            player.sendMessage(LanguageLoader.getMessage("order-processing"));
            NSound.error(player);
            return;
        }

        try {
            if (order.getStatus() != OrderStatus.ACTIVE) {
                player.sendMessage(LanguageLoader.getMessage("order-not-active"));
                NSound.error(player);
                return;
            }

            if (order.getCollected() < order.getDelivered()) {
                player.sendMessage(LanguageLoader.getMessage("order-not-collected")
                        .replace("%delivered%", String.valueOf(order.getDelivered()))
                        .replace("%collected%", String.valueOf(order.getCollected())));
                NSound.error(player);
                return;
            }

            double refundAmount = getRefundAmount(order);
            if (settle(order, OrderStatus.CANCELLED) == CloseResult.PAYMENT_FAILED) {
                player.sendMessage(LanguageLoader.getMessage("economy-error"));
                NSound.error(player);
                return;
            }
            main.getOrderLogger().logOrderCancelled(order, refundAmount);

            if (player.isOnline()) {
                player.sendMessage(LanguageLoader.getMessage("order-cancelled")
                        .replace("%id%", order.getId())
                        .replace("%material%", StringUtil.formatMaterialName(order.getMaterial()))
                        .replace("%amount%", String.valueOf(order.getAmount() - order.getDelivered()))
                        .replace("%refund_amount%", String.format("%.2f", refundAmount)));
                NSound.success(player);
            }
        } finally {
            order.unlock();
        }

    }

    /**
     * Closes an order on behalf of an admin: refunds the undelivered part and keeps the order if the owner
     * still has items to collect.
     */
    public CloseResult closeOrder(Order order) {
        if (!order.tryLock()) return CloseResult.BUSY;
        try {
            if (order.getStatus() != OrderStatus.ACTIVE) return CloseResult.NOT_ACTIVE;
            return settle(order, OrderStatus.CANCELLED);
        } finally {
            order.unlock();
        }
    }

    /**
     * What the owner gets back if the order is closed now.
     */
    private double getRefundAmount(Order order) {
        return order.isPaid() ? Math.max(0, order.getRemaining()) * order.getPrice() : 0;
    }

    /**
     * Refunds the undelivered part and closes the order. The caller must hold the order lock.
     * If the refund fails nothing is changed.
     */
    private CloseResult settle(Order order, OrderStatus finalStatus) {
        double refundAmount = getRefundAmount(order);
        if (refundAmount > 0
                && !EconomyUtil.deposit(main.getServer().getOfflinePlayer(order.getPlayerId()), refundAmount)) {
            return CloseResult.PAYMENT_FAILED;
        }

        if (order.getCollected() < order.getDelivered()) {
            order.setStatus(OrderStatus.COMPLETED);
            saveOrder(order);
            return CloseResult.KEPT_FOR_COLLECTION;
        }

        order.setStatus(finalStatus);
        removeOrder(order);
        return CloseResult.CLOSED;
    }

    /**
     * Removes the order from memory right away and deletes its row in the background.
     */
    public boolean removeOrder(Order order) {
        boolean[] removed = {false};
        ordersByPlayer.computeIfPresent(order.getPlayerId(), (id, orders) -> {
            removed[0] = orders.removeIf(o -> o.getId().equals(order.getId()));
            return orders.isEmpty() ? null : orders;
        });

        pendingDeletes.add(order.getId());
        main.getDatabaseManager().submit(() -> deleteFromDatabase(order.getId()));

        return removed[0];
    }

    private void deleteFromDatabase(String orderId) {
        if (main.getDatabaseManager().getDataSource() == null) return;

        try (Connection conn = main.getDatabaseManager().getDataSource().getConnection();
             PreparedStatement stmt = conn.prepareStatement("DELETE FROM orders WHERE order_id = ?")) {

            stmt.setString(1, orderId);
            stmt.executeUpdate();

            pendingDeletes.remove(orderId);
            usedIds.remove(orderId);

        } catch (SQLException e) {
            NLogger.error("Failed to remove order from database, will retry: " + e.getMessage());
        }
    }

    /**
     * @return a random ID that no other order uses. It is reserved until the order is removed.
     */
    public String createRandomId() {
        for (int attempt = 0; ; attempt++) {
            // 6 digits, or 8 (the column size) once the short IDs are getting crowded
            int bound = attempt < 20 ? 1_000_000 : 100_000_000;
            String id = String.format(attempt < 20 ? "%06d" : "%08d", ThreadLocalRandom.current().nextInt(bound));
            if (usedIds.add(id)) return id;
        }
    }

    public void cleanExpiredOrders() {
        for (List<Order> orders : ordersByPlayer.values()) {
            for (Order order : orders) {
                if (order.getStatus() == OrderStatus.ACTIVE && order.isExpired()) {
                    expireOrder(order);
                }
            }
        }
    }

    private void expireOrder(Order order) {
        // Someone is delivering or cancelling right now, the next run will pick it up
        if (!order.tryLock()) return;
        try {
            if (order.getStatus() != OrderStatus.ACTIVE) return;

            double refundAmount = getRefundAmount(order);
            CloseResult result = settle(order, OrderStatus.ARCHIVED);
            if (result == CloseResult.PAYMENT_FAILED) {
                NLogger.error("Could not refund expired order " + order.getId() + ", will retry.");
                return;
            }

            main.getOrderLogger().logOrderExpired(order, refundAmount);
            if (result == CloseResult.CLOSED) {
                main.getOrderLogger().logOrderArchived(order);
            }
        } finally {
            order.unlock();
        }
    }

    public List<Order> getAllOrders() {
        return ordersByPlayer.values().stream()
                .flatMap(List::stream)
                .filter(o -> o.getStatus() == OrderStatus.ACTIVE)
                .collect(Collectors.toList());
    }

    public List<Order> getOrdersByMaterial(UUID playerId, Material material) {
        return getPlayerOrders(playerId).stream()
                .filter(o -> o.getMaterial() == material)
                .filter(o -> o.getStatus() == OrderStatus.ACTIVE)
                .collect(Collectors.toList());
    }

    public List<Order> getCompletedOrders() {
        return getAllOrders().stream()
                .filter(o -> o.getDelivered() >= o.getAmount())
                .filter(o -> o.getStatus() == OrderStatus.COMPLETED)
                .collect(Collectors.toList());
    }

    public List<Order> getPendingOrders() {
        return getAllOrders().stream()
                .filter(o -> o.getDelivered() < o.getAmount())
                .collect(Collectors.toList());
    }

    public Order getOrderById(String orderId) {
        for (Order order : getAllOrders()) {
            if (order.getId().equals(orderId)) {
                return order;
            }
        }
        return null;
    }

    public void startCleanupTask() {
        // Not async: refunds use the economy and must not overlap with deliveries
        long tenMinutes = 20L * 60 * 10;
        main.getMorePaperLib().scheduling().globalRegionalScheduler().runAtFixedRate(
                () -> cleanExpiredOrders(), tenMinutes, tenMinutes);
    }

    public void startAutoSaveTask() {
        int intervalMinutes = Settings.AUTO_SAVE_INTERVAL_MINUTES;
        if (intervalMinutes <= 0) {
            NLogger.warn("Auto-save interval is disabled or invalid. Orders will only be saved on server shutdown.");
            return;
        }
        
        main.getMorePaperLib().scheduling().asyncScheduler().runAtFixedRate(
                () -> {
                    saveOrders();
                    main.getPlayerStatsManager().saveStatistics();
                },
                Duration.ofMinutes(intervalMinutes),
                Duration.ofMinutes(intervalMinutes)
        );
        NLogger.info("Auto-save task started with " + intervalMinutes + " minute interval.");
    }

}
