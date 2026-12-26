package com.wasteofplastic.invswitcher.listeners;

import java.util.HashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.entity.Player;

import com.wasteofplastic.invswitcher.InvSwitcher;
import com.wasteofplastic.invswitcher.Store;

import world.bentobox.bentobox.api.events.island.IslandEnterEvent;
import world.bentobox.bentobox.api.events.player.PlayerBaseEvent;
import world.bentobox.bentobox.api.events.player.PlayerResetEnderChestEvent;
import world.bentobox.bentobox.api.events.player.PlayerResetExpEvent;
import world.bentobox.bentobox.api.events.player.PlayerResetHealthEvent;
import world.bentobox.bentobox.api.events.player.PlayerResetHungerEvent;
import world.bentobox.bentobox.api.events.player.PlayerResetInventoryEvent;
import world.bentobox.bentobox.api.events.player.PlayerResetMoneyEvent;
import world.bentobox.bentobox.database.objects.Island;
import world.bentobox.bentobox.util.Util;

/**
 * Handles all teleportation events, e.g., player teleporting into world
 *
 * @author tastybento
 *
 */
public class PlayerListener implements Listener {

    private final InvSwitcher addon;
    /**
     * Players whose open container is being closed by InvSwitcher as part of a store/load
     * switch. Ender Chest close-syncs are suppressed for them, because during a world change
     * {@code player.getWorld()} already returns the destination world, so a sync would write the
     * old world's Ender Chest into the new world's slot. The caller saves the Ender Chest itself.
     */
    private final Set<UUID> switching = new HashSet<>();

    /**
     * @param addon - Add-on
     */
    public PlayerListener(InvSwitcher addon) {
        this.addon = addon;
    }

