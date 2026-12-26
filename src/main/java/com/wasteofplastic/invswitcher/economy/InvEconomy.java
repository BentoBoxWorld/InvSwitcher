package com.wasteofplastic.invswitcher.economy;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

import com.wasteofplastic.invswitcher.InvSwitcher;
import com.wasteofplastic.invswitcher.Settings;
import com.wasteofplastic.invswitcher.Store;
import com.wasteofplastic.invswitcher.dataobjects.InventoryStorage;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;

/**
 * Vault {@link Economy} implementation that gives every InvSwitcher-managed world its own
 * balance. InvSwitcher registers this provider at the highest priority so it intercepts every
 * economy call server-wide and routes it to the correct world's balance &mdash; even when the
 * target player is offline or in a different world.
 * <p>
 * Worlds that InvSwitcher does not manage are passed through to the economy provider that was
 * registered before InvSwitcher (the {@code delegate}, e.g. EssentialsX), so the rest of the
 * server's economy is unaffected.
 *
 * @author tastybento
 */
// The name-based account methods below implement Vault's deprecated Economy interface methods and
// must call Bukkit.getOfflinePlayer(String); both are out of our control, so suppress the warnings.
@SuppressWarnings({ "deprecation", "removal" })
public class InvEconomy implements Economy {

    private static final String NEGATIVE_DEPOSIT = "Cannot deposit a negative amount";
    private static final String NEGATIVE_WITHDRAW = "Cannot withdraw a negative amount";
    private static final String NEGATIVE_SET = "Cannot set a negative balance";
    private static final String NOT_READY = "Economy is not ready";
    private static final String INSUFFICIENT_FUNDS = "Insufficient funds";
    // Debug message fragments, factored out to avoid duplicated string literals.
    private static final String DBG_KEY = " key=";
    private static final String DBG_AMOUNT = " amount=";
    private static final String ROUTE_SELF = " -> self";
    private static final String ROUTE_DELEGATE = " -> DELEGATE";
    private static final String ROUTE_DEFAULT = " -> default";

    private final InvSwitcher addon;
    /** The economy to fall back to for unmanaged worlds (e.g. EssentialsX). Resolved lazily on
     *  first use, because we register before other economy plugins finish registering. */
    private Economy delegate;
    private boolean delegateResolved;

    /**
     * @param addon - the InvSwitcher addon
     */
    public InvEconomy(InvSwitcher addon) {
        this.addon = addon;
    }

    /**
     * Package-private constructor that sets the delegate explicitly instead of resolving it
     * lazily from the services manager. Used by tests.
     * @param addon - the InvSwitcher addon
     * @param delegate - the delegate economy (may be null)
     */
    InvEconomy(InvSwitcher addon, Economy delegate) {
        this.addon = addon;
        this.delegate = delegate;
        this.delegateResolved = true;
    }

    private Settings settings() {
        return addon.getSettings();
    }

    /**
     * The store, fetched lazily. It is null until allLoaded, and stays null if the addon did not
     * hook into any worlds, so callers must check.
     */
    private Store store() {
        return addon.getStore();
    }

    /**
     * The player's current money key, or null if the world is unmanaged or the store is not yet
     * ready (very early in startup). A null result routes the call to the delegate.
     */
    private String currentKey(OfflinePlayer player) {
        Store s = store();
        return s == null ? null : s.getCurrentMoneyKey(player);
    }

    /**
     * The player's money key for a named world, or null if unmanaged / store not ready.
     */
    private String worldKey(OfflinePlayer player, String worldName) {
        Store s = store();
        return s == null ? null : s.getMoneyKey(player, Bukkit.getWorld(worldName));
    }

    /**
     * Resolve - once, lazily - the highest-priority economy that is not us, to delegate
     * unmanaged-world transactions to. Done lazily because when we register (during onEnable)
     * other economy plugins such as EssentialsX may not have registered their provider yet.
     * @return the delegate economy, or null if none exists
     */
    private Economy delegate() {
        if (!delegateResolved) {
            Economy found = null;
            for (RegisteredServiceProvider<Economy> r : Bukkit.getServicesManager()
                    .getRegistrations(Economy.class)) {
                if (!(r.getProvider() instanceof InvEconomy)) {
                    found = r.getProvider();
                    break;
                }
            }
            delegate = found;
            delegateResolved = true;
            debug(found != null
                    ? "delegating unmanaged-world transactions to " + found.getName()
                    : "no other economy found; InvSwitcher is the only economy.");
        }
        return delegate;
    }

    private void debug(String msg) {
        if (settings().isEconomyDebug()) {
            addon.log("[economy] " + msg);
        }
    }

