package com.wasteofplastic.invswitcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.World.Environment;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockbukkit.mockbukkit.MockBukkit;

import com.google.common.collect.ImmutableSet;
import com.wasteofplastic.invswitcher.dataobjects.InventoryStorage;
import com.wasteofplastic.invswitcher.listeners.PlayerListener;

import net.kyori.adventure.text.Component;
import world.bentobox.bentobox.api.events.island.IslandEnterEvent;
import world.bentobox.bentobox.database.Database;
import world.bentobox.bentobox.database.objects.Island;
import world.bentobox.bentobox.managers.IslandsManager;
import world.bentobox.bentobox.util.Util;

/**
 * Follows a player's items around islands and worlds, using the real store and listener and
 * the events in the order that the server and BentoBox fire them.
 */
class IslandSwitchTest {

    private final UUID uuid = UUID.randomUUID();
    private final Player player = mock(Player.class);
    private final World sky = world("sky");
    private final World acid = world("acid");
    private final World lobby = world("lobby");
    private final IslandsManager islands = mock(IslandsManager.class);
    private final Map<String, InventoryStorage> saved = new HashMap<>();
    private final Settings settings = new Settings();
    private ItemStack[] held = {};
    private Store store;
    private PlayerListener listener;
    private MockedConstruction<Database> databases;
    private MockedStatic<Util> util;
    private MockedStatic<Bukkit> bukkit;

