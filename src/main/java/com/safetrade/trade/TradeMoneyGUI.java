package com.safetrade.trade;

import com.safetrade.SafeTradePlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Keypad style money panel. All layout constants and click handling live in this class so the
 * rendered slots and the click logic can never drift apart.
 */
public final class TradeMoneyGUI {

    private static final int SIZE = 54;

    private static final int BET_SLOT = 4;
    private static final int INPUT_SLOT = 13;

    private static final int[] DIGIT_SLOTS = {10, 11, 12, 19, 20, 21, 28, 29, 30};
    private static final int DOT_SLOT = 37;
    private static final int ZERO_SLOT = 38;
    private static final int BACKSPACE_SLOT = 39;

    private static final int[] QUICK_SLOTS = {14, 15, 16, 23};
    private static final int HALF_SLOT = 24;
    private static final int MAX_SLOT = 25;
    private static final int CLEAR_SLOT = 32;
    private static final int REMOVE_SLOT = 33;
    private static final int HELP_SLOT = 34;

    private static final int[] CANCEL_SLOTS = {45, 46, 47};
    private static final int[] CONFIRM_SLOTS = {51, 52, 53};

    private static final int MAX_INTEGER_DIGITS = 12;
    private static final int MAX_DECIMALS = 2;

    private static SafeTradePlugin plugin;

    private TradeMoneyGUI() {
    }

    /** Marker holder so the panel is recognised by holder, not by (colored) title text. */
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

    public static void open(Player player) {
        TradeSession session = session(player);
        if (session == null) {
            return;
        }
        session.clearMoneyInput(player);
        Holder holder = new Holder();
        Inventory inventory = Bukkit.createInventory(holder, SIZE, t("title", "&8SafeTrade &7| &6Money Bet"));
        holder.inventory = inventory;
        update(inventory, player, session);
        player.openInventory(inventory);
    }

    public static boolean isMoneyInventory(InventoryView view) {
        return view != null && view.getTopInventory().getHolder() instanceof Holder;
    }

    public static void refresh(Player player) {
        TradeSession session = session(player);
        InventoryView view = player.getOpenInventory();
        if (session != null && isMoneyInventory(view)) {
            update(view.getTopInventory(), player, session);
        }
    }

    // ------------------------------------------------------------------ rendering

