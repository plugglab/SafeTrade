package com.safetrade.trade;

import com.safetrade.SafeTradePlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.List;

public class TradeGUI {

    private static final int[] OFFER_A_SLOTS = {9, 10, 11, 12, 18, 19, 20, 21, 27, 28, 29, 30, 36, 37, 38, 39};
    private static final int[] OFFER_B_SLOTS = {14, 15, 16, 17, 23, 24, 25, 26, 32, 33, 34, 35, 41, 42, 43, 44};
    private static final int[] ACCEPT_SLOTS_A = {45, 46, 47};
    private static final int[] ACCEPT_SLOTS_B = {51, 52, 53};
    public static final int ACCEPT_SLOT_A = ACCEPT_SLOTS_A[0];
    public static final int ACCEPT_SLOT_B = ACCEPT_SLOTS_B[0];
    private static final int MONEY_BUTTON_SLOT = 4;
    private static final int MONEY_A_SLOT = 1;
    private static final int MONEY_B_SLOT = 7;
    private static final int STATUS_SLOT = 49;
    private static final int[] CENTER_DIVIDER_SLOTS = {13, 22, 31, 40};
    private static SafeTradePlugin plugin;

    /** Marker holder so the GUI is recognised by holder, not by title text. */
    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static void init(SafeTradePlugin pluginInstance) {
        plugin = pluginInstance;
    }

