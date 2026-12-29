package com.safetrade.listeners;

import com.safetrade.SafeTradePlugin;
import com.safetrade.update.VersionChecker;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;

public class SystemListener implements Listener {

    private final SafeTradePlugin plugin;

    public SystemListener(SafeTradePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onServiceRegister(ServiceRegisterEvent event) {
        if (isEconomyService(event.getProvider().getService())) {
            plugin.refreshEconomy();
        }
    }

    @EventHandler
    public void onServiceUnregister(ServiceUnregisterEvent event) {
        if (isEconomyService(event.getProvider().getService())) {
            plugin.refreshEconomy();
        }
    }

    private boolean isEconomyService(Class<?> service) {
        return service != null && "net.milkbowl.vault.economy.Economy".equals(service.getName());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.getTradeManager().releaseExpiredHolds(player);

        if (!player.hasPermission("safetrade.admin")) {
            return;
        }

        VersionChecker versionChecker = plugin.getVersionChecker();
        if (versionChecker == null || !versionChecker.isUpdateAvailable()) {
            return;
        }

        player.sendMessage(plugin.formatValuePrefixed(
                "messages.update-available",
                "&eSafeTrade update available: &b{value}",
                versionChecker.getLatestVersion()
        ));
        player.sendMessage(plugin.formatValuePrefixed(
                "messages.update-link",
                "&7Download: &f{value}",
                versionChecker.getLatestUrl()
        ));
    }
}