    /**
     * Loads inventory
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled=true)
    public void onWorldEnter(final PlayerChangedWorldEvent event) {
        /*
         * 0. From same world (e.g., nether/end) to same world.
         * 1. From non-game world to non-game world
         * 2. From non-game world to game world
         * 3. From game world to non-game world
         * 4. From game world to another game world
         *
         */
        World from = event.getFrom();
        World to = event.getPlayer().getWorld();
        if (Util.sameWorld(to, from) || (!addon.getWorlds().contains(from) && !addon.getWorlds().contains(to))) {
            return;
        }
        closeOpenContainer(event.getPlayer());
        addon.getStore().storeInventory(event.getPlayer(), from);
        addon.getStore().getInventory(event.getPlayer(), to);
    }

    /**
     * Handles inventory switching when a player enters an island they own or are a team member of.
     * Only triggers when per-island switching is enabled and the player belongs to multiple islands.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onIslandEnter(IslandEnterEvent event) {
        if (!addon.getSettings(event.getIsland().getWorld()).isIslandsActive()) {
            return;
        }

        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player == null) {
            return;
        }

        World world = player.getWorld();
        if (!addon.getWorlds().contains(world)) {
            return;
        }

        Island island = event.getIsland();
        if (!Util.sameWorld(world, island.getWorld())) {
            // This event comes before the teleport, so the player is still in another world.
            // onWorldEnter does the switch when they arrive.
            return;
        }

        // Only switch if the player is on the team of the island they're entering
        if (!Store.isOnTeam(island, player.getUniqueId())) {
            return;
        }

        World overworld = Util.getWorld(world);
        int count = addon.getIslands().getNumberOfConcurrentIslands(
                player.getUniqueId(), Objects.requireNonNull(overworld));
        if (count <= 1) {
            // The key is the same, unless they had several islands and this is the one that is left
            if (addon.getStore().enterOnlyIsland(player, world, island)) {
                switchToIsland(player, world, island);
            }
            return;
        }

        // Compute new key and compare to current key
        String newKey = addon.getStore().getStorageKey(player, world, island);
        String currentKeyValue = addon.getStore().getCurrentKey(player);
        if (newKey.equals(currentKeyValue)) {
            return; // same island, no switch
        }

        // If currentKey is a world-only key (no "/"), the player is transitioning from
        // single-island to multi-island mode. Upgrade the key so storeInventory saves to
        // the correct island-specific key instead of the world key.
        if (currentKeyValue != null && !currentKeyValue.contains("/")
                && !upgradeWorldKey(player, world, overworld, island)) {
            return;
        }

        switchToIsland(player, world, island);
    }

    /**
     * Gives the data under the world-only key to the island it belongs to.
     * @return true if that is not the island being entered, so the player has to be switched
     */
    private boolean upgradeWorldKey(Player player, World world, World overworld, Island island) {
        Optional<Island> recorded = addon.getStore().getRecordedIsland(player, world);
        Island oldIsland = addon.getIslands().getIsland(overworld, player.getUniqueId());
        if (recorded.isPresent()) {
            addon.getStore().upgradeWorldKeyToIsland(player, world, recorded.get());
            // They already have the inventory of the recorded island
            return !recorded.get().getUniqueId().equals(island.getUniqueId());
        }
        if (oldIsland != null && !oldIsland.getUniqueId().equals(island.getUniqueId())) {
            addon.getStore().upgradeWorldKeyToIsland(player, world, oldIsland);
        } else {
            // Primary island is the one being entered; find another owned island
            addon.getIslands().getIslands(overworld, player.getUniqueId()).stream()
                    .filter(i -> !i.getUniqueId().equals(island.getUniqueId()))
                    .findFirst()
                    .ifPresent(i -> addon.getStore().upgradeWorldKeyToIsland(player, world, i));
        }
        return true;
    }

    private void switchToIsland(Player player, World world, Island island) {
        // Close any open container first to prevent cursor/container desync, then store old and load new
        closeOpenContainer(player);
        addon.getStore().storeInventory(player, world);
        addon.getStore().getInventory(player, world, island);
    }


    /**
     * Loads inventory
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled=true)
    public void onPlayerJoin(final PlayerJoinEvent event) {
        if (addon.getWorlds().contains(event.getPlayer().getWorld()) && addon.getStore().isWorldStored(event.getPlayer(), event.getPlayer().getWorld())) {
            addon.getStore().getInventory(event.getPlayer(), event.getPlayer().getWorld());
        }
    }

    /**
     * Handles inventory switching when a player respawns on a different island they own.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!addon.getSettings(event.getRespawnLocation().getWorld()).isIslandsActive()) {
            return;
        }

        Player player = event.getPlayer();
        World world = event.getRespawnLocation().getWorld();
        if (world == null || !addon.getWorlds().contains(world)) {
            return;
        }

        // Determine which island the respawn location is on
        Optional<Island> islandOpt = addon.getIslands().getIslandAt(event.getRespawnLocation());
        if (islandOpt.isEmpty()) {
            return;
        }

        Island island = islandOpt.get();
        String newKey = addon.getStore().getStorageKey(player, world, island);
        String currentKeyValue = addon.getStore().getCurrentKey(player);

        if (currentKeyValue != null && !newKey.equals(currentKeyValue)) {
            // Player died on one island, respawning on another they own.
            // Save the post-death state (empty inventory, etc.) to the old island key.
            addon.getStore().storeAndSave(player, world, false);
            // Load the respawn island's inventory
            addon.getStore().getInventory(player, world, island);
        }
    }

    /**
     * Saves inventory
     * @param event - event
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled=true)
    public void onPlayerQuit(final PlayerQuitEvent event) {
        closeOpenContainer(event.getPlayer());
        if (addon.getWorlds().contains(event.getPlayer().getWorld())) {
            addon.getStore().storeAndSave(event.getPlayer(), event.getPlayer().getWorld(), false);
        }
        addon.getStore().removeFromCache(event.getPlayer());
    }

    /**
     * Persists Ender Chest changes immediately upon closing an Ender Chest view so stored
     * snapshots stay synchronized with live Ender Chest state.
     * @param event - inventory close event
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnderChestClose(final InventoryCloseEvent event) {
        if (!addon.getSettings(event.getPlayer().getWorld()).isEnderChest()) {
            return;
        }
        if (event.getInventory().getType() != InventoryType.ENDER_CHEST) {
            return;
        }
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (switching.contains(player.getUniqueId())) {
            return; // closed by closeOpenContainer; the caller stores the Ender Chest
        }
        if (addon.getWorlds().contains(player.getWorld())) {
            addon.getStore().syncEnderChest(player, player.getWorld());
        }
    }

    /**
     * Closes any non-personal container view currently open for the player so cursor items and
     * open container state are settled before inventories are saved or swapped.
     * @param player - player
     */
    private void closeOpenContainer(Player player) {
        if (player == null || player.getOpenInventory() == null
                || player.getOpenInventory().getTopInventory() == null) {
            return;
        }
        InventoryType topType = player.getOpenInventory().getTopInventory().getType();
        if (topType != InventoryType.CRAFTING && topType != InventoryType.CREATIVE) {
            UUID uuid = player.getUniqueId();
            switching.add(uuid);
            try {
                player.closeInventory();
            } finally {
                switching.remove(uuid);
            }
        }
    }

    /**
     * Intercepts BentoBox's inventory reset when the player is not in the BentoBox world.
     * Cancels the direct clear and instead wipes the stored inventory data for that world.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerResetInventory(PlayerResetInventoryEvent event) {
        // If we are not switching inventories, let BentoBox perform its own reset.
        if (!addon.getSettings(event.getWorld()).isInventory()) return;
        if (!shouldInterceptPlayerReset(event)) return;
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player != null) {
            addon.getStore().clearStoredInventoryForWorld(player, event.getWorld(), event.getIsland());
        }
    }

    /**
     * Intercepts BentoBox's ender chest reset when the player is not in the BentoBox world.
     * Cancels the direct clear and instead wipes the stored ender chest data for that world.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerResetEnderChest(PlayerResetEnderChestEvent event) {
        // If we are not switching ender chests, let BentoBox perform its own reset.
        if (!addon.getSettings(event.getWorld()).isEnderChest()) return;
        if (!shouldInterceptPlayerReset(event)) return;
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player != null) {
            addon.getStore().clearStoredEnderChestForWorld(player, event.getWorld(), event.getIsland());
        }
    }

    /**
     * Intercepts BentoBox's experience reset when the player is not in the BentoBox world.
     * Cancels the direct clear and instead zeroes the stored experience for that world.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerResetExp(PlayerResetExpEvent event) {
        // If we are not switching experience, let BentoBox perform its own reset.
        if (!addon.getSettings(event.getWorld()).isExperience()) return;
        if (!shouldInterceptPlayerReset(event)) return;
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player != null) {
            addon.getStore().clearStoredExpForWorld(player, event.getWorld(), event.getIsland());
        }
    }

    /**
     * Intercepts BentoBox's health reset when the player is not in the BentoBox world.
     * Cancels the direct reset and instead removes the stored health for that world
     * (so the player receives max health when they next enter the world).
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerResetHealth(PlayerResetHealthEvent event) {
        // If we are not switching health, let BentoBox perform its own reset.
        if (!addon.getSettings(event.getWorld()).isHealth()) return;
        if (!shouldInterceptPlayerReset(event)) return;
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player != null) {
            addon.getStore().clearStoredHealthForWorld(player, event.getWorld(), event.getIsland());
        }
    }

    /**
     * Intercepts BentoBox's hunger reset when the player is not in the BentoBox world.
     * Cancels the direct reset and instead sets stored food to full (20) for that world.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerResetHunger(PlayerResetHungerEvent event) {
        // If we are not switching food, let BentoBox perform its own reset.
        if (!addon.getSettings(event.getWorld()).isFood()) return;
        if (!shouldInterceptPlayerReset(event)) return;
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player != null) {
            addon.getStore().clearStoredFoodForWorld(player, event.getWorld(), event.getIsland());
        }
    }

    /**
     * Intercepts BentoBox's money reset when the player is not in the BentoBox world. BentoBox's
     * default reset reads the player's <em>current</em> world balance and withdraws it from the
     * event world, which is wrong when the player is elsewhere. Instead, cancel it and zero the
     * stored balance for the event world directly. When the player is in the event world the
     * reset is left to BentoBox, which routes correctly through InvSwitcher's economy.
     * @param event - event
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerResetMoney(PlayerResetMoneyEvent event) {
        if (!addon.getSettings().isMoney()) {
            return;
        }
        if (!shouldInterceptPlayerReset(event)) {
            return;
        }
        event.setCancelled(true);
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player != null) {
            addon.getStore().clearStoredMoneyForWorld(player, event.getWorld(), event.getIsland());
        }
    }

    /**
     * Determines whether InvSwitcher should intercept a BentoBox player reset event.
     * Returns true if the event's world is managed by InvSwitcher, the player is online,
     * and the player is currently in a different world (not the event world).
     * @param event - the reset event
     * @return true if InvSwitcher should cancel the event and handle it itself
     */
    private boolean shouldInterceptPlayerReset(PlayerBaseEvent event) {
        World eventWorld = event.getWorld();
        if (!addon.getWorlds().contains(eventWorld)) {
            return false;
        }
        Player player = Bukkit.getPlayer(event.getPlayerUUID());
        if (player == null) {
            return false;
        }
        // Only intercept if the player is not currently in the event world
        return !Util.sameWorld(player.getWorld(), eventWorld);
    }

}