    /**
     * Debug-only suffix describing where a balance call routed: to the player's own managed balance
     * ({@code managedSuffix}), or - when the world is unmanaged - to the delegate economy or the
     * default key.
     * @param key - the resolved money key, or null if the world is unmanaged
     * @param managedSuffix - suffix to use when the key is non-null (managed)
     * @return the routing suffix for the debug message
     */
    private String routeSuffix(String key, String managedSuffix) {
        if (key != null) {
            return managedSuffix;
        }
        return delegating() ? ROUTE_DELEGATE : ROUTE_DEFAULT;
    }

    private static String who(OfflinePlayer player) {
        String name = player.getName() != null ? player.getName() : player.getUniqueId().toString();
        return name + (player.getPlayer() != null ? " (online)" : " (offline)");
    }

    /**
     * @return true if unmanaged worlds should be delegated to the previous provider
     */
    private boolean delegating() {
        return settings().isDelegateUnmanagedWorlds() && delegate() != null;
    }

    // ------ STATUS / FORMATTING ------

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public String getName() {
        return "InvSwitcher";
    }

    @Override
    public boolean hasBankSupport() {
        return delegate() != null && delegate().hasBankSupport();
    }

    @Override
    public int fractionalDigits() {
        return settings().getFractionalDigits();
    }

    @Override
    public String format(double amount) {
        String name = Math.abs(amount - 1.0D) < 1.0E-9D ? currencyNameSingular() : currencyNamePlural();
        return String.format(Locale.US, "%,." + Math.max(0, fractionalDigits()) + "f %s", amount, name);
    }

    @Override
    public String currencyNamePlural() {
        return settings().getCurrencyNamePlural();
    }

    @Override
    public String currencyNameSingular() {
        return settings().getCurrencyNameSingular();
    }

    // ------ CORE BALANCE LOGIC (operates on a single storage object per call) ------

    /**
     * Ensure the key has a balance, seeding it (via import or starting balance) if absent.
     * Mutates {@code s} in memory only; the caller is responsible for persisting.
     */
    private double ensureBalance(OfflinePlayer player, InventoryStorage s, String key) {
        if (!s.hasMoney(key)) {
            s.setMoney(key, seedBalance(player, s));
        }
        return s.getMoney(key);
    }

    /**
     * Determine the initial balance for a player's first-ever managed-world key: either their
     * existing balance imported once from the previous economy, or the configured starting
     * balance.
     */
    private double seedBalance(OfflinePlayer player, InventoryStorage s) {
        Settings settings = settings();
        if (settings.isImportExistingBalances() && delegate() != null && !s.isImported()) {
            s.setImported(true);
            return delegate().getBalance(player);
        }
        return settings.getStartingBalance();
    }

    private double readSelf(OfflinePlayer player, String key) {
        Store store = store();
        if (store == null) {
            return 0D;
        }
        InventoryStorage s = store.getStorageObject(player.getUniqueId());
        boolean existed = s.hasMoney(key);
        double balance = ensureBalance(player, s, key);
        if (!existed) {
            store.saveStorage(s);
        }
        return balance;
    }

    private static EconomyResponse notReady() {
        return new EconomyResponse(0, 0, ResponseType.FAILURE, NOT_READY);
    }

    private EconomyResponse depositSelf(OfflinePlayer player, String key, double amount) {
        if (amount < 0) {
            return new EconomyResponse(0, readSelf(player, key), ResponseType.FAILURE, NEGATIVE_DEPOSIT);
        }
        Store store = store();
        if (store == null) {
            return notReady();
        }
        InventoryStorage s = store.getStorageObject(player.getUniqueId());
        double newBalance = ensureBalance(player, s, key) + amount;
        s.setMoney(key, newBalance);
        store.saveStorage(s);
        return new EconomyResponse(amount, newBalance, ResponseType.SUCCESS, null);
    }

    private EconomyResponse setSelf(OfflinePlayer player, String key, double amount) {
        if (amount < 0) {
            return new EconomyResponse(0, readSelf(player, key), ResponseType.FAILURE, NEGATIVE_SET);
        }
        Store store = store();
        if (store == null) {
            return notReady();
        }
        InventoryStorage s = store.getStorageObject(player.getUniqueId());
        // Mark imported so a later seed does not re-import on top of an explicitly set balance
        s.setImported(true);
        s.setMoney(key, amount);
        store.saveStorage(s);
        return new EconomyResponse(amount, amount, ResponseType.SUCCESS, null);
    }

