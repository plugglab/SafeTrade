package com.safetrade.trade;

import com.safetrade.SafeTradePlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.List;

public final class TradeSafetyGUI {

    private static SafeTradePlugin plugin;

    private TradeSafetyGUI() {
    }

    public static void init(SafeTradePlugin pluginInstance) {
        plugin = pluginInstance;
    }

    /** Marker holder so the screen is recognised by holder, not by title text. */
    public static final class Holder implements org.bukkit.inventory.InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static void open(TradeSession session) {
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, 54, title());
        holder.inventory = inventory;
        update(inventory, session);
        session.getA().openInventory(inventory);
        session.getB().openInventory(inventory);
    }

    public static void update(Inventory inventory, TradeSession session) {
        inventory.clear();
        ItemStack filler = named(Material.BLACK_STAINED_GLASS_PANE, " ");
        for (int slot = 0; slot < 54; slot++) {
            inventory.setItem(slot, filler);
        }
        ItemStack divider = named(Material.LIGHT_BLUE_STAINED_GLASS_PANE, " ");
        for (int slot : new int[]{13, 31, 40}) {
            inventory.setItem(slot, divider);
        }
        for (int slot : new int[]{10,11,12,19,20,21,28,29,30,37,38,39,14,15,16,23,24,25,32,33,34,41,42,43}) {
            inventory.setItem(slot, null);
        }

        fillOffer(inventory, new int[]{10,11,12,19,20,21,28,29,30,37,38,39}, session.getOfferA());
        fillOffer(inventory, new int[]{14,15,16,23,24,25,32,33,34,41,42,43}, session.getOfferB());

        inventory.setItem(0, playerHead(session.getA(), subtitle("gui.safety-hold-offer", "Held for safety")));
        inventory.setItem(8, playerHead(session.getB(), subtitle("gui.safety-hold-offer", "Held for safety")));
        inventory.setItem(1, moneyItem(session.getA(), session.getMoneyA()));
        inventory.setItem(7, moneyItem(session.getB(), session.getMoneyB()));
        inventory.setItem(4, info(Material.CLOCK, subtitle("gui.safety-countdown", "Releasing in {seconds}s").replace("{seconds}", String.valueOf(session.getSafetySecondsRemaining()))));
        inventory.setItem(22, info(Material.EMERALD, text("gui.safety-shield-title", "Safe release")));
    }

    public static boolean isSafetyInventory(InventoryView view) {
        return view != null && view.getTopInventory().getHolder() instanceof Holder;
    }

    private static ItemStack moneyItem(Player player, double amount) {
        String name = text("gui.money-player-title", "{player}'s money").replace("{player}", player.getName());
        if (amount > 0D) {
            return named(Material.GOLD_INGOT, plugin == null ? name : plugin.colorize("&6" + name), plugin == null ? MoneyFormat.format(amount) : plugin.colorize("&e" + MoneyFormat.format(amount)));
        }
        return named(Material.GRAY_DYE, plugin == null ? name : plugin.colorize("&7" + name), plugin == null ? "" : plugin.colorize("&8" + text("gui.money-none", "No money offered")));
    }

    private static void fillOffer(Inventory inventory, int[] slots, List<ItemStack> items) {
        for (int i = 0; i < Math.min(slots.length, items.size()); i++) {
            inventory.setItem(slots[i], items.get(i));
        }
    }

    private static ItemStack playerHead(Player player, String subtitle) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        if (meta != null) {
            meta.setOwningPlayer(player);
            meta.setDisplayName(player.getName());
            meta.setLore(List.of(subtitle));
            head.setItemMeta(meta);
        }
        return head;
    }

    private static ItemStack info(Material material, String text) {
        return named(material, text);
    }

    private static ItemStack named(Material material, String title, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(title);
            if (lore.length > 0 && !lore[0].isEmpty()) {
                meta.setLore(List.of(lore));
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    private static String title() {
        return text("gui.safety-title", "SafeTrade | Safety Hold");
    }

    private static String subtitle(String path, String fallback) {
        return plugin == null ? fallback : plugin.getText(path, fallback);
    }

    private static String text(String path, String fallback) {
        return plugin == null ? fallback : plugin.getText(path, fallback);
    }
}