    private static World world(String name) {
        World w = mock(World.class);
        when(w.getName()).thenReturn(name);
        when(w.getEnvironment()).thenReturn(Environment.NORMAL);
        return w;
    }

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        MockBukkit.mock();
        // Only switch inventories and money
        settings.setIslandsActive(true);
        settings.setHealth(false);
        settings.setFood(false);
        settings.setExperience(false);
        settings.setGamemode(false);
        settings.setAdvancements(false);
        settings.setEnderChest(false);
        settings.setStatistics(false);

        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getContents()).thenAnswer(i -> held.clone());
        doAnswer(i -> held = i.getArgument(0)).when(inv).setContents(any());
        doAnswer(i -> held = new ItemStack[0]).when(inv).clear();
        when(player.getInventory()).thenReturn(inv);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getPlayer()).thenReturn(player);

        InvSwitcher addon = mock(InvSwitcher.class);
        when(addon.getSettings(any())).thenReturn(settings);
        when(addon.getWorlds()).thenReturn(Set.of(sky, acid));
        when(addon.getIslands()).thenReturn(islands);
        setIslands(sky);
        setIslands(acid);

        databases = Mockito.mockConstruction(Database.class, (db, context) -> {
            when(db.objectExists(anyString())).thenAnswer(i -> saved.containsKey(i.getArgument(0)));
            when(db.loadObject(anyString())).thenAnswer(i -> saved.get(i.getArgument(0)));
            when(db.saveObjectAsync(any())).thenAnswer(i -> {
                saved.put(uuid.toString(), i.getArgument(0));
                return CompletableFuture.completedFuture(true);
            });
        });
        store = new Store(addon);
        when(addon.getStore()).thenReturn(store);
        listener = new PlayerListener(addon);

        util = Mockito.mockStatic(Util.class);
        util.when(() -> Util.getWorld(any())).thenAnswer(i -> i.getArgument(0));
        util.when(() -> Util.sameWorld(any(), any())).thenAnswer(i -> i.getArgument(0) == i.getArgument(1));
        bukkit = Mockito.mockStatic(Bukkit.class, Mockito.CALLS_REAL_METHODS);
        bukkit.when(() -> Bukkit.getPlayer(uuid)).thenReturn(player);
        at(lobby, null);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
        util.close();
        databases.close();
        MockBukkit.unmock();
    }

    private Island island(World world, String id) {
        Island island = mock(Island.class);
        when(island.getUniqueId()).thenReturn(id);
        when(island.getWorld()).thenReturn(world);
        when(island.getMemberSet()).thenReturn(ImmutableSet.of(uuid));
        return island;
    }

    /** Sets the islands the player has in a world, oldest first. The first is the primary one. */
    private void setIslands(World world, Island... list) {
        when(islands.getIslands(world, uuid)).thenReturn(List.of(list));
        when(islands.getNumberOfConcurrentIslands(uuid, world)).thenReturn(list.length);
        when(islands.getIsland(world, uuid)).thenReturn(list.length == 0 ? null : list[0]);
    }

    private void at(World world, Island island) {
        Location location = mock(Location.class);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(location);
        when(islands.getIslandAt(location)).thenReturn(Optional.ofNullable(island));
    }

    /** Teleports the player. BentoBox announces the island before the player has moved. */
    private void teleport(World world, Island island) {
        World from = player.getWorld();
        if (island != null) {
            listener.onIslandEnter(new IslandEnterEvent(island, uuid, false, null, null, null));
        }
        at(world, island);
        if (from != world) {
            listener.onWorldEnter(new PlayerChangedWorldEvent(player, from));
        }
    }

    private void relog() {
        listener.onPlayerQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        listener.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));
    }

    private void hold(Material material) {
        held = new ItemStack[] { new ItemStack(material) };
    }

    private void assertHolding(Material material) {
        assertEquals(1, held.length, "number of stacks held");
        assertEquals(material, held[0].getType());
    }

    private void assertHoldingNothing() {
        assertEquals(0, held.length, "number of stacks held");
    }

    /** Two islands in the sky world with stone on the first and dirt on the second. Ends in the lobby. */
    private void stoneAndDirt(Island one, Island two) {
        setIslands(sky, one, two);
        teleport(sky, one);
        hold(Material.STONE);
        teleport(sky, two);
        assertHoldingNothing();
        hold(Material.DIRT);
        teleport(lobby, null);
        hold(Material.PAPER);
    }

    // --- Going back to one island ---

    @Test
    void testKeepsItemsWhenBackToOneIsland() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        setIslands(sky, one);
        teleport(sky, one);
        assertHolding(Material.STONE);
        relog();
        assertHolding(Material.STONE);
        // And they are still that island's when there is a new one
        Island three = island(sky, "three");
        setIslands(sky, one, three);
        teleport(sky, three);
        assertHoldingNothing();
        teleport(sky, one);
        assertHolding(Material.STONE);
    }

    @Test
    void testKeepsItemsWhenOtherIslandGoesWhileOnRemainingOne() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        teleport(sky, two);
        setIslands(sky, two);
        relog();
        assertHolding(Material.DIRT);
        teleport(lobby, null);
        assertHolding(Material.PAPER);
        teleport(sky, two);
        assertHolding(Material.DIRT);
    }

    @Test
    void testGetsRemainingIslandsItemsWhenCurrentIslandGoes() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        teleport(sky, two);
        setIslands(sky, one);
        teleport(sky, one);
        assertHolding(Material.STONE);
        relog();
        assertHolding(Material.STONE);
    }

    @Test
    void testGetsRemainingIslandsItemsWhenCurrentIslandGoesWhileOffline() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        teleport(sky, two);
        listener.onPlayerQuit(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        setIslands(sky, one);
        at(sky, one);
        listener.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));
        assertHolding(Material.STONE);
    }

    @Test
    void testKeepsItemsWhenOnlyIslandIsReplaced() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        teleport(sky, two);
        Island reset = island(sky, "reset");
        setIslands(sky, reset);
        teleport(sky, reset);
        assertHolding(Material.DIRT);
        relog();
        assertHolding(Material.DIRT);
    }

    @Test
    void testDoesNotReplaceItemsAlreadySavedForWorld() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        // As left behind by versions that loaded an empty inventory and carried on
        store.getStorageObject(uuid).setInventory("sky", List.of(new ItemStack(Material.GOLD_INGOT)));
        setIslands(sky, one);
        teleport(sky, one);
        assertHolding(Material.GOLD_INGOT);
        assertTrue(store.getStorageObject(uuid).isInventory("sky/one"));
    }

    @Test
    void testResetClearsRemainingIslandsItems() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        setIslands(sky, one);
        // Something is reset from another world, first for the island that has gone
        store.clearStoredInventoryForWorld(player, sky, two);
        teleport(sky, one);
        assertHolding(Material.STONE);
        teleport(lobby, null);
        store.clearStoredInventoryForWorld(player, sky, one);
        teleport(sky, one);
        assertHoldingNothing();
    }

    @Test
    void testResetBeforeReturningToOnlyIsland() {
        Island one = island(sky, "one");
        stoneAndDirt(one, island(sky, "two"));
        setIslands(sky, one);
        store.clearStoredInventoryForWorld(player, sky, one);
        teleport(sky, one);
        assertHoldingNothing();
    }

    @Test
    void testKeepsMoneyWhenBackToOneIsland() {
        settings.setIslandsMoney(true);
        Island one = island(sky, "one");
        stoneAndDirt(one, island(sky, "two"));
        store.getStorageObject(uuid).setMoney("sky/one", 250D);
        setIslands(sky, one);
        // The balance is available before the player goes back, and after
        assertEquals(250D, store.getStorageObject(uuid).getMoney(store.getMoneyKey(player, sky)));
        teleport(sky, one);
        assertEquals("sky", store.getMoneyKey(player, sky));
        assertEquals(250D, store.getStorageObject(uuid).getMoney("sky"));
    }

    // --- Moving between worlds ---

    @Test
    void testTeleportToIslandInOtherGameModeKeepsKeysApart() {
        Island skyOne = island(sky, "one");
        Island skyTwo = island(sky, "two");
        Island acidOne = island(acid, "acid-one");
        setIslands(acid, acidOne);
        stoneAndDirt(skyOne, skyTwo);
        teleport(sky, skyOne);
        teleport(acid, acidOne);
        assertHoldingNothing();
        hold(Material.SAND);
        teleport(sky, skyOne);
        assertHolding(Material.STONE);
        teleport(acid, acidOne);
        assertHolding(Material.SAND);
        assertFalse(store.getStorageObject(uuid).isInventory("sky/acid-one"));
        assertFalse(store.getStorageObject(uuid).isInventory("acid/one"));
    }

    @Test
    void testArrivingAwayFromIslandsDoesNotBringOtherWorldsItems() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        // The spawn is not on one of the player's islands
        teleport(sky, null);
        assertHolding(Material.STONE);
        teleport(sky, one);
        assertHolding(Material.STONE);
        teleport(sky, two);
        assertHolding(Material.DIRT);
        teleport(lobby, null);
        assertHolding(Material.PAPER);
    }

    @Test
    void testLoggingInAwayFromIslandsKeepsIslandsItems() {
        Island one = island(sky, "one");
        Island two = island(sky, "two");
        stoneAndDirt(one, two);
        teleport(sky, two);
        teleport(sky, null);
        assertHolding(Material.DIRT);
        relog();
        teleport(sky, one);
        assertHolding(Material.STONE);
        teleport(sky, two);
        assertHolding(Material.DIRT);
    }

    // --- Going from one island to two ---

    @Test
    void testReturningToOnlyIslandAfterJoiningAnother() {
        Island own = island(sky, "own");
        Island team = island(sky, "team");
        setIslands(sky, own);
        teleport(sky, own);
        hold(Material.STONE);
        teleport(sky, null);
        // Added to another island, but goes home first
        setIslands(sky, own, team);
        teleport(sky, own);
        assertHolding(Material.STONE);
        teleport(sky, team);
        assertHoldingNothing();
        teleport(sky, own);
        assertHolding(Material.STONE);
    }
}