    public static void open(TradeSession s) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, getTitle());
        holder.inventory = inv;
        update(inv, s);
        s.getA().openInventory(inv);
        s.getB().openInventory(inv);
    }

    public static void update(Inventory inv, TradeSession s) {
        inv.clear();
        ItemStack filler = createNamedItem(Material.BLACK_STAINED_GLASS_PANE, " ");
        for (int slot = 0; slot < 54; slot++) {
            inv.setItem(slot, filler);
        }
        for (int slot : OFFER_A_SLOTS) {
            inv.setItem(slot, null);
        }
        for (int slot : OFFER_B_SLOTS) {
            inv.setItem(slot, null);
        }
        ItemStack divider = createNamedItem(Material.LIGHT_BLUE_STAINED_GLASS_PANE, " ");
        for (int slot : CENTER_DIVIDER_SLOTS) {
            inv.setItem(slot, divider);
        }
        ItemStack border = createNamedItem(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int slot : new int[]{48, 50}) {
            inv.setItem(slot, border);
        }

        fillOffer(inv, OFFER_A_SLOTS, s.getOfferA());
        fillOffer(inv, OFFER_B_SLOTS, s.getOfferB());

        inv.setItem(0, createPlayerItem(s.getA(), text("gui.player-offer-lore", "Items offered by this player")));
        inv.setItem(8, createPlayerItem(s.getB(), text("gui.player-offer-lore", "Items offered by this player")));
        inv.setItem(MONEY_A_SLOT, createMoneyItem(s.getA(), s.getMoneyA()));
        inv.setItem(MONEY_B_SLOT, createMoneyItem(s.getB(), s.getMoneyB()));

        inv.setItem(2, createInfoItem(Material.HOPPER, text("gui.add-title", "Add Items"), text("gui.add-lore", "Left click adds 1. Right click adds the whole stack.")));
        inv.setItem(3, createInfoItem(Material.CHEST, text("gui.capacity-title", "Capacity"), text("gui.capacity-lore", "Each player can offer up to {max} stacked item slots.")));
        inv.setItem(MONEY_BUTTON_SLOT, createMoneyButton());
        inv.setItem(5, createInfoItem(Material.BOOK, text("gui.accept-rules-title", "Accept Rules"), text("gui.accept-rules-lore", "Any change resets both accept buttons.")));
        inv.setItem(6, createInfoItem(Material.DROPPER, text("gui.remove-title", "Remove Items"), text("gui.remove-lore", "Left click removes 1. Right click removes the whole stack.")));

        ItemStack acceptA = createAcceptItem(s.getA().getName(), s.isAcceptedA());
        for (int slot : ACCEPT_SLOTS_A) {
            inv.setItem(slot, acceptA);
        }
        ItemStack acceptB = createAcceptItem(s.getB().getName(), s.isAcceptedB());
        for (int slot : ACCEPT_SLOTS_B) {
            inv.setItem(slot, acceptB);
        }
        inv.setItem(STATUS_SLOT, createStatusItem(s));
    }

    private static void fillOffer(Inventory inv, int[] slots, List<ItemStack> items) {
        for (int i = 0; i < Math.min(slots.length, items.size()); i++) {
            inv.setItem(slots[i], items.get(i));
        }
    }

    private static ItemStack createPlayerItem(Player player, String subtitle) {
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        if (meta != null) {
            meta.setOwningPlayer(player);
            meta.setDisplayName(color("&e") + text("gui.player-title", "{player}'s Offer").replace("{player}", player.getName()));
            meta.setLore(List.of(color("&7") + subtitle));
            head.setItemMeta(meta);
        }
        return head;
    }

    private static ItemStack createMoneyItem(Player player, double amount) {
        String name = text("gui.money-player-title", "{player}'s money").replace("{player}", player.getName());
        if (amount > 0D) {
            ItemStack stack = createNamedItem(Material.GOLD_INGOT, color("&6") + name,
                    color("&e") + MoneyFormat.format(amount));
            glow(stack);
            return stack;
        }
        return createNamedItem(Material.GRAY_DYE, color("&7") + name,
                color("&8") + text("gui.money-none", "No money offered"));
    }

    private static ItemStack createMoneyButton() {
        ItemStack stack = createNamedItem(Material.EMERALD, color("&a") + text("gui.money-title", "Money Bet"),
                color("&7") + text("gui.money-lore", "Click to set a custom money amount for this trade."));
        glow(stack);
        return stack;
    }

    private static ItemStack createAcceptItem(String playerName, boolean accepted) {
        Material material = accepted ? Material.LIME_CONCRETE : Material.RED_CONCRETE;
        String title = accepted
                ? color("&a") + text("gui.accepted-title", "{player} accepted").replace("{player}", playerName)
                : color("&c") + text("gui.pending-title", "{player} pending").replace("{player}", playerName);
        String lore = color("&7") + (accepted
                ? text("gui.accepted-lore", "Waiting for the other player.")
                : text("gui.pending-lore", "Click to confirm your side."));
        ItemStack stack = createNamedItem(material, title, lore);
        if (accepted) {
            glow(stack);
        }
        return stack;
    }

    private static ItemStack createStatusItem(TradeSession s) {
        boolean locked = s.bothAccepted();
        String statusText = locked
                ? color("&a") + text("gui.status-locked-title", "Trade locked in")
                : color("&e") + text("gui.status-review-title", "Review the offers");
        List<String> lore = new ArrayList<>();
        lore.add(color("&7") + text("gui.status-lore", "Both players must accept the current offer."));
        lore.add(" ");
        lore.add(summaryStacks(s.getA().getName(), s.getOfferA().size()));
        lore.add(summaryMoney(s.getA().getName(), s.getMoneyA()));
        lore.add(" ");
        lore.add(summaryStacks(s.getB().getName(), s.getOfferB().size()));
        lore.add(summaryMoney(s.getB().getName(), s.getMoneyB()));
        ItemStack stack = createNamedItem(locked ? Material.BELL : Material.CLOCK, statusText, lore.toArray(new String[0]));
        if (locked) {
            glow(stack);
        }
        return stack;
    }

    private static String summaryStacks(String player, int stacks) {
        return color("&f") + text("gui.summary-line", "{player}: {amount}/{max} stacks")
                .replace("{player}", player)
                .replace("{amount}", String.valueOf(stacks))
                .replace("{max}", String.valueOf(getOfferSlotLimit()));
    }

    private static String summaryMoney(String player, double money) {
        return color("&6") + text("gui.summary-money-line", "{player}: {amount} money")
                .replace("{player}", player)
                .replace("{amount}", MoneyFormat.format(money));
    }

    private static ItemStack createInfoItem(Material material, String title, String lore) {
        return createNamedItem(material, color("&b") + title, color("&7") + lore);
    }

    private static ItemStack createNamedItem(Material material, String title, String... loreLines) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(title);
            if (loreLines.length > 0) {
                meta.setLore(List.of(loreLines));
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            item.setItemMeta(meta);
        }
        return item;
    }

    private static void glow(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setEnchantmentGlintOverride(true);
            stack.setItemMeta(meta);
        }
    }

    public static boolean isTradeInventory(InventoryView view) {
        return view != null && view.getTopInventory().getHolder() instanceof Holder;
    }

    public static boolean isOwnOfferSlot(Player player, TradeSession session, int slot) {
        if (player.equals(session.getA())) {
            return isOfferSlot(slot, OFFER_A_SLOTS);
        }
        if (player.equals(session.getB())) {
            return isOfferSlot(slot, OFFER_B_SLOTS);
        }
        return false;
    }

    public static boolean isAcceptSlot(Player player, TradeSession session, int slot) {
        if (player.equals(session.getA())) {
            return isOfferSlot(slot, ACCEPT_SLOTS_A);
        }
        if (player.equals(session.getB())) {
            return isOfferSlot(slot, ACCEPT_SLOTS_B);
        }
        return false;
    }

    public static int getOfferSlotLimit() {
        if (plugin == null) {
            return OFFER_A_SLOTS.length;
        }
        int configured = plugin.getConfig().getInt("settings.max-offer-slots", OFFER_A_SLOTS.length);
        return Math.max(1, Math.min(configured, OFFER_A_SLOTS.length));
    }

    public static int getMaxPhysicalOfferSlots() {
        return OFFER_A_SLOTS.length;
    }

    private static boolean isOfferSlot(int slot, int[] slots) {
        for (int offerSlot : slots) {
            if (offerSlot == slot) {
                return true;
            }
        }
        return false;
    }

    private static String getTitle() {
        return text("gui.title", "SafeTrade | Secure Exchange");
    }

    private static String color(String text) {
        return plugin == null ? text : plugin.colorize(text);
    }

    private static String text(String path, String fallback) {
        String value = plugin == null ? fallback : plugin.getText(path, fallback);
        return value.replace("{max}", String.valueOf(getOfferSlotLimit()));
    }
}