    private EconomyResponse withdrawSelf(OfflinePlayer player, String key, double amount) {
        if (amount < 0) {
            return new EconomyResponse(0, readSelf(player, key), ResponseType.FAILURE, NEGATIVE_WITHDRAW);
        }
        Store store = store();
        if (store == null) {
            return notReady();
        }
        InventoryStorage s = store.getStorageObject(player.getUniqueId());
        double balance = ensureBalance(player, s, key);
        if (balance < amount) {
            return new EconomyResponse(0, balance, ResponseType.FAILURE, INSUFFICIENT_FUNDS);
        }
        double newBalance = balance - amount;
        s.setMoney(key, newBalance);
        store.saveStorage(s);
        return new EconomyResponse(amount, newBalance, ResponseType.SUCCESS, null);
    }

    // ------ ACCOUNT METHODS (OfflinePlayer) ------

    @Override
    public boolean hasAccount(OfflinePlayer player) {
        return true;
    }

    @Override
    public boolean hasAccount(OfflinePlayer player, String worldName) {
        return true;
    }

    @Override
    public double getBalance(OfflinePlayer player) {
        String key = currentKey(player);
        debug("getBalance " + who(player) + DBG_KEY + key + routeSuffix(key, ""));
        if (key == null) {
            return delegating() ? delegate().getBalance(player) : readSelf(player, Store.DEFAULT_WORLD_KEY);
        }
        return readSelf(player, key);
    }

    @Override
    public double getBalance(OfflinePlayer player, String worldName) {
        String key = worldKey(player, worldName);
        if (key == null) {
            return delegating() ? delegate().getBalance(player, worldName) : readSelf(player, Store.DEFAULT_WORLD_KEY);
        }
        return readSelf(player, key);
    }

    @Override
    public boolean has(OfflinePlayer player, double amount) {
        return getBalance(player) >= amount;
    }

