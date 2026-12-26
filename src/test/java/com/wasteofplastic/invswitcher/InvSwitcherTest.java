package com.wasteofplastic.invswitcher;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.Comparator;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.wasteofplastic.invswitcher.listeners.PlayerListener;

import world.bentobox.bentobox.BentoBox;
import world.bentobox.bentobox.hooks.VaultHook;
import world.bentobox.bentobox.Settings;
import world.bentobox.bentobox.api.addons.Addon.State;
import world.bentobox.bentobox.api.addons.AddonDescription;
import world.bentobox.bentobox.database.DatabaseSetup.DatabaseType;
import world.bentobox.bentobox.managers.AddonsManager;
import org.mockbukkit.mockbukkit.MockBukkit;

/**
 * @author tastybento
 *
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InvSwitcherTest {

    private static File jFile;
    @Mock
    private BentoBox plugin;
    @Mock
    private AddonsManager am;

    @Mock
    private Settings pluginSettings;

    private InvSwitcher addon;

    @Mock
    private Logger logger;
    @Mock
    private World world;

    private MockedStatic<BentoBox> mockedBentoBox;

    @BeforeAll
    static void beforeClass() throws IOException {
        // Make the addon jar
        jFile = new File("addon.jar");
        // Copy over config file from src folder
        Path fromPath = Paths.get("src/main/resources/config.yml");
        Path path = Paths.get("config.yml");
        Files.copy(fromPath, path);
        try (JarOutputStream tempJarOutputStream = new JarOutputStream(new FileOutputStream(jFile))) {
            //Added the new files to the jar.
            try (FileInputStream fis = new FileInputStream(path.toFile())) {
                byte[] buffer = new byte[1024];
                int bytesRead;
                JarEntry entry = new JarEntry(path.toString());
                tempJarOutputStream.putNextEntry(entry);
                while((bytesRead = fis.read(buffer)) != -1) {
                    tempJarOutputStream.write(buffer, 0, bytesRead);
                }
            }
        }
    }

    @BeforeEach
    void setUp() {
        MockBukkit.mock();

        // Set up plugin
        mockedBentoBox = Mockito.mockStatic(BentoBox.class);
        mockedBentoBox.when(BentoBox::getInstance).thenReturn(plugin);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());

        // The database type has to be created one line before the thenReturn() to work!
        DatabaseType value = DatabaseType.JSON;
        when(plugin.getSettings()).thenReturn(pluginSettings);
        when(pluginSettings.getDatabaseType()).thenReturn(value);

        // Addon
        addon = new InvSwitcher();
        File dataFolder = new File("addons/Level");
        addon.setDataFolder(dataFolder);
        addon.setFile(jFile);
        AddonDescription desc = new AddonDescription.Builder("bentobox", "InvSwitcher", "1.3").description("test").authors("tastybento").build();
        addon.setDescription(desc);
        // Addons manager
        when(plugin.getAddonsManager()).thenReturn(am);

        // World
        when(world.getName()).thenReturn("bskyblock-world");
    }

    /**
     * @throws java.lang.Exception
     */
    @AfterEach
    void tearDown() throws Exception {
        if (mockedBentoBox != null) {
            mockedBentoBox.close();
        }
        MockBukkit.unmock();
        deleteAll(new File("database"));
    }

    @AfterAll
    static void cleanUp() throws Exception {
        deleteAll(new File("database"));
        new File("addon.jar").delete();
        new File("config.yml").delete();
        deleteAll(new File("addons"));
    }

    private static void deleteAll(File file) throws IOException {
        if (file.exists()) {
            Files.walk(file.toPath())
            .sorted(Comparator.reverseOrder())
            .map(Path::toFile)
            .forEach(File::delete);
        }
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#onEnable()}.
     */
    @Test
    void testOnEnable() {
        addon.onLoad();
        addon.setState(State.ENABLED);
        addon.onEnable();
        verify(plugin, never()).logError(anyString());
        assertEquals(State.ENABLED, addon.getState());
        // Money is off by default, so no economy is registered
        assertNull(addon.getEconomy());
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#onDisable()}.
     */
    @Test
    void testOnDisable() {
        // Mock the static method
        try (MockedStatic<Bukkit> mockedBukkit = mockStatic(Bukkit.class, Mockito.RETURNS_MOCKS)) {
            when(Bukkit.getWorld(anyString())).thenReturn(world);
            // Run code to test
            addon.onLoad();
            addon.getSettings().setWorlds(Set.of("bskyblock-world"));
            addon.allLoaded();
            addon.onDisable();
            // Verify that the static method was never called
            mockedBukkit.verify(() -> Bukkit.getOnlinePlayers());
        }
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#onLoad()}.
     */
    @Test
    void testOnLoad() {
        addon.onLoad();
        File file = new File("config.yml");
        assertTrue(file.exists());
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#allLoaded()}.
     */
    @Test
    void testAllLoaded() {
        // Mock the static method
        try (MockedStatic<Bukkit> mockedBukkit = mockStatic(Bukkit.class, Mockito.RETURNS_MOCKS)) {
            when(Bukkit.getWorld(anyString())).thenReturn(world);
            // Run code to test
            addon.onLoad();
            addon.getSettings().setWorlds(Set.of("bskyblock-world"));
            addon.allLoaded();
            verify(plugin).log("[InvSwitcher] Hooking into the following worlds:");
            verify(plugin, times(3)).log("[InvSwitcher] bskyblock-world");
            verify(am).registerListener(eq(addon), any(PlayerListener.class));
        }

    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#allLoaded()}.
     */
    @Test
    void testAllLoadedNoWorlds() {
        addon.onLoad();
        addon.getSettings().setWorlds(Collections.emptySet());
        addon.allLoaded();
        verify(plugin).logWarning("[InvSwitcher] Did not hook into any worlds - disabling addon!");
        assertEquals(State.DISABLED, addon.getState());
        verify(plugin, never()).log("Hooking into the following worlds:");
    }

    /**
     * If no worlds are hooked there is no store, so the economy must not stay registered.
     */
    @Test
    void testAllLoadedNoWorldsUnregistersEconomy() {
        when(pluginSettings.getDatabaseType()).thenReturn(DatabaseType.JSON);
        VaultHook hook = mock(VaultHook.class);
        when(plugin.getVault()).thenReturn(java.util.Optional.of(hook));
        MockBukkit.createMockPlugin("Vault");
        addon = Mockito.spy(addon);
        addon.onLoad();
        // Use separate settings because the loaded ones are saved to disk in the background and
        // would leak into other tests
        com.wasteofplastic.invswitcher.Settings moneySettings = new com.wasteofplastic.invswitcher.Settings();
        moneySettings.setMoney(true);
        moneySettings.setWorlds(Collections.emptySet());
        when(addon.getSettings()).thenReturn(moneySettings);
        addon.onEnable();
        assertNotNull(addon.getEconomy());
        assertTrue(Bukkit.getServicesManager().isProvidedFor(net.milkbowl.vault.economy.Economy.class));

        addon.allLoaded();

        assertNull(addon.getEconomy());
        assertFalse(Bukkit.getServicesManager().isProvidedFor(net.milkbowl.vault.economy.Economy.class));
        verify(hook, times(2)).hook();
    }

    private world.bentobox.bentobox.api.addons.GameModeAddon requestingGameMode(World gmWorld) {
        world.bentobox.bentobox.api.addons.GameModeAddon gm = mock(world.bentobox.bentobox.api.addons.GameModeAddon.class);
        when(gm.getDescription()).thenReturn(new AddonDescription.Builder("bentobox", "Boxed", "1").build());
        when(gm.getOverWorld()).thenReturn(gmWorld);
        addon.requester = (g, n) -> g == gm && n.equals("InvSwitcher")
                ? java.util.Map.of("options.islands.advancements", true, "options.money", true, "worlds", "x")
                : java.util.Map.of();
        when(am.getGameModeAddons()).thenReturn(java.util.List.of(gm));
        return gm;
    }

    /**
     * A game mode's request applies in its own worlds only, and hooks the addon into them.
     */
    @Test
    void testGameModeRequest() {
        try (MockedStatic<Bukkit> mockedBukkit = mockStatic(Bukkit.class, Mockito.RETURNS_MOCKS)) {
            when(Bukkit.getWorld(anyString())).thenReturn(null);
            World gmWorld = mock(World.class);
            when(gmWorld.getName()).thenReturn("boxed_world");
            requestingGameMode(gmWorld);
            addon.onLoad();
            addon.getSettings().setWorlds(Collections.emptySet());
            addon.allLoaded();
            // Hooked in without being in the worlds list
            assertTrue(addon.getWorlds().contains(gmWorld));
            // The option is on in the game mode's world and still off everywhere else
            assertTrue(addon.getSettings(gmWorld).isIslandsAdvancements());
            org.junit.jupiter.api.Assertions.assertFalse(addon.getSettings().isIslandsAdvancements());
            org.junit.jupiter.api.Assertions.assertFalse(addon.getSettings(world).isIslandsAdvancements());
            // Money and the worlds list cannot be asked for
            org.junit.jupiter.api.Assertions.assertFalse(addon.getSettings(gmWorld).isMoney());
            verify(plugin).log("[InvSwitcher] Boxed asked for these options in its worlds: options.islands.advancements: true");
            verify(plugin, times(2)).logWarning(org.mockito.ArgumentMatchers.contains("asked for something that cannot be done"));
        }
    }

    /**
     * The admin can ignore requests from a game mode, or from all of them.
     */
    @Test
    void testGameModeRequestIgnored() {
        World gmWorld = mock(World.class);
        requestingGameMode(gmWorld);
        addon.onLoad();
        addon.getSettings().setWorlds(Collections.emptySet());
        addon.getSettings().setIgnoreRequests(Set.of("boxed"));
        addon.allLoaded();
        org.junit.jupiter.api.Assertions.assertFalse(addon.getSettings(gmWorld).isIslandsAdvancements());
        assertEquals(State.DISABLED, addon.getState());

        addon.getSettings().setIgnoreRequests(Collections.emptySet());
        addon.getSettings().setAllowRequests(false);
        addon.loadRequests();
        org.junit.jupiter.api.Assertions.assertFalse(addon.getSettings(gmWorld).isIslandsAdvancements());
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#getStore()}.
     */
    @Test
    void testGetStore() {
        assertNull(addon.getStore());
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#getSettings()}.
     */
    @Test
    void testGetSettings() {
        assertNull(addon.getSettings());
    }

    /**
     * Test method for {@link com.wasteofplastic.invswitcher.InvSwitcher#getWorlds()}.
     */
    @Test
    void testGetWorlds() {
        assertTrue(addon.getWorlds().isEmpty());
    }

}