    public static void update(Inventory inventory, Player player, TradeSession session) {
        inventory.clear();
        ItemStack filler = item(Material.BLACK_STAINED_GLASS_PANE, " ");
        ItemStack divider = item(Material.GRAY_STAINED_GLASS_PANE, " ");
        for (int slot = 0; slot < SIZE; slot++) {
            inventory.setItem(slot, filler);
        }
        for (int slot : new int[]{18, 27, 36, 26, 35, 44}) {
            inventory.setItem(slot, divider);
        }

        Double balance = balanceOf(player);
        double limit = plugin.getTradeManager().getMoneyLimit(player);
        BigDecimal typed = parse(session.getMoneyInput(player));
        String status = validate(typed, balance, limit);
        boolean valid = status == null;
        double applied = player.equals(session.getA()) ? session.getMoneyA() : session.getMoneyB();

        inventory.setItem(BET_SLOT, betItem(applied, balance, limit));
        inventory.setItem(INPUT_SLOT, inputItem(session.getMoneyInput(player), typed, status));

        for (int i = 0; i < DIGIT_SLOTS.length; i++) {
            ItemStack key = item(Material.WHITE_CONCRETE, "&f&l" + (i + 1), t("digit-lore", "&7Add {digit}").replace("{digit}", String.valueOf(i + 1)));
            key.setAmount(i + 1);
            inventory.setItem(DIGIT_SLOTS[i], key);
        }
        inventory.setItem(DOT_SLOT, item(Material.SLIME_BALL, "&a&l.", t("dot-lore", "&7Add a decimal point (max 2 decimals).")));
        inventory.setItem(ZERO_SLOT, item(Material.LIGHT_GRAY_CONCRETE, "&f&l0", t("digit-lore", "&7Add {digit}").replace("{digit}", "0")));
        inventory.setItem(BACKSPACE_SLOT, item(Material.ARROW, t("backspace-title", "&cBackspace"), t("backspace-lore", "&7Remove the last character.")));

        List<Double> quick = quickAmounts();
        for (int i = 0; i < QUICK_SLOTS.length; i++) {
            if (i < quick.size()) {
                String shown = MoneyFormat.format(quick.get(i));
                inventory.setItem(QUICK_SLOTS[i], item(Material.GOLD_NUGGET, "&e+" + shown,
                        t("quick-lore", "&7Add {amount} to the typed amount.").replace("{amount}", shown)));
            }
        }
        inventory.setItem(HALF_SLOT, item(Material.IRON_INGOT, t("half-title", "&bHalf of balance"),
                t("half-lore", "&7Fill in half of your balance."), balance == null ? "" : "&7(" + MoneyFormat.format(balance) + ")"));
        inventory.setItem(MAX_SLOT, item(Material.DIAMOND, t("max-title", "&bMax"),
                t("max-lore", "&7Fill in the most you can offer."), limit > 0D ? t("max-limit-lore", "&7Limit: &f{limit}").replace("{limit}", MoneyFormat.format(limit)) : ""));
        inventory.setItem(CLEAR_SLOT, item(Material.BARRIER, t("clear-title", "&cClear input"), t("clear-lore", "&7Reset the typed amount.")));

        ItemStack remove = item(Material.RED_DYE, t("remove-title", "&cRemove my bet"),
                applied > 0D ? t("remove-lore", "&7Take back your {amount} from this trade.").replace("{amount}", MoneyFormat.format(applied))
                        : t("remove-none-lore", "&7You have no money in this trade."));
        inventory.setItem(REMOVE_SLOT, remove);
        inventory.setItem(HELP_SLOT, item(Material.BOOK, t("help-title", "&eHow it works"),
                t("help-line-1", "&7Type an amount, then press Confirm."),
                t("help-line-2", "&7Money is only taken when the trade completes."),
                t("help-line-3", "&7Changing the bet resets both accepts.")));

        ItemStack cancel = item(Material.RED_CONCRETE, t("cancel-title", "&c&lBack"), t("cancel-lore", "&7Return to the trade without changes."));
        for (int slot : CANCEL_SLOTS) {
            inventory.setItem(slot, cancel);
        }

        ItemStack confirm = item(valid ? Material.LIME_CONCRETE : Material.GRAY_CONCRETE,
                valid ? t("confirm-title", "&a&lConfirm") : t("confirm-disabled-title", "&7&lConfirm"),
                valid ? t("confirm-lore", "&7Offer &e{amount}&7 in this trade.").replace("{amount}", MoneyFormat.format(typed.doubleValue()))
                        : status);
        if (valid) {
            glow(confirm);
        }
        for (int slot : CONFIRM_SLOTS) {
            inventory.setItem(slot, confirm);
        }
    }

    private static ItemStack betItem(double applied, Double balance, double limit) {
        List<String> lore = new ArrayList<>();
        lore.add(t("bet-applied", "&7In this trade: &e{amount}").replace("{amount}", MoneyFormat.format(applied)));
        lore.add(balance == null ? t("vault-missing", "&cVault / economy unavailable")
                : t("bet-balance", "&7Your balance: &a{amount}").replace("{amount}", MoneyFormat.format(balance)));
        if (limit > 0D) {
            lore.add(t("bet-limit", "&7Your limit: &f{amount}").replace("{amount}", MoneyFormat.format(limit)));
        }
        ItemStack stack = item(Material.GOLD_INGOT, t("bet-title", "&6Your money bet"), lore.toArray(new String[0]));
        if (applied > 0D) {
            glow(stack);
        }
        return stack;
    }

    private static ItemStack inputItem(String raw, BigDecimal typed, String status) {
        String shown = raw == null || raw.isBlank() ? "0" : raw;
        String statusLine = typed == null
                ? t("input-empty", "&7Use the keypad to type an amount.")
                : (status == null ? t("input-ok", "&aLooks good - press Confirm.") : status);
        String pretty = typed == null ? "" : t("input-pretty", "&7= &e{amount}").replace("{amount}", MoneyFormat.format(typed.doubleValue()));
        return item(Material.OAK_SIGN, t("input-title", "&eTyped amount: &f{input}").replace("{input}", shown), pretty, statusLine);
    }