    @Override
    public boolean has(OfflinePlayer player, String worldName, double amount) {
        return getBalance(player, worldName) >= amount;
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
        String key = currentKey(player);
        debug("withdrawPlayer " + who(player) + DBG_AMOUNT + amount + DBG_KEY + key + routeSuffix(key, ROUTE_SELF));
        if (key == null) {
            return delegating() ? delegate().withdrawPlayer(player, amount)
                    : withdrawSelf(player, Store.DEFAULT_WORLD_KEY, amount);
        }
        return withdrawSelf(player, key, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer player, String worldName, double amount) {
        String key = worldKey(player, worldName);
        debug("withdrawPlayer(world) " + who(player) + " world=" + worldName + DBG_AMOUNT + amount + DBG_KEY + key
                + routeSuffix(key, ROUTE_SELF));
        if (key == null) {
            return delegating() ? delegate().withdrawPlayer(player, worldName, amount)
                    : withdrawSelf(player, Store.DEFAULT_WORLD_KEY, amount);
        }
        return withdrawSelf(player, key, amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
        String key = currentKey(player);
        debug("depositPlayer " + who(player) + DBG_AMOUNT + amount + DBG_KEY + key + routeSuffix(key, ROUTE_SELF));
        if (key == null) {
            return delegating() ? delegate().depositPlayer(player, amount)
                    : depositSelf(player, Store.DEFAULT_WORLD_KEY, amount);
        }
        return depositSelf(player, key, amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer player, String worldName, double amount) {
        String key = worldKey(player, worldName);
        debug("depositPlayer(world) " + who(player) + " world=" + worldName + DBG_AMOUNT + amount + DBG_KEY + key
                + routeSuffix(key, ROUTE_SELF));
        if (key == null) {
            return delegating() ? delegate().depositPlayer(player, worldName, amount)
                    : depositSelf(player, Store.DEFAULT_WORLD_KEY, amount);
        }
        return depositSelf(player, key, amount);
    }

    /**
     * Set a player's balance for their current (online) or last-known (offline) world. Not part
     * of the Vault interface; used by InvSwitcher's own admin commands.
     * @param player - player
     * @param amount - new balance
     * @return the economy response
     */
    public EconomyResponse setBalance(OfflinePlayer player, double amount) {
        String key = currentKey(player);
        if (key == null) {
            if (delegating()) {
                // Vault has no set operation; emulate it against the delegate's balance
                double delta = amount - delegate().getBalance(player);
                return delta >= 0 ? delegate().depositPlayer(player, delta) : delegate().withdrawPlayer(player, -delta);
            }
            key = Store.DEFAULT_WORLD_KEY;
        }
        return setSelf(player, key, amount);
    }

    /**
     * Set a player's balance for a specific world. Not part of the Vault interface; used by
     * InvSwitcher's own admin commands so that, e.g., {@code /bsb eco set} targets the BSkyBlock
     * balance regardless of where the player or admin is standing.
     * @param player - player
     * @param worldName - world to set the balance in
     * @param amount - new balance
     * @return the economy response
     */
    public EconomyResponse setBalance(OfflinePlayer player, String worldName, double amount) {
        String key = worldKey(player, worldName);
        if (key == null) {
            if (delegating()) {
                double delta = amount - delegate().getBalance(player, worldName);
                return delta >= 0 ? delegate().depositPlayer(player, worldName, delta)
                        : delegate().withdrawPlayer(player, worldName, -delta);
            }
            key = Store.DEFAULT_WORLD_KEY;
        }
        return setSelf(player, key, amount);
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player) {
        return true;
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer player, String worldName) {
        return true;
    }

    // ------ DEPRECATED NAME-BASED METHODS (delegate up to OfflinePlayer variants) ------

    @Override
    public boolean hasAccount(String playerName) {
        return hasAccount(Bukkit.getOfflinePlayer(playerName));
    }

    @Override
    public boolean hasAccount(String playerName, String worldName) {
        return hasAccount(Bukkit.getOfflinePlayer(playerName), worldName);
    }

    @Override
    public double getBalance(String playerName) {
        return getBalance(Bukkit.getOfflinePlayer(playerName));
    }

    @Override
    public double getBalance(String playerName, String world) {
        return getBalance(Bukkit.getOfflinePlayer(playerName), world);
    }

    @Override
    public boolean has(String playerName, double amount) {
        return has(Bukkit.getOfflinePlayer(playerName), amount);
    }

    @Override
    public boolean has(String playerName, String worldName, double amount) {
        return has(Bukkit.getOfflinePlayer(playerName), worldName, amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(String playerName, double amount) {
        return withdrawPlayer(Bukkit.getOfflinePlayer(playerName), amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(String playerName, String worldName, double amount) {
        return withdrawPlayer(Bukkit.getOfflinePlayer(playerName), worldName, amount);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, double amount) {
        return depositPlayer(Bukkit.getOfflinePlayer(playerName), amount);
    }

    @Override
    public EconomyResponse depositPlayer(String playerName, String worldName, double amount) {
        return depositPlayer(Bukkit.getOfflinePlayer(playerName), worldName, amount);
    }

    @Override
    public boolean createPlayerAccount(String playerName) {
        return createPlayerAccount(Bukkit.getOfflinePlayer(playerName));
    }

    @Override
    public boolean createPlayerAccount(String playerName, String worldName) {
        return createPlayerAccount(Bukkit.getOfflinePlayer(playerName), worldName);
    }

    // ------ BANK METHODS (passed through to the delegate; not partitioned per world) ------

    private EconomyResponse bankUnsupported() {
        return new EconomyResponse(0, 0, ResponseType.NOT_IMPLEMENTED, "InvSwitcher does not support banks");
    }

    @Override
    public EconomyResponse createBank(String name, OfflinePlayer player) {
        return delegate() != null ? delegate().createBank(name, player) : bankUnsupported();
    }

    @Override
    public EconomyResponse createBank(String name, String player) {
        return delegate() != null ? delegate().createBank(name, player) : bankUnsupported();
    }

    @Override
    public EconomyResponse deleteBank(String name) {
        return delegate() != null ? delegate().deleteBank(name) : bankUnsupported();
    }

    @Override
    public EconomyResponse bankBalance(String name) {
        return delegate() != null ? delegate().bankBalance(name) : bankUnsupported();
    }

    @Override
    public EconomyResponse bankHas(String name, double amount) {
        return delegate() != null ? delegate().bankHas(name, amount) : bankUnsupported();
    }

    @Override
    public EconomyResponse bankWithdraw(String name, double amount) {
        return delegate() != null ? delegate().bankWithdraw(name, amount) : bankUnsupported();
    }

    @Override
    public EconomyResponse bankDeposit(String name, double amount) {
        return delegate() != null ? delegate().bankDeposit(name, amount) : bankUnsupported();
    }

    @Override
    public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
        return delegate() != null ? delegate().isBankOwner(name, player) : bankUnsupported();
    }

    @Override
    public EconomyResponse isBankOwner(String name, String playerName) {
        return delegate() != null ? delegate().isBankOwner(name, playerName) : bankUnsupported();
    }

    @Override
    public EconomyResponse isBankMember(String name, OfflinePlayer player) {
        return delegate() != null ? delegate().isBankMember(name, player) : bankUnsupported();
    }

    @Override
    public EconomyResponse isBankMember(String name, String playerName) {
        return delegate() != null ? delegate().isBankMember(name, playerName) : bankUnsupported();
    }

    @Override
    public List<String> getBanks() {
        return delegate() != null ? delegate().getBanks() : Collections.emptyList();
    }
}
