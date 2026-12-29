package com.safetrade.trade;

import com.safetrade.SafeTradePlugin;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Remembers which players turned incoming trade requests off with /tradetoggle.
 */
public final class TradeToggleStore {

    private final SafeTradePlugin plugin;
    private final File file;
    private final Set<UUID> disabled = new HashSet<>();

    public TradeToggleStore(SafeTradePlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "request-toggles.yml");
        load();
    }

    public boolean acceptsRequests(UUID playerId) {
        return !disabled.contains(playerId);
    }

    /**
     * Flips the setting for a player and returns the new state (true = accepting requests).
     */
    public boolean toggle(UUID playerId) {
        boolean nowAccepting;
        if (disabled.remove(playerId)) {
            nowAccepting = true;
        } else {
            disabled.add(playerId);
            nowAccepting = false;
        }
        save();
        return nowAccepting;
    }

    private void load() {
        if (!file.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        for (String raw : yaml.getStringList("requests-disabled")) {
            try {
                disabled.add(UUID.fromString(raw));
            } catch (IllegalArgumentException ignored) {
                // skip broken entries
            }
        }
    }

    private void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        List<String> ids = new ArrayList<>();
        for (UUID id : disabled) {
            ids.add(id.toString());
        }
        yaml.set("requests-disabled", ids);
        try {
            plugin.getDataFolder().mkdirs();
            yaml.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not save request-toggles.yml: " + e.getMessage());
        }
    }
}
