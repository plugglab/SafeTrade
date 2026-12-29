package com.safetrade.trade;

import com.safetrade.SafeTradePlugin;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.block.ShulkerBox;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class TradeManager {

    private final Map<UUID, TradeSession> sessions = new HashMap<>();
    private final Map<UUID, TradeSession> holds = new HashMap<>();
    private final Map<UUID, PendingRequest> pendingRequests = new HashMap<>();
    private final Map<UUID, Long> requestCooldowns = new HashMap<>();
    private final Map<UUID, Long> tradeCooldowns = new HashMap<>();
    private final SafeTradePlugin plugin;
    private final TradeHistoryStore historyStore;
    private final TradeHoldStore holdStore;
    private final TradeToggleStore toggleStore;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    public TradeManager(SafeTradePlugin plugin) {
        this.plugin = plugin;
        this.historyStore = new TradeHistoryStore(plugin);
        this.holdStore = new TradeHoldStore(plugin);
        this.toggleStore = new TradeToggleStore(plugin);
    }

    public TradeToggleStore getToggleStore() {
        return toggleStore;
    }

    public SafeTradePlugin getPlugin() {
        return plugin;
    }

    public TradeHistoryStore getHistoryStore() {
        return historyStore;
    }

    public TradeHoldStore getHoldStore() {
        return holdStore;
    }

    /**
     * Resolves the money cap for a player: the highest limit granted by any
     * "settings.money-limits-by-permission" node they hold, falling back to
     * the global "settings.max-money-per-player". A matched permission value
     * of 0 or less means unlimited for that player. Server owners who don't
     * configure any permission-based limits get identical behavior to before.
     */
    public double getMoneyLimit(Player player) {
        double globalLimit = Math.max(0D, plugin.getConfig().getDouble("settings.max-money-per-player", 0D));
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("settings.money-limits-by-permission");
        if (section == null) {
            return globalLimit;
        }

        Double best = null;
        for (String node : section.getKeys(false)) {
            if (!player.hasPermission(node)) {
                continue;
            }
            double nodeLimit = section.getDouble(node, 0D);
            if (best == null) {
                best = nodeLimit;
            } else if (best > 0D && (nodeLimit <= 0D || nodeLimit > best)) {
                best = nodeLimit;
            }
        }
        return best != null ? Math.max(0D, best) : globalLimit;
    }

    /**
     * Resolves the offer-slot cap for a player from "settings.offer-slots-by-permission",
     * falling back to the global "settings.max-offer-slots". Always clamped to the
     * physical number of slots the trade GUI actually has (16), since permission tiers
     * can only be used to restrict lower ranks below the default, not exceed the grid.
     */
    public int getOfferSlotLimit(Player player) {
        int limit = TradeGUI.getOfferSlotLimit();
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("settings.offer-slots-by-permission");
        if (section != null) {
            for (String node : section.getKeys(false)) {
                if (!player.hasPermission(node)) {
                    continue;
                }
                int nodeLimit = section.getInt(node, limit);
                if (nodeLimit > limit) {
                    limit = nodeLimit;
                }
            }
        }
        return Math.max(1, Math.min(limit, TradeGUI.getMaxPhysicalOfferSlots()));
    }

    public boolean sendTradeRequest(Player requester, Player target) {
        cleanupExpiredRequest(target);
        cleanupExpiredRequest(requester);

        if (requester.equals(target)) {
            requester.sendMessage(plugin.getPrefixedText("messages.cannot-trade-self", "&cYou cannot trade with yourself."));
            return false;
        }
        if (!toggleStore.acceptsRequests(target.getUniqueId())) {
            requester.sendMessage(plugin.formatPrefixed("messages.trade-requests-off-target", "&c{player} is not accepting trade requests right now.", target.getName()));
            plugin.playSound(requester, Sound.ENTITY_VILLAGER_NO);
            return false;
        }
        if (getSession(requester) != null || getSession(target) != null) {
            requester.sendMessage(plugin.getPrefixedText("messages.player-already-trading", "&cOne of the players is already in a trade."));
            return false;
        }
        if (isOnTradeCooldown(requester) || isOnTradeCooldown(target)) {
            requester.sendMessage(plugin.getPrefixedText("messages.trade-abuse-cooldown", "&cOne of the players must wait before starting another trade."));
            return false;
        }
        if (!validateTradeAccess(requester, target, requester, false)) {
            return false;
        }

        PendingRequest reverseRequest = pendingRequests.get(requester.getUniqueId());
        if (reverseRequest != null && reverseRequest.requesterId().equals(target.getUniqueId())) {
            pendingRequests.remove(requester.getUniqueId());
            createSession(requester, target);
            requester.sendMessage(plugin.formatPrefixed("messages.trade-request-accepted", "&a{player} accepted your trade request.", target.getName()));
            target.sendMessage(plugin.formatPrefixed("messages.trade-started", "&aTrade started with &b{player}&a.", requester.getName()));
            plugin.playSound(requester, Sound.ENTITY_PLAYER_LEVELUP);
            plugin.playSound(target, Sound.ENTITY_PLAYER_LEVELUP);
            return true;
        }

        if (isOnRequestCooldown(requester)) {
            long seconds = getRemainingCooldownSeconds(requester);
            requester.sendMessage(plugin.formatNumberPrefixed("messages.request-cooldown", "&cYou must wait {seconds}s before sending another trade request.", seconds));
            return false;
        }

        PendingRequest existingRequester = pendingRequests.get(target.getUniqueId());
        if (existingRequester != null) {
            if (existingRequester.requesterId().equals(requester.getUniqueId())) {
                requester.sendMessage(plugin.getPrefixedText("messages.request-already-sent", "&eYou already sent that trade request."));
            } else {
                requester.sendMessage(plugin.getPrefixedText("messages.target-has-pending-request", "&cThat player already has a pending trade request."));
            }
            return false;
        }

        pendingRequests.put(target.getUniqueId(), new PendingRequest(requester.getUniqueId(), System.currentTimeMillis()));
        requestCooldowns.put(requester.getUniqueId(), System.currentTimeMillis());
        requester.sendMessage(plugin.formatPrefixed("messages.trade-request-sent", "&aTrade request sent to &b{player}&a.", target.getName()));
        plugin.playSound(requester, Sound.UI_BUTTON_CLICK);
        return true;
    }

    public boolean acceptRequest(Player target, Player requester) {
        cleanupExpiredRequest(target);

        PendingRequest request = pendingRequests.get(target.getUniqueId());
        if (request == null || !request.requesterId().equals(requester.getUniqueId())) {
            target.sendMessage(plugin.getPrefixedText("messages.request-not-found", "&cYou do not have a trade request from that player."));
            return false;
        }
        if (getSession(requester) != null || getSession(target) != null) {
            pendingRequests.remove(target.getUniqueId());
            target.sendMessage(plugin.getPrefixedText("messages.player-already-trading", "&cOne of the players is already in a trade."));
            return false;
        }
        if (!validateTradeAccess(requester, target, target, false)) {
            pendingRequests.remove(target.getUniqueId());
            return false;
        }

        pendingRequests.remove(target.getUniqueId());
        createSession(requester, target);
        requester.sendMessage(plugin.formatPrefixed("messages.trade-request-accepted", "&a{player} accepted your trade request.", target.getName()));
        target.sendMessage(plugin.formatPrefixed("messages.trade-started", "&aTrade started with &b{player}&a.", requester.getName()));
        plugin.playSound(requester, Sound.ENTITY_PLAYER_LEVELUP);
        plugin.playSound(target, Sound.ENTITY_PLAYER_LEVELUP);
        return true;
    }

    public boolean denyRequest(Player target, Player requester) {
        cleanupExpiredRequest(target);

        PendingRequest request = pendingRequests.get(target.getUniqueId());
        if (request == null || !request.requesterId().equals(requester.getUniqueId())) {
            target.sendMessage(plugin.getPrefixedText("messages.request-not-found", "&cYou do not have a trade request from that player."));
            return false;
        }

        pendingRequests.remove(target.getUniqueId());
        requester.sendMessage(plugin.formatPrefixed("messages.trade-request-denied-by-target", "&c{player} denied your trade request.", target.getName()));
        target.sendMessage(plugin.getPrefixedText("messages.trade-request-denied", "&eTrade request denied."));
        plugin.playSound(requester, Sound.ENTITY_VILLAGER_NO);
        return true;
    }

    public Player getRequester(Player target) {
        cleanupExpiredRequest(target);

        PendingRequest request = pendingRequests.get(target.getUniqueId());
        if (request == null) {
            return null;
        }
        return plugin.getServer().getPlayer(request.requesterId());
    }

    public void createSession(Player a, Player b) {
        TradeSession session = new TradeSession(a, b);
        sessions.put(a.getUniqueId(), session);
        sessions.put(b.getUniqueId(), session);
        TradeGUI.open(session);
    }

    /**
     * Reopens the shared trade GUI (e.g. returning from the money GUI). TradeGUI.open
     * creates a brand new Inventory and pushes it to both players, which forces a
     * close+reopen for whichever of them is currently viewing the old shared object.
     * That forced close must not be read as the player abandoning the trade, so this
     * arms per-player suppression only for whoever is actually mid-view of the trade
     * GUI right now - never blindly for both, or a later genuine close (a real Esc)
     * could get swallowed too.
     */
    public void reopenTradeGui(TradeSession session) {
        if (session.getA().isOnline() && TradeGUI.isTradeInventory(session.getA().getOpenInventory())) {
            session.suppressNextTradeClose(session.getA());
        }
        if (session.getB().isOnline() && TradeGUI.isTradeInventory(session.getB().getOpenInventory())) {
            session.suppressNextTradeClose(session.getB());
        }
        TradeGUI.open(session);
    }

    public void accept(Player p) {
        TradeSession s = sessions.get(p.getUniqueId());
        if (s == null) {
            return;
        }

        s.accept(p);
        plugin.playSound(p, Sound.UI_BUTTON_CLICK);
        if (s.bothAccepted()) {
            startCompletionCountdown(s);
        }
    }

    public TradeSession getSession(Player p) {
        return sessions.get(p.getUniqueId());
    }

    public TradeSession getHoldSession(Player p) {
        return holds.get(p.getUniqueId());
    }

    public void onOfferChanged(TradeSession session) {
        if (session == null) {
            return;
        }

        cancelCompletionTask(session);
        session.resetAccept();
    }

    public void cancelSession(TradeSession s) {
        if (s == null || (!isActive(s) && !isHeld(s))) {
            return;
        }

        if (s.isSafetyActive()) {
            cancelSafetyHold(s);
            return;
        }

        cancelCompletionTask(s);
        returnItems(s.getA(), s.getOfferA());
        returnItems(s.getB(), s.getOfferB());
        removeSession(s);

        s.getA().sendMessage(plugin.getPrefixedText("messages.trade-cancelled", "&eTrade cancelled."));
        s.getB().sendMessage(plugin.getPrefixedText("messages.trade-cancelled", "&eTrade cancelled."));
        plugin.playSound(s.getA(), Sound.ENTITY_VILLAGER_NO);
        plugin.playSound(s.getB(), Sound.ENTITY_VILLAGER_NO);
        s.getA().closeInventory();
        s.getB().closeInventory();
    }

    public void cancelSession(Player player) {
        cancelSession(getSession(player));
    }

    public void cancelAllSessions() {
        Set<TradeSession> activeSessions = new HashSet<>(sessions.values());
        for (TradeSession session : activeSessions) {
            cancelSession(session);
        }
    }

    public boolean rollbackTrade(Player admin, String tradeId) {
        TradeRecord record = historyStore.getRecord(tradeId);
        if (record == null) {
            admin.sendMessage(plugin.getPrefixedText("messages.admin-trade-not-found", "&cTrade record not found."));
            return false;
        }
        if (record.rolledBack()) {
            admin.sendMessage(plugin.getPrefixedText("messages.admin-trade-already-rolled-back", "&eThat trade was already rolled back."));
            return false;
        }

        Player playerA = plugin.getServer().getPlayer(record.playerAId());
        Player playerB = plugin.getServer().getPlayer(record.playerBId());
        if (playerA == null && playerB == null) {
            admin.sendMessage(plugin.getPrefixedText("messages.admin-rollback-players-offline", "&cAt least one player must be online for rollback."));
            return false;
        }
        if (!canRollbackRecord(record)) {
            admin.sendMessage(plugin.getPrefixedText("messages.admin-rollback-too-old", "&cRollback failed because this trade is older than the allowed rollback age."));
            return false;
        }
        TradeHoldStore.TradeHoldRecord holdRecord = holdStore.getHold(tradeId);
        if (holdRecord == null) {
            admin.sendMessage(plugin.getPrefixedText("messages.admin-rollback-hold-missing", "&cRollback failed because the hold record no longer exists."));
            return false;
        }
        if (holdRecord.playerAReleased() || holdRecord.playerBReleased()) {
            admin.sendMessage(plugin.getPrefixedText("messages.admin-rollback-items-missing", "&cRollback failed because the traded items are no longer fully available."));
            return false;
        }

        TradeSession holdSession = playerA != null ? getHoldSession(playerA) : null;
        if (holdSession == null && playerB != null) {
            holdSession = getHoldSession(playerB);
        }
        if (holdSession != null && tradeId.equals(holdSession.getHistoryId())) {
            int safetyTaskId = holdSession.getSafetyTaskId();
            if (safetyTaskId != -1) {
                Bukkit.getScheduler().cancelTask(safetyTaskId);
            }
            holdSession.setSafetyActive(false);
            holdSession.setSafetyTaskId(-1);
            holdSession.setSafetyEndsAt(0L);
        }

        historyStore.markRolledBack(tradeId);
        holdRecord = holdStore.markRolledBack(tradeId);
        if (playerA != null) {
            releaseRollbackHoldToPlayer(holdRecord, playerA);
        }
        if (playerB != null) {
            releaseRollbackHoldToPlayer(holdRecord, playerB);
        }
        cleanupHoldIfFullyReleased(tradeId, holdSession);

        admin.sendMessage(plugin.formatValuePrefixed("messages.admin-rollback-success", "&aTrade &b{value}&a was rolled back.", tradeId));
        if (playerA != null) {
            playerA.sendMessage(plugin.getPrefixedText("messages.admin-rollback-player-notice", "&eA previous trade involving you was rolled back by staff."));
        }
        if (playerB != null) {
            playerB.sendMessage(plugin.getPrefixedText("messages.admin-rollback-player-notice", "&eA previous trade involving you was rolled back by staff."));
        }
        return true;
    }

    private void returnItems(Player player, List<ItemStack> items) {
        for (ItemStack item : items) {
            player.getInventory().addItem(item.clone()).values()
                    .forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));
        }
    }

    private List<Inventory> getRollbackSearchInventories(Player player) {
        if (plugin.getConfig().getBoolean("settings.rollback-check-ender-chest", false)) {
            return List.of(player.getInventory(), player.getEnderChest());
        }
        return List.of(player.getInventory());
    }

    public boolean canOfferItem(Player player, ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }

        String reason = findBlockedReason(item, 0);
        if (reason == null) {
            return true;
        }

        player.sendMessage(plugin.formatValuePrefixed(
                "messages.trade-blocked-item",
                "&cThat item cannot be traded: &b{value}",
                reason
        ));
        plugin.playSound(player, Sound.ENTITY_VILLAGER_NO);
        return false;
    }

    /**
     * Returns why an item may not be traded, or null when it is fine. Shulker boxes and
     * bundles are opened up, so blocked items can't be smuggled through inside them.
     */
    private String findBlockedReason(ItemStack item, int depth) {
        if (item == null || item.getType().isAir()) {
            return null;
        }

        Material material = item.getType();
        for (String blocked : plugin.getConfig().getStringList("settings.blocked-materials")) {
            Material blockedMaterial = Material.matchMaterial(blocked);
            if (blockedMaterial != null && blockedMaterial == material) {
                return depth == 0 ? material.name() : material.name() + " (inside a container)";
            }
        }

        if (!item.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();

        String nameMatch = matchKeyword(meta.hasDisplayName() ? meta.getDisplayName() : null,
                plugin.getConfig().getStringList("settings.blocked-name-keywords"));
        if (nameMatch != null) {
            return depth == 0 ? nameMatch : nameMatch + " (inside a container)";
        }

        List<String> loreKeywords = plugin.getConfig().getStringList("settings.blocked-lore-keywords");
        if (!loreKeywords.isEmpty() && meta.hasLore() && meta.getLore() != null) {
            for (String line : meta.getLore()) {
                String loreMatch = matchKeyword(line, loreKeywords);
                if (loreMatch != null) {
                    return depth == 0 ? loreMatch : loreMatch + " (inside a container)";
                }
            }
        }

        if (depth >= 3 || !plugin.getConfig().getBoolean("settings.check-container-contents", true)) {
            return null;
        }

        if (meta instanceof BlockStateMeta stateMeta && stateMeta.hasBlockState()
                && stateMeta.getBlockState() instanceof ShulkerBox shulker) {
            for (ItemStack inside : shulker.getInventory().getContents()) {
                String insideReason = findBlockedReason(inside, depth + 1);
                if (insideReason != null) {
                    return insideReason.endsWith("(inside a container)") ? insideReason : insideReason + " (inside a container)";
                }
            }
        }
        if (meta instanceof BundleMeta bundleMeta) {
            for (ItemStack inside : bundleMeta.getItems()) {
                String insideReason = findBlockedReason(inside, depth + 1);
                if (insideReason != null) {
                    return insideReason.endsWith("(inside a container)") ? insideReason : insideReason + " (inside a container)";
                }
            }
        }
        return null;
    }

    private String matchKeyword(String text, List<String> keywords) {
        if (text == null || text.isEmpty() || keywords.isEmpty()) {
            return null;
        }
        String plain = ChatColor.stripColor(plugin.colorize(text)).toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (keyword == null || keyword.isBlank()) {
                continue;
            }
            String plainKeyword = ChatColor.stripColor(plugin.colorize(keyword)).toLowerCase(Locale.ROOT).trim();
            if (!plainKeyword.isEmpty() && plain.contains(plainKeyword)) {
                return "\"" + keyword + "\"";
            }
        }
        return null;
    }

    private boolean isActive(TradeSession s) {
        return sessions.get(s.getA().getUniqueId()) == s && sessions.get(s.getB().getUniqueId()) == s;
    }

    private boolean isHeld(TradeSession s) {
        return holds.get(s.getA().getUniqueId()) == s && holds.get(s.getB().getUniqueId()) == s;
    }

    private void removeSession(TradeSession s) {
        cancelCompletionTask(s);
        // remove only this session's entries - a player may already be in a newer trade
        sessions.remove(s.getA().getUniqueId(), s);
        sessions.remove(s.getB().getUniqueId(), s);
    }

    private void startCompletionCountdown(TradeSession s) {
        if (s.isCompleting()) {
            return;
        }

        int delaySeconds = Math.max(0, plugin.getConfig().getInt("settings.trade-complete-delay-seconds", 5));
        if (delaySeconds == 0) {
            finishTrade(s);
            return;
        }

        s.setCompleting(true);
        long ticks = delaySeconds * 20L;
        int taskId = Bukkit.getScheduler().scheduleSyncDelayedTask(plugin, () -> finishTrade(s), ticks);
        s.setCompletionTaskId(taskId);

        String countdownMessage = plugin.formatNumberPrefixed(
                "messages.trade-completing",
                "&eTrade will complete in {seconds}s if nothing changes.",
                delaySeconds
        );
        s.getA().sendMessage(countdownMessage);
        s.getB().sendMessage(countdownMessage);
    }

    private void finishTrade(TradeSession s) {
        if (!isActive(s) || !s.bothAccepted()) {
            return;
        }
        if (!s.getA().isOnline() || !s.getB().isOnline()) {
            cancelSession(s);
            return;
        }
        if (!validateTradeAccess(s.getA(), s.getB(), s.getA(), true)
                || !validateTradeAccess(s.getA(), s.getB(), s.getB(), true)) {
            cancelSession(s);
            return;
        }

        boolean success = TradeExecutor.execute(s);
        if (success && plugin.getConfig().getInt("settings.safety-hold-seconds", 120) >= 0 && !escrowHoldMoney(s)) {
            s.getA().sendMessage(plugin.getPrefixedText("messages.money-insufficient", "&cYou do not have enough money."));
            s.getB().sendMessage(plugin.getPrefixedText("messages.money-insufficient", "&cYou do not have enough money."));
            cancelSession(s);
            return;
        }
        if (!success) {
            s.getA().sendMessage(plugin.getPrefixedText("messages.trade-failed", "&cTrade failed."));
            s.getB().sendMessage(plugin.getPrefixedText("messages.trade-failed", "&cTrade failed."));
            plugin.playSound(s.getA(), Sound.ENTITY_VILLAGER_NO);
            plugin.playSound(s.getB(), Sound.ENTITY_VILLAGER_NO);
        } else {
            historyStore.addRecord(s);
            markTradeCooldown(s.getA(), s.getB());
            startSafetyHold(s);
            sendWebhook(s);
        }
        s.getA().closeInventory();
        s.getB().closeInventory();
    }

    private void cancelCompletionTask(TradeSession s) {
        int taskId = s.getCompletionTaskId();
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
        }
        s.setCompleting(false);
        s.setCompletionTaskId(-1);
    }

    /**
     * Starts the post-trade safety hold. A configured value below 0 disables the hold
     * entirely: items and money are delivered immediately instead (see deliverImmediately),
     * with no rollback safety net. A value of 0 still goes through the normal hold/release
     * machinery with an effectively instant release, so history and rollback bookkeeping
     * stay consistent - it does not silently drop the trade the way it used to.
     */
    private void startSafetyHold(TradeSession session) {
        int configuredSeconds = plugin.getConfig().getInt("settings.safety-hold-seconds", 120);
        if (configuredSeconds < 0) {
            deliverImmediately(session);
            return;
        }
        int seconds = configuredSeconds;

        session.setSafetyActive(true);
        session.setSafetyEndsAt(System.currentTimeMillis() + seconds * 1000L);
        holdStore.saveHold(session);
        holds.put(session.getA().getUniqueId(), session);
        holds.put(session.getB().getUniqueId(), session);
        sessions.remove(session.getA().getUniqueId(), session);
        sessions.remove(session.getB().getUniqueId(), session);
        TradeSafetyGUI.open(session);

        session.getA().sendMessage(plugin.getPrefixedText("messages.trade-complete", "&aTrade completed successfully."));
        session.getB().sendMessage(plugin.getPrefixedText("messages.trade-complete", "&aTrade completed successfully."));
        plugin.playSound(session.getA(), Sound.ENTITY_PLAYER_LEVELUP);
        plugin.playSound(session.getB(), Sound.ENTITY_PLAYER_LEVELUP);

        String holdMessage = plugin.formatNumberPrefixed(
                "messages.trade-safety-hold-started",
                "&eYour trade items are on a safety hold and will release in {seconds}s.",
                seconds);
        session.getA().sendMessage(holdMessage);
        session.getB().sendMessage(holdMessage);
        plugin.playSound(session.getA(), Sound.BLOCK_CHEST_CLOSE);
        plugin.playSound(session.getB(), Sound.BLOCK_CHEST_CLOSE);

        int task = Bukkit.getScheduler().runTaskLater(plugin, () -> releaseSafetyHold(session), seconds * 20L).getTaskId();
        session.setSafetyTaskId(task);
    }

    /**
     * Delivers a completed trade immediately with no safety hold, used when
     * "settings.safety-hold-seconds" is configured below 0. Both balances are
     * pre-checked before anything moves, and any unexpected failure mid-way
     * rolls back what was already taken and returns all items to their
     * original owners rather than risking a lost or duplicated trade.
     */
    private void deliverImmediately(TradeSession session) {
        Player a = session.getA();
        Player b = session.getB();
        double moneyA = session.getMoneyA();
        double moneyB = session.getMoneyB();

        sessions.remove(a.getUniqueId());
        sessions.remove(b.getUniqueId());

        if ((moneyA > 0D && getBalance(a) < moneyA) || (moneyB > 0D && getBalance(b) < moneyB)) {
            abortImmediateDelivery(session);
            return;
        }

        boolean withdrewA = moneyA <= 0D || withdrawMoney(a, moneyA);
        boolean withdrewB = withdrewA && (moneyB <= 0D || withdrawMoney(b, moneyB));
        if (!withdrewA || !withdrewB) {
            if (withdrewA && moneyA > 0D) {
                depositMoney(a, moneyA);
            }
            abortImmediateDelivery(session);
            return;
        }

        boolean depositedA = moneyB <= 0D || depositMoney(a, moneyB);
        boolean depositedB = depositedA && (moneyA <= 0D || depositMoney(b, moneyA));
        if (!depositedA || !depositedB) {
            if (depositedA && moneyB > 0D) {
                withdrawMoney(a, moneyB);
            }
            if (moneyA > 0D) {
                depositMoney(a, moneyA);
            }
            if (moneyB > 0D) {
                depositMoney(b, moneyB);
            }
            abortImmediateDelivery(session);
            return;
        }

        returnItems(a, session.getOfferB());
        returnItems(b, session.getOfferA());

        a.sendMessage(plugin.getPrefixedText("messages.trade-complete", "&aTrade completed successfully."));
        b.sendMessage(plugin.getPrefixedText("messages.trade-complete", "&aTrade completed successfully."));
        plugin.playSound(a, Sound.ENTITY_PLAYER_LEVELUP);
        plugin.playSound(b, Sound.ENTITY_PLAYER_LEVELUP);
    }

    private void abortImmediateDelivery(TradeSession session) {
        session.getA().sendMessage(plugin.getPrefixedText("messages.trade-failed", "&cTrade failed."));
        session.getB().sendMessage(plugin.getPrefixedText("messages.trade-failed", "&cTrade failed."));
        plugin.playSound(session.getA(), Sound.ENTITY_VILLAGER_NO);
        plugin.playSound(session.getB(), Sound.ENTITY_VILLAGER_NO);
        returnItems(session.getA(), session.getOfferA());
        returnItems(session.getB(), session.getOfferB());
    }

    private void releaseSafetyHold(TradeSession session) {
        if (session == null || !session.isSafetyActive()) {
            return;
        }
        String tradeId = session.getHistoryId();
        if (tradeId.isBlank()) {
            cleanupReleasedSession(session);
            return;
        }

        TradeHoldStore.TradeHoldRecord holdRecord = holdStore.getHold(tradeId);
        if (holdRecord == null) {
            cleanupReleasedSession(session);
            return;
        }

        releaseHoldToOnlinePlayer(holdRecord, session.getA());
        releaseHoldToOnlinePlayer(holdRecord, session.getB());
        cleanupHoldIfFullyReleased(tradeId, session);
    }

    private void cancelSafetyHold(TradeSession session) {
        int taskId = session.getSafetyTaskId();
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
        }
        session.setSafetyActive(false);
        session.setSafetyTaskId(-1);
        if (!session.getHistoryId().isBlank()) {
            holdStore.removeHold(session.getHistoryId());
        }
        holds.remove(session.getA().getUniqueId(), session);
        holds.remove(session.getB().getUniqueId(), session);
        removeSession(session);
    }

    public void releaseExpiredHolds(Player player) {
        long now = System.currentTimeMillis();
        int holdSeconds = Math.max(0, plugin.getConfig().getInt("settings.safety-hold-seconds", 120));
        long holdMillis = holdSeconds * 1000L;
        for (TradeHoldStore.TradeHoldRecord holdRecord : holdStore.getHoldsForPlayer(player.getUniqueId())) {
            TradeRecord record = historyStore.getRecord(holdRecord.tradeId());
            if (holdRecord.rolledBack() || (record != null && record.rolledBack())) {
                TradeSession session = getHoldSession(player);
                if (releaseRollbackHoldToPlayer(holdRecord, player)) {
                    cleanupHoldIfFullyReleased(holdRecord.tradeId(), session);
                    player.sendMessage(plugin.getPrefixedText("messages.admin-rollback-player-notice", "&eA previous trade involving you was rolled back by staff."));
                }
                continue;
            }
            if (now - holdRecord.createdAt() < holdMillis) {
                continue;
            }
            TradeSession session = getHoldSession(player);
            if (releaseHoldToPlayer(holdRecord, player)) {
                cleanupHoldIfFullyReleased(holdRecord.tradeId(), session);
            }
        }
    }

    private void releaseHoldToOnlinePlayer(TradeHoldStore.TradeHoldRecord holdRecord, Player player) {
        // dead players get it after respawning (processDueHolds), otherwise it would drop on the death screen
        if (player != null && player.isOnline() && !player.isDead()) {
            releaseHoldToPlayer(holdRecord, player);
        }
    }

    private boolean releaseHoldToPlayer(TradeHoldStore.TradeHoldRecord holdRecord, Player player) {
        if (holdRecord.playerAId().equals(player.getUniqueId())) {
            if (holdRecord.playerAReleased()) {
                return false;
            }
            return settleRelease(holdRecord, player, holdRecord.moneyA(), holdRecord.moneyB(), holdRecord.offerB());
        }
        if (holdRecord.playerBId().equals(player.getUniqueId())) {
            if (holdRecord.playerBReleased()) {
                return false;
            }
            return settleRelease(holdRecord, player, holdRecord.moneyB(), holdRecord.moneyA(), holdRecord.offerA());
        }
        return false;
    }

    /**
     * Settles one player's side of a released trade: withdraws what they committed,
     * deposits what they're owed, and hands over the incoming items - only once both
     * money legs actually succeed. This prevents a player from spending their committed
     * balance during the safety-hold window and still receiving the other side's payout
     * for free.
     */
    private boolean settleRelease(TradeHoldStore.TradeHoldRecord holdRecord, Player player,
                                   double owedByPlayer, double owedToPlayer, List<Map<String, Object>> incomingItems) {
        boolean withdrew = false;
        if (holdRecord.escrowed()) {
            owedByPlayer = 0D; // already taken when the hold started
        }
        if (owedByPlayer > 0D) {
            withdrew = withdrawMoney(player, owedByPlayer);
            if (!withdrew) {
                player.sendMessage(plugin.getPrefixedText("messages.trade-safety-release-failed",
                        "&cYour trade release is on hold: you do not have enough money to cover your side. It will retry automatically."));
                return false;
            }
        }
        if (owedToPlayer > 0D) {
            boolean deposited = depositMoney(player, owedToPlayer);
            if (!deposited) {
                if (withdrew) {
                    depositMoney(player, owedByPlayer);
                }
                player.sendMessage(plugin.getPrefixedText("messages.trade-safety-release-failed",
                        "&cYour trade release is on hold: you do not have enough money to cover your side. It will retry automatically."));
                return false;
            }
        }

        returnItems(player, holdStore.deserializeItems(incomingItems));
        holdStore.markReleased(holdRecord.tradeId(), player.getUniqueId());
        removeHoldEntry(player, holdRecord.tradeId());
        player.sendMessage(plugin.getPrefixedText("messages.trade-safety-released", "&aYour trade items have been released."));
        plugin.playSound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP);
        closeSafetyView(player);
        return true;
    }

    private boolean releaseRollbackHoldToPlayer(TradeHoldStore.TradeHoldRecord holdRecord, Player player) {
        boolean isA = holdRecord.playerAId().equals(player.getUniqueId());
        boolean isB = holdRecord.playerBId().equals(player.getUniqueId());
        if (!isA && !isB) {
            return false;
        }
        if (isA ? holdRecord.playerAReleased() : holdRecord.playerBReleased()) {
            return false;
        }
        double ownMoney = isA ? holdRecord.moneyA() : holdRecord.moneyB();
        if (holdRecord.escrowed() && ownMoney > 0D && !depositMoney(player, ownMoney)) {
            player.sendMessage(plugin.getPrefixedText("messages.money-pay-failed", "&cMoney transfer failed."));
            return false;
        }
        returnItems(player, holdStore.deserializeItems(isA ? holdRecord.offerA() : holdRecord.offerB()));
        holdStore.markReleased(holdRecord.tradeId(), player.getUniqueId());
        removeHoldEntry(player, holdRecord.tradeId());
        closeSafetyView(player);
        return true;
    }

    /**
     * Takes both players' offered money before the safety hold starts, so neither side can
     * spend it during the hold and still be paid by the other. Returns false (and refunds)
     * if either withdrawal fails.
     */
    private boolean escrowHoldMoney(TradeSession session) {
        double moneyA = session.getMoneyA();
        double moneyB = session.getMoneyB();
        boolean withdrewA = moneyA <= 0D || withdrawMoney(session.getA(), moneyA);
        boolean withdrewB = withdrewA && (moneyB <= 0D || withdrawMoney(session.getB(), moneyB));
        if (withdrewA && withdrewB) {
            return true;
        }
        if (withdrewA && moneyA > 0D) {
            depositMoney(session.getA(), moneyA);
        }
        return false;
    }

    /** Releases holds that are due for every online player. Runs on a timer so holds left from a restart, or retries after a failed release, don't wait for a relog. */
    public void processDueHolds() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.isDead() || holdStore.getHoldsForPlayer(player.getUniqueId()).isEmpty()) {
                continue;
            }
            releaseExpiredHolds(player);
        }
    }

    private void cleanupHoldIfFullyReleased(String tradeId, TradeSession session) {
        TradeHoldStore.TradeHoldRecord latest = holdStore.getHold(tradeId);
        if (latest != null && latest.playerAReleased() && latest.playerBReleased()) {
            holdStore.removeHold(tradeId);
            TradeSession heldA = holds.get(latest.playerAId());
            if (heldA != null && tradeId.equals(heldA.getHistoryId())) {
                holds.remove(latest.playerAId());
            }
            TradeSession heldB = holds.get(latest.playerBId());
            if (heldB != null && tradeId.equals(heldB.getHistoryId())) {
                holds.remove(latest.playerBId());
            }
            if (session != null) {
                cleanupReleasedSession(session);
            }
        }
    }

    private void cleanupReleasedSession(TradeSession session) {
        session.setSafetyActive(false);
        session.setSafetyTaskId(-1);
        session.setSafetyEndsAt(0L);
        holds.remove(session.getA().getUniqueId(), session);
        holds.remove(session.getB().getUniqueId(), session);
        removeSession(session);
        closeSafetyView(session.getA());
        closeSafetyView(session.getB());
    }

    /** Closes the safety-hold screen only, never a trade or money screen the player opened since. */
    private void closeSafetyView(Player player) {
        if (player != null && player.isOnline() && TradeSafetyGUI.isSafetyInventory(player.getOpenInventory())) {
            player.closeInventory();
        }
    }

    private void removeHoldEntry(Player player, String tradeId) {
        TradeSession held = holds.get(player.getUniqueId());
        if (held != null && tradeId.equals(held.getHistoryId())) {
            holds.remove(player.getUniqueId());
        }
    }

    private boolean isOnRequestCooldown(Player requester) {
        int cooldownSeconds = Math.max(0, plugin.getConfig().getInt("settings.request-cooldown-seconds", 3));
        if (cooldownSeconds == 0) {
            return false;
        }

        Long lastRequestAt = requestCooldowns.get(requester.getUniqueId());
        if (lastRequestAt == null) {
            return false;
        }

        long cooldownMillis = cooldownSeconds * 1000L;
        return System.currentTimeMillis() - lastRequestAt < cooldownMillis;
    }

    private boolean isOnTradeCooldown(Player player) {
        int cooldownSeconds = Math.max(0, plugin.getConfig().getInt("settings.trade-start-cooldown-seconds", 0));
        if (cooldownSeconds == 0) {
            return false;
        }
        Long last = tradeCooldowns.get(player.getUniqueId());
        return last != null && System.currentTimeMillis() - last < cooldownSeconds * 1000L;
    }

    private void markTradeCooldown(Player a, Player b) {
        long now = System.currentTimeMillis();
        tradeCooldowns.put(a.getUniqueId(), now);
        tradeCooldowns.put(b.getUniqueId(), now);
    }

    private long getRemainingCooldownSeconds(Player requester) {
        int cooldownSeconds = Math.max(0, plugin.getConfig().getInt("settings.request-cooldown-seconds", 3));
        Long lastRequestAt = requestCooldowns.get(requester.getUniqueId());
        if (lastRequestAt == null || cooldownSeconds == 0) {
            return 0;
        }

        long cooldownMillis = cooldownSeconds * 1000L;
        long remainingMillis = cooldownMillis - (System.currentTimeMillis() - lastRequestAt);
        return Math.max(1, (long) Math.ceil(remainingMillis / 1000.0));
    }

    private void cleanupExpiredRequest(Player target) {
        PendingRequest request = pendingRequests.get(target.getUniqueId());
        if (request == null) {
            return;
        }

        int expirySeconds = Math.max(0, plugin.getConfig().getInt("settings.request-expire-seconds", 30));
        if (expirySeconds == 0) {
            return;
        }

        long expiryMillis = expirySeconds * 1000L;
        if (System.currentTimeMillis() - request.createdAt() >= expiryMillis) {
            pendingRequests.remove(target.getUniqueId());
        }
    }

    private boolean validateTradeAccess(Player playerA, Player playerB, Player messageTarget, boolean activeTradeCheck) {
        if (!playerA.isOnline() || !playerB.isOnline()) {
            messageTarget.sendMessage(plugin.getPrefixedText("messages.player-offline", "&cThat player is offline."));
            return false;
        }
        if (isBlockedGameMode(playerA) || isBlockedGameMode(playerB)) {
            messageTarget.sendMessage(plugin.getPrefixedText("messages.trade-blocked-gamemode", "&cTrade is blocked while one of the players is in a restricted gamemode."));
            return false;
        }
        if (isBlockedWorld(playerA) || isBlockedWorld(playerB)) {
            messageTarget.sendMessage(plugin.getPrefixedText("messages.trade-blocked-world", "&cTrading is blocked in this world."));
            return false;
        }

        boolean requireSameWorld = plugin.getConfig().getBoolean("settings.require-same-world", true);
        if (requireSameWorld && !playerA.getWorld().equals(playerB.getWorld())) {
            messageTarget.sendMessage(plugin.getPrefixedText("messages.trade-different-world", "&cBoth players must be in the same world to trade."));
            return false;
        }

        double maxDistance = Math.max(0D, plugin.getConfig().getDouble("settings.max-trade-distance", 10D));
        if (maxDistance > 0D && playerA.getWorld().equals(playerB.getWorld())) {
            double maxDistanceSquared = maxDistance * maxDistance;
            if (playerA.getLocation().distanceSquared(playerB.getLocation()) > maxDistanceSquared) {
                String path = activeTradeCheck ? "messages.trade-too-far-active" : "messages.trade-too-far";
                String fallback = activeTradeCheck
                        ? "&cTrade cancelled because the players moved too far apart."
                        : "&cThat player is too far away to trade. You must be within {amount} blocks.";
                messageTarget.sendMessage(plugin.formatNumberPrefixed(path, fallback, (long) Math.round(maxDistance)));
                return false;
            }
        }

        return true;
    }

    public boolean setMoney(Player player, double amount) {
        TradeSession session = getSession(player);
        if (session == null) {
            player.sendMessage(plugin.getPrefixedText("messages.no-active-trade-or-request", "&cYou do not have an active trade or pending request."));
            return false;
        }
        if (!plugin.isVaultEnabled()) {
            player.sendMessage(plugin.getPrefixedText("messages.vault-unavailable", "&cMoney trades are disabled because Vault is unavailable."));
            return false;
        }
        if (!plugin.getConfig().getBoolean("settings.enable-money-trades", true)) {
            player.sendMessage(plugin.getPrefixedText("messages.vault-unavailable", "&cMoney trades are disabled."));
            return false;
        }
        double max = getMoneyLimit(player);
        if (max > 0D && amount > max) {
            player.sendMessage(plugin.formatValuePrefixed("messages.money-too-high", "&cThat amount exceeds the limit: {value}", String.valueOf(max)));
            return false;
        }
        if (!Double.isFinite(amount) || amount <= 0D) {
            player.sendMessage(plugin.getPrefixedText("messages.money-invalid", "&cEnter a valid amount."));
            return false;
        }
        if (getBalance(player) < amount) {
            player.sendMessage(plugin.getPrefixedText("messages.money-insufficient", "&cYou do not have enough money."));
            return false;
        }
        if (player.equals(session.getA())) {
            session.setMoneyA(amount);
        } else {
            session.setMoneyB(amount);
        }
        onOfferChanged(session);
        return true;
    }

    public double getBalance(Player player) {
        Object economy = plugin.getEconomy();
        Class<?> economyClass = plugin.getEconomyClass();
        if (economy == null || economyClass == null) {
            return 0D;
        }
        try {
            Object result = economyClass.getMethod("getBalance", OfflinePlayer.class).invoke(economy, player);
            if (result instanceof Number number) {
                return number.doubleValue();
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return 0D;
    }

    /** Removes the player's money from the current trade and resets both accepts. */
    public boolean clearMoney(Player player) {
        TradeSession session = getSession(player);
        if (session == null) {
            return false;
        }
        double current = player.equals(session.getA()) ? session.getMoneyA() : session.getMoneyB();
        if (current <= 0D) {
            return false;
        }
        if (player.equals(session.getA())) {
            session.setMoneyA(0D);
        } else {
            session.setMoneyB(0D);
        }
        onOfferChanged(session);
        return true;
    }

    public boolean withdrawMoney(Player player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0D || !plugin.isVaultEnabled()) {
            return false;
        }
        return invokeEconomyBoolean("withdrawPlayer", new Class<?>[]{OfflinePlayer.class, double.class}, new Object[]{player, amount});
    }

    public boolean depositMoney(Player player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0D || !plugin.isVaultEnabled()) {
            return false;
        }
        return invokeEconomyBoolean("depositPlayer", new Class<?>[]{OfflinePlayer.class, double.class}, new Object[]{player, amount});
    }

    public boolean payMoney(Player sender, Player target, double amount) {
        if (sender.equals(target)) {
            sender.sendMessage(plugin.getPrefixedText("messages.money-pay-self", "&cYou cannot send money to yourself."));
            return false;
        }
        if (!plugin.isVaultEnabled()) {
            sender.sendMessage(plugin.getPrefixedText("messages.vault-unavailable", "&cMoney trades are disabled because Vault is unavailable."));
            return false;
        }
        if (!Double.isFinite(amount) || amount <= 0D) {
            sender.sendMessage(plugin.getPrefixedText("messages.money-invalid", "&cEnter a valid amount."));
            return false;
        }
        double max = getMoneyLimit(sender);
        if (max > 0D && amount > max) {
            sender.sendMessage(plugin.formatValuePrefixed("messages.money-too-high", "&cThat amount exceeds the limit: {value}", String.valueOf(max)));
            return false;
        }
        if (getBalance(sender) < amount) {
            sender.sendMessage(plugin.getPrefixedText("messages.money-insufficient", "&cYou do not have enough money."));
            return false;
        }

        boolean withdrawn = invokeEconomyBoolean("withdrawPlayer", new Class<?>[]{OfflinePlayer.class, double.class}, new Object[]{sender, amount});
        if (!withdrawn) {
            sender.sendMessage(plugin.getPrefixedText("messages.money-pay-failed", "&cMoney transfer failed."));
            return false;
        }

        boolean deposited = invokeEconomyBoolean("depositPlayer", new Class<?>[]{OfflinePlayer.class, double.class}, new Object[]{target, amount});
        if (!deposited) {
            invokeEconomyBoolean("depositPlayer", new Class<?>[]{OfflinePlayer.class, double.class}, new Object[]{sender, amount});
            sender.sendMessage(plugin.getPrefixedText("messages.money-pay-failed", "&cMoney transfer failed."));
            return false;
        }

        sender.sendMessage(plugin.formatValuePrefixed("messages.money-pay-sent", "&aYou sent &e{amount}&a to &b{player}&a.", formatCurrency(amount)).replace("{player}", target.getName()));
        target.sendMessage(plugin.formatValuePrefixed("messages.money-pay-received", "&aYou received &e{amount}&a from &b{player}&a.", formatCurrency(amount)).replace("{player}", sender.getName()));
        return true;
    }

    private boolean invokeEconomyBoolean(String methodName, Class<?>[] signature, Object[] args) {
        Object economy = plugin.getEconomy();
        Class<?> economyClass = plugin.getEconomyClass();
        if (economy == null || economyClass == null) {
            return false;
        }
        try {
            Object result = economyClass.getMethod(methodName, signature).invoke(economy, args);
            if (result instanceof Boolean bool) {
                return bool;
            }
            if (result != null) {
                try {
                    return (boolean) result.getClass().getMethod("transactionSuccess").invoke(result);
                } catch (ReflectiveOperationException ignored) {
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return false;
    }

    private String formatCurrency(double amount) {
        return MoneyFormat.format(amount);
    }

    private void sendWebhook(TradeSession session) {
        if (!plugin.getConfig().getBoolean("settings.send-webhook-on-trade", true)) {
            return;
        }
        String url = plugin.getConfig().getString("settings.discord-webhook-url", "");
        if (url == null || url.isBlank()) {
            return;
        }
        try {
            JsonObject embed = new JsonObject();
            embed.addProperty("title", "SafeTrade completed");
            embed.addProperty("description", "**" + escapeDiscord(session.getA().getName()) + "** traded with **" + escapeDiscord(session.getB().getName()) + "**.");
            embed.addProperty("color", 0x23D18B);

            JsonArray fields = new JsonArray();
            fields.add(field("Trade ID", session.getHistoryId().isBlank() ? "Unknown" : "`" + session.getHistoryId() + "`", true));
            fields.add(field("Safety hold", Math.max(0, plugin.getConfig().getInt("settings.safety-hold-seconds", 120)) + " seconds", true));
            fields.add(field("Status", "Items are held until release or staff rollback.", false));
            fields.add(field(session.getA().getName(), playerTradeSummary(session.getA(), session.getMoneyA(), session.getOfferA()), true));
            fields.add(field(session.getB().getName(), playerTradeSummary(session.getB(), session.getMoneyB(), session.getOfferB()), true));
            fields.add(field("Items from " + session.getA().getName(), itemSummary(session.getOfferA()), false));
            fields.add(field("Items from " + session.getB().getName(), itemSummary(session.getOfferB()), false));
            embed.add("fields", fields);

            JsonObject author = new JsonObject();
            author.addProperty("name", "SafeTrade");
            embed.add("author", author);

            JsonObject footer = new JsonObject();
            footer.addProperty("text", plugin.getServer().getName());
            embed.add("footer", footer);
            embed.addProperty("timestamp", java.time.Instant.now().toString());

            JsonArray embeds = new JsonArray();
            embeds.add(embed);

            JsonObject payload = new JsonObject();
            payload.addProperty("content", "");
            payload.add("embeds", embeds);

            httpClient.send(HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                    .build(), HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
        }
    }

    private JsonObject field(String name, String value, boolean inline) {
        JsonObject field = new JsonObject();
        field.addProperty("name", name);
        field.addProperty("value", clampDiscord(value == null || value.isBlank() ? "-" : value, 1024));
        field.addProperty("inline", inline);
        return field;
    }

    private String playerTradeSummary(Player player, double money, List<ItemStack> items) {
        return "**UUID:** `" + player.getUniqueId() + "`\n"
                + "**Money offered:** `" + formatCurrency(money) + "`\n"
                + "**Item stacks:** `" + items.size() + "`";
    }

    private String itemSummary(List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return "No items";
        }

        Map<String, Integer> counts = new HashMap<>();
        for (ItemStack item : items) {
            if (item == null || item.getType().isAir()) {
                continue;
            }
            counts.merge(item.getType().name(), item.getAmount(), Integer::sum);
        }
        if (counts.isEmpty()) {
            return "No items";
        }

        List<String> lines = new ArrayList<>();
        int shown = 0;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (shown >= 10) {
                lines.add("...and " + (counts.size() - shown) + " more item types");
                break;
            }
            lines.add("`" + entry.getValue() + "x` " + entry.getKey());
            shown++;
        }
        return String.join("\n", lines);
    }

    private String clampDiscord(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, Math.max(0, maxLength - 3)) + "...";
    }

    private String escapeDiscord(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\")
                .replace("*", "\\*")
                .replace("_", "\\_")
                .replace("`", "\\`")
                .replace("~", "\\~");
    }

    private boolean isBlockedWorld(Player player) {
        String worldName = player.getWorld().getName();
        for (String blockedWorld : plugin.getConfig().getStringList("settings.blocked-worlds")) {
            if (worldName.equalsIgnoreCase(blockedWorld)) {
                return true;
            }
        }
        return false;
    }

    private boolean isBlockedGameMode(Player player) {
        GameMode gameMode = player.getGameMode();
        for (String blockedMode : plugin.getConfig().getStringList("settings.blocked-gamemodes")) {
            try {
                if (gameMode == GameMode.valueOf(blockedMode.toUpperCase())) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return false;
    }

    private boolean canRollbackRecord(TradeRecord record) {
        long maxAgeHours = Math.max(0L, plugin.getConfig().getLong("settings.rollback-max-age-hours", 0L));
        if (maxAgeHours == 0L) {
            return true;
        }

        Instant tradeTime = Instant.ofEpochMilli(record.createdAt());
        Instant cutoff = Instant.now().minus(Duration.ofHours(maxAgeHours));
        return !tradeTime.isBefore(cutoff);
    }

    private record PendingRequest(UUID requesterId, long createdAt) {
    }
}