    // ------------------------------------------------------------------ input handling

    public static void handleClick(Player player, int slot) {
        TradeSession session = session(player);
        if (session == null || slot < 0 || slot >= SIZE) {
            return;
        }
        TradeManager manager = plugin.getTradeManager();

        for (int i = 0; i < DIGIT_SLOTS.length; i++) {
            if (DIGIT_SLOTS[i] == slot) {
                typeKey(player, session, String.valueOf(i + 1));
                return;
            }
        }
        if (slot == ZERO_SLOT) {
            typeKey(player, session, "0");
            return;
        }
        if (slot == DOT_SLOT) {
            typeKey(player, session, ".");
            return;
        }
        if (slot == BACKSPACE_SLOT) {
            String input = session.getMoneyInput(player);
            if (input != null && !input.isEmpty()) {
                session.setMoneyInput(player, input.substring(0, input.length() - 1));
            }
            click(player);
            refresh(player);
            return;
        }
        if (slot == CLEAR_SLOT) {
            session.clearMoneyInput(player);
            click(player);
            refresh(player);
            return;
        }
        for (int i = 0; i < QUICK_SLOTS.length; i++) {
            List<Double> quick = quickAmounts();
            if (QUICK_SLOTS[i] == slot && i < quick.size()) {
                addToInput(player, session, BigDecimal.valueOf(quick.get(i)));
                return;
            }
        }
        if (slot == HALF_SLOT || slot == MAX_SLOT) {
            fillFromBalance(player, session, slot == HALF_SLOT);
            return;
        }
        if (slot == REMOVE_SLOT) {
            if (manager.clearMoney(player)) {
                plugin.playSound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP);
            }
            refresh(player);
            return;
        }
        if (contains(CANCEL_SLOTS, slot)) {
            click(player);
            manager.reopenTradeGui(session);
            return;
        }
        if (contains(CONFIRM_SLOTS, slot)) {
            confirm(player, session);
        }
    }

    private static void typeKey(Player player, TradeSession session, String key) {
        String current = session.getMoneyInput(player);
        current = current == null ? "" : current;
        String next = current;
        if (".".equals(key)) {
            if (current.contains(".")) {
                deny(player);
                return;
            }
            next = current.isEmpty() ? "0." : current + ".";
        } else {
            int dot = current.indexOf('.');
            if (dot >= 0) {
                if (current.length() - dot - 1 >= MAX_DECIMALS) {
                    deny(player);
                    return;
                }
                next = current + key;
            } else if ("0".equals(current)) {
                next = key;
            } else if (current.length() >= MAX_INTEGER_DIGITS) {
                deny(player);
                return;
            } else {
                next = current + key;
            }
        }
        session.setMoneyInput(player, next);
        click(player);
        refresh(player);
    }

    private static void addToInput(Player player, TradeSession session, BigDecimal extra) {
        BigDecimal base = parse(session.getMoneyInput(player));
        BigDecimal sum = (base == null ? BigDecimal.ZERO : base).add(extra).setScale(MAX_DECIMALS, RoundingMode.DOWN);
        if (sum.toBigInteger().toString().length() > MAX_INTEGER_DIGITS) {
            deny(player);
            return;
        }
        session.setMoneyInput(player, MoneyFormat.plain(sum));
        click(player);
        refresh(player);
    }

    private static void fillFromBalance(Player player, TradeSession session, boolean half) {
        Double balance = balanceOf(player);
        if (balance == null || balance <= 0D) {
            deny(player);
            return;
        }
        double limit = plugin.getTradeManager().getMoneyLimit(player);
        BigDecimal value = BigDecimal.valueOf(balance);
        if (limit > 0D) {
            value = value.min(BigDecimal.valueOf(limit));
        }
        if (half) {
            value = value.divide(BigDecimal.valueOf(2), MAX_DECIMALS + 2, RoundingMode.DOWN);
        }
        value = value.setScale(MAX_DECIMALS, RoundingMode.DOWN);
        if (value.signum() <= 0 || value.toBigInteger().toString().length() > MAX_INTEGER_DIGITS) {
            deny(player);
            return;
        }
        session.setMoneyInput(player, MoneyFormat.plain(value));
        click(player);
        refresh(player);
    }

    private static void confirm(Player player, TradeSession session) {
        BigDecimal typed = parse(session.getMoneyInput(player));
        if (typed == null || typed.signum() <= 0) {
            player.sendMessage(plugin.getPrefixedText("messages.money-invalid", "&cEnter a valid amount."));
            deny(player);
            return;
        }
        TradeManager manager = plugin.getTradeManager();
        if (manager.setMoney(player, typed.doubleValue())) {
            plugin.playSound(player, Sound.ENTITY_EXPERIENCE_ORB_PICKUP);
            session.clearMoneyInput(player);
            manager.reopenTradeGui(session);
        } else {
            deny(player);
            refresh(player);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Returns a human readable problem with the typed amount, or null when it can be confirmed. */
    private static String validate(BigDecimal typed, Double balance, double limit) {
        if (!plugin.isVaultEnabled()) {
            return t("vault-missing", "&cVault / economy unavailable");
        }
        if (!plugin.getConfig().getBoolean("settings.enable-money-trades", true)) {
            return t("money-disabled", "&cMoney trades are disabled.");
        }
        if (typed == null) {
            return t("input-empty", "&7Use the keypad to type an amount.");
        }
        if (typed.signum() <= 0) {
            return t("input-zero", "&cThe amount must be above 0.");
        }
        if (limit > 0D && typed.doubleValue() > limit) {
            return t("input-over-limit", "&cOver your limit of {amount}.").replace("{amount}", MoneyFormat.format(limit));
        }
        if (balance != null && typed.doubleValue() > balance) {
            return t("input-over-balance", "&cYou do not have enough money.");
        }
        return null;
    }

    private static BigDecimal parse(String input) {
        if (input == null || input.isBlank() || ".".equals(input)) {
            return null;
        }
        String cleaned = input.endsWith(".") ? input.substring(0, input.length() - 1) : input;
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Double balanceOf(Player player) {
        if (plugin == null || !plugin.isVaultEnabled()) {
            return null;
        }
        return plugin.getTradeManager().getBalance(player);
    }

    private static List<Double> quickAmounts() {
        List<Double> configured = plugin.getConfig().getDoubleList("settings.money-quick-amounts");
        List<Double> result = new ArrayList<>();
        if (configured.isEmpty()) {
            result.add(100D);
            result.add(1000D);
            result.add(10000D);
            result.add(100000D);
            return result;
        }
        for (Double value : configured) {
            if (value != null && value > 0D && result.size() < QUICK_SLOTS.length) {
                result.add(value);
            }
        }
        return result;
    }

    private static boolean contains(int[] slots, int slot) {
        for (int candidate : slots) {
            if (candidate == slot) {
                return true;
            }
        }
        return false;
    }

    private static void click(Player player) {
        plugin.playSound(player, Sound.UI_BUTTON_CLICK);
    }

    private static void deny(Player player) {
        plugin.playSound(player, Sound.BLOCK_NOTE_BLOCK_BASS);
    }

    private static TradeSession session(Player player) {
        return plugin == null ? null : plugin.getTradeManager().getSession(player);
    }

    private static String t(String key, String fallback) {
        return plugin == null ? fallback : plugin.getText("gui.money." + key, fallback);
    }

    private static ItemStack item(Material material, String title, String... loreLines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(plugin == null ? title : plugin.colorize(title));
            List<String> lore = new ArrayList<>();
            for (String line : loreLines) {
                if (line != null && !line.isEmpty()) {
                    lore.add(plugin == null ? line : plugin.colorize(line));
                }
            }
            if (!lore.isEmpty()) {
                meta.setLore(lore);
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ENCHANTS);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static void glow(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setEnchantmentGlintOverride(true);
            stack.setItemMeta(meta);
        }
    }
}
