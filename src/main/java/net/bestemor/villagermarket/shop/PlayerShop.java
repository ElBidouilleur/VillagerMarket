package net.bestemor.villagermarket.shop;

import net.bestemor.core.config.ConfigManager;
import net.bestemor.core.config.CurrencyBuilder;
import net.bestemor.villagermarket.VMPlugin;
import net.bestemor.villagermarket.event.AbandonShopEvent;
import net.bestemor.villagermarket.event.interact.BuyShopItemsEvent;
import net.bestemor.villagermarket.event.interact.SellShopItemsEvent;
import net.bestemor.villagermarket.event.interact.TradeShopItemsEvent;
import net.bestemor.villagermarket.menu.BuyShopMenu;
import net.bestemor.villagermarket.menu.StorageHolder;
import net.bestemor.villagermarket.utils.VMUtils;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public class PlayerShop extends VillagerShop {

    private final StorageHolder storageHolder;
    private final List<String> trustedPlayers;

    protected UUID ownerUUID;
    protected String ownerName;
    private boolean disableNotifications;

    public PlayerShop(VMPlugin plugin, File file) {
        super(plugin, file);
        super.collectedMoney = BigDecimal.valueOf(config.getDouble("collected_money"));

        String uuidString = config.getString("ownerUUID");
        String nameString = config.getString("ownerName");
        this.ownerUUID = uuidString == null || uuidString.equals("admin_shop") || uuidString.equals("null") ? null : UUID.fromString(uuidString);
        this.ownerName = nameString == null || nameString.equals("admin_shop") || nameString.equals("null") ? null : nameString;
        this.disableNotifications = config.getBoolean("disable_notifications");

        if (ownerUUID != null) {
            OfflinePlayer owner = Bukkit.getOfflinePlayer(ownerUUID);
            this.ownerName = owner.getName();
        }

        final List<ItemStack> items = new ArrayList<>();
        List<?> storage = getConfig().getList("storage");
        if (storage != null) {
            items.addAll((List<ItemStack>) storage);
        }
        this.storageHolder = new StorageHolder(plugin, this);
        this.storageHolder.loadItems(items);

        this.menus.put(ShopMenu.BUY_SHOP, new BuyShopMenu(plugin, this));

        this.trustedPlayers = config.getStringList("trusted");
        shopfrontHolder.load();
    }

    public void openStorage(Player player) {
        storageHolder.open(player);
    }

    public StorageHolder getStorageHolder() {
        return storageHolder;
    }

    @Override
    public void buyItem(ShopItem item, int amount, Player player) {
        Economy economy = VMPlugin.getEconomy();

        BigDecimal price = item.getSellPrice(amount, true);
        OfflinePlayer owner = Bukkit.getOfflinePlayer(ownerUUID);
        if (restockFromNearby(item, amount, findNearbyContainers()) > 0) {
            shopfrontHolder.update();
        }
        if (!item.verifyPurchase(player, ItemMode.SELL, amount, owner, storageHolder)) {
            return;
        }

        if (item.isItemTrade()) {
            TradeShopItemsEvent tradeShopItemsEvent = new TradeShopItemsEvent(player, this, item);
            Bukkit.getPluginManager().callEvent(tradeShopItemsEvent);
            if (tradeShopItemsEvent.isCancelled()) {
                return;
            }
            removeItems(player.getInventory(), item.getItemTrade(), item.getItemTradeAmount());
            storageHolder.addItem(item.getItemTrade(), item.getItemTradeAmount());

            if (owner.isOnline() && owner.getPlayer() != null && !disableNotifications) {
                Player ownerOnline = owner.getPlayer();
                ownerOnline.sendMessage(ConfigManager.getCurrencyBuilder("messages.sold_item_as_owner")
                        .replace("%price%", item.getItemTradeAmount() + "x " + " " + item.getItemTradeName())
                        .replace("%player%", player.getName())
                        .replace("%amount%", String.valueOf(amount))
                        .replace("%item%", item.getItemName()).addPrefix().build());
            }
        } else {
            BuyShopItemsEvent buyShopItemsEvent = new BuyShopItemsEvent(player, this, item, amount);
            Bukkit.getPluginManager().callEvent(buyShopItemsEvent);
            if (buyShopItemsEvent.isCancelled()) {
                return;
            }
            BigDecimal tax = BigDecimal.valueOf(ConfigManager.getDouble("tax"));
            BigDecimal taxAmount = tax.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP).multiply(price);

            depositOwner(price.subtract(taxAmount));
            economy.withdrawPlayer(player, price.doubleValue());
            shopStats.addEarned(price.doubleValue());


            if (owner.isOnline() && owner.getPlayer() != null) {
                Player ownerOnline = owner.getPlayer();
                CurrencyBuilder builder = ConfigManager.getCurrencyBuilder("messages.sold_item_as_owner")
                        .replace("%player%", player.getName())
                        .replace("%amount%", String.valueOf(amount))
                        .replace("%item%", item.getItemName()).addPrefix();

                if (price.equals(BigDecimal.ZERO)) {
                    builder.replace("%price%", ConfigManager.getString("quantity.free"));
                } else {
                    builder.replaceCurrency("%price%", price);
                }
                ownerOnline.sendMessage(builder.build());

                if (taxAmount.doubleValue() > 0) {
                    BigDecimal t = new BigDecimal(String.valueOf(taxAmount));
                    ownerOnline.sendMessage(ConfigManager.getCurrencyBuilder("messages.tax").replaceCurrency("%tax%", t).addPrefix().build());
                }
            }

            BigDecimal left = BigDecimal.valueOf(economy.getBalance(player));
            player.sendMessage(ConfigManager.getCurrencyBuilder("messages.money_left").replaceCurrency("%amount%", left).addPrefix().build());
        }

        shopStats.addSold(amount);

        giveShopItem(player, item, amount);
        storageHolder.removeItem(item.getRawItem(), amount);

        CurrencyBuilder message = ConfigManager.getCurrencyBuilder("messages.bought_item_as_customer")
                .replace("%amount%", String.valueOf(amount))
                .replace("%item%", item.getItemName())
                .replace("%shop%", getShopName())
                .addPrefix();

        if (item.isItemTrade()) {
            message.replace("%price%", item.getItemTradeAmount() + "x " + item.getItemTradeName());
        } else {
            message.replaceCurrency("%price%", price);
        }
        player.sendMessage(message.build());

        player.playSound(player.getLocation(), ConfigManager.getSound("sounds.buy_item"), 1, 1);
        VMPlugin.log.add(new Date() + ": " + player.getName() + " bought " + amount + "x " + item.getType() + " from " + ownerName + " (" + price + ")");
    }

    @Override
    public void sellItem(ShopItem item, int amount, Player player) {
        Economy economy = VMPlugin.getEconomy();
        OfflinePlayer owner = Bukkit.getOfflinePlayer(ownerUUID);

        BigDecimal tax = BigDecimal.valueOf(ConfigManager.getDouble("tax"));
        BigDecimal price = item.getBuyPrice(amount, true);
        BigDecimal taxAmount = tax.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP).multiply(price);

        if (!item.verifyPurchase(player, ItemMode.BUY, amount, Bukkit.getOfflinePlayer(ownerUUID), storageHolder)) {
            return;
        }
        SellShopItemsEvent sellShopItemsEvent = new SellShopItemsEvent(player, this, item, amount);
        Bukkit.getPluginManager().callEvent(sellShopItemsEvent);
        if (sellShopItemsEvent.isCancelled()) {
            return;
        }
        removeItems(player.getInventory(), item.getRawItem(), amount);
        economy.depositPlayer(player, price.subtract(taxAmount).doubleValue());

        BigDecimal moneyLeft = BigDecimal.valueOf(economy.getBalance(player));
        storageHolder.addItem(item.getRawItem(), amount);
        shopStats.addBought(amount);
        shopStats.addSpent(price.doubleValue());


        player.playSound(player.getLocation(), ConfigManager.getSound("sounds.sell_item"), 0.5f, 1);
        player.sendMessage(ConfigManager.getCurrencyBuilder("messages.money_currently").replaceCurrency("%amount%", moneyLeft).build());

        if (taxAmount.doubleValue() > 0) {
            player.sendMessage(ConfigManager.getCurrencyBuilder("messages.tax").replaceCurrency("%tax%", taxAmount).addPrefix().build());
        }

        economy.withdrawPlayer(owner, price.doubleValue());
        if (owner.isOnline() && owner.getPlayer() != null && !disableNotifications) {
            Player ownerOnline = owner.getPlayer();
            CurrencyBuilder builder = ConfigManager.getCurrencyBuilder("messages.bought_item_as_owner")
                    .replace("%player%", player.getName())
                    .replace("%amount%", String.valueOf(amount))
                    .replace("%item%", item.getType().name().replaceAll("_", " ").toLowerCase()).addPrefix();

            if (price.equals(BigDecimal.ZERO)) {
                builder.replace("%price%", ConfigManager.getString("quantity.free"));
            } else {
                builder.replaceCurrency("%price%", price);
            }
            ownerOnline.sendMessage(builder.build());
        }

        player.sendMessage(ConfigManager.getCurrencyBuilder("messages.sold_item_as_customer")
                .replace("%amount%", String.valueOf(amount))
                .replaceCurrency("%price%", price)
                .replace("%item%", item.getItemName())
                .replace("%shop%", getShopName()).build());

        VMPlugin.log.add(new Date() + ": " + player.getName() + " sold " + amount + "x " + item.getType() + " to " + ownerName + " (" + price + ")");
    }

    /* ------------------------------------------------------------------
     * Nearby restock
     * Pulls the items this shop sells from containers (chests, barrels...)
     * placed around the shop villager, so an automated factory (e.g. Create)
     * can keep the shop stocked. Configured under "nearby_restock".
     * ------------------------------------------------------------------ */

    @Override
    protected void onCustomerOpen() {
        restockAndRefresh();
    }

    /**
     * Tops up every item this shop sells, up to nearby_restock.target_stock.
     *
     * @return total amount of items moved into the shop storage
     */
    public int restockAllFromNearby() {
        if (!isNearbyRestockEnabled()) {
            return 0;
        }
        List<Inventory> containers = findNearbyContainers();
        if (containers.isEmpty()) {
            return 0;
        }
        int moved = 0;
        for (ShopItem shopItem : new ArrayList<>(shopfrontHolder.getItemList().values())) {
            moved += restockFromNearby(shopItem, 0, containers);
        }
        return moved;
    }

    /**
     * Makes sure the storage holds at least {@code minimum} of the item (and tops it up to
     * nearby_restock.target_stock) by taking items from the given containers.
     *
     * @return amount of items moved into the shop storage
     */
    private int restockFromNearby(ShopItem shopItem, int minimum, List<Inventory> containers) {
        if (!isNearbyRestockEnabled() || shopItem == null || containers.isEmpty()) {
            return 0;
        }
        if (shopItem.getMode() != ItemMode.SELL && shopItem.getMode() != ItemMode.BUY_AND_SELL) {
            return 0;
        }
        ItemStack template = shopItem.getRawItem().clone();
        template.setAmount(1);

        int inStorage = storageHolder.getAmount(template);
        int target = Math.max(minimum, ConfigManager.getInt("nearby_restock.target_stock"));
        int wanted = Math.min(target - inStorage, storageHolder.getAvailableSpace(template));
        if (wanted <= 0) {
            return 0;
        }

        int pulled = 0;
        for (Inventory inventory : containers) {
            ItemStack[] contents = inventory.getContents();
            for (int slot = 0; slot < contents.length && pulled < wanted; slot++) {
                ItemStack stack = contents[slot];
                if (stack == null || !VMUtils.compareItems(stack, template)) {
                    continue;
                }
                int take = Math.min(stack.getAmount(), wanted - pulled);
                if (take >= stack.getAmount()) {
                    inventory.setItem(slot, null);
                } else {
                    stack.setAmount(stack.getAmount() - take);
                    inventory.setItem(slot, stack);
                }
                pulled += take;
            }
            if (pulled >= wanted) {
                break;
            }
        }
        if (pulled <= 0) {
            return 0;
        }

        int added = storageHolder.addItemSpread(template, pulled);
        if (added < pulled) {
            giveBack(containers, template, pulled - added);
        }
        return added;
    }

    /** Puts items that did not fit in the storage back into the containers (or drops them). */
    private void giveBack(List<Inventory> containers, ItemStack template, int amount) {
        int left = amount;
        int max = template.getMaxStackSize();
        for (Inventory inventory : containers) {
            while (left > 0) {
                ItemStack stack = template.clone();
                stack.setAmount(Math.min(max, left));
                Map<Integer, ItemStack> rest = inventory.addItem(stack);
                int notAdded = rest.values().stream().mapToInt(ItemStack::getAmount).sum();
                left -= stack.getAmount() - notAdded;
                if (notAdded > 0) {
                    break;
                }
            }
            if (left <= 0) {
                return;
            }
        }
        Entity entity = VMUtils.getEntity(entityUUID);
        if (left > 0 && entity != null && entity.getWorld() != null) {
            while (left > 0) {
                ItemStack stack = template.clone();
                stack.setAmount(Math.min(max, left));
                entity.getWorld().dropItemNaturally(entity.getLocation(), stack);
                left -= stack.getAmount();
            }
        }
    }

    /** Inventories of the stock containers around the shop entity (see findNearbyContainerBlocks). */
    private List<Inventory> findNearbyContainers() {
        List<Inventory> containerInventories = new ArrayList<>();
        for (Block block : findNearbyContainerBlocks()) {
            if (block.getState() instanceof Container container) {
                containerInventories.add(container.getInventory());
            }
        }
        return containerInventories;
    }

    /**
     * Finds the stock containers within nearby_restock.radius blocks of the shop entity.
     * A stock container is a block whose type is listed in nearby_restock.containers
     * (CHEST, TRAPPED_CHEST, BARREL by default) and that really has an inventory.
     */
    public List<Block> findNearbyContainerBlocks() {
        List<Block> nearbyContainers = new ArrayList<>();
        if (!isNearbyRestockEnabled()) {
            return nearbyContainers;
        }
        Entity entity = VMUtils.getEntity(entityUUID);
        if (entity == null || entity.getWorld() == null) {
            return nearbyContainers;
        }
        int radius = Math.max(0, Math.min(8, ConfigManager.getInt("nearby_restock.radius")));
        Set<String> allowedContainerTypes = getAllowedContainerTypes();

        Block center = entity.getLocation().getBlock();
        Set<Location> alreadyFound = new HashSet<>();
        for (int dy = -radius; dy <= radius; dy++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    Block block = center.getRelative(dx, dy, dz);
                    Container container = asStockContainer(block, allowedContainerTypes);
                    if (container == null) {
                        continue;
                    }
                    // Both halves of a double chest share one inventory: only keep it once.
                    Location containerKey = container.getInventory().getHolder() instanceof DoubleChest doubleChest
                            ? doubleChest.getLocation() : block.getLocation();
                    if (alreadyFound.add(containerKey)) {
                        nearbyContainers.add(block);
                    }
                }
            }
        }
        return nearbyContainers;
    }

    /**
     * Returns the block as a stock container, or null if it is not one.
     * Checks are done from the cheapest to the most expensive.
     */
    private Container asStockContainer(Block block, Set<String> allowedContainerTypes) {
        // Never load a chunk just to look for chests.
        if (!block.getWorld().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)) {
            return null;
        }
        // Only block types listed in the config are stock containers. This skips furnaces,
        // hoppers, shulker boxes... and avoids calling getState() (much slower) on every block.
        if (!allowedContainerTypes.contains(block.getType().name())) {
            return null;
        }
        // A type written in the config may not have an inventory (typo, "STONE", or a modded
        // block the server does not expose as a container): only real containers are kept.
        if (!(block.getState() instanceof Container container)) {
            return null;
        }
        return container;
    }

    /**
     * Block types (Material names) allowed as stock containers, from nearby_restock.containers.
     * Names are upper-cased with Locale.ROOT so the result does not depend on the server language:
     * with a Turkish system locale, "dispenser".toUpperCase() gives "DİSPENSER" (dotted İ), which
     * would never match the DISPENSER material.
     */
    private Set<String> getAllowedContainerTypes() {
        Set<String> allowedContainerTypes = new HashSet<>();
        List<String> configuredTypes = ConfigManager.getStringList("nearby_restock.containers");
        if (configuredTypes != null) {
            for (String type : configuredTypes) {
                allowedContainerTypes.add(type.trim().toUpperCase(Locale.ROOT));
            }
        }
        return allowedContainerTypes;
    }

    /** Restocks from the nearby containers and refreshes the shopfront if anything moved. */
    public void restockAndRefresh() {
        if (restockAllFromNearby() > 0) {
            shopfrontHolder.update();
        }
    }

    private boolean isNearbyRestockEnabled() {
        return ownerUUID != null && ConfigManager.getBoolean("nearby_restock.enabled");
    }

    @Override
    public String getModeCycle(String mode, boolean isItemTrade) {
        return ConfigManager.getString("menus.edit_item.mode_cycle.player_shop." + (!isItemTrade ? mode : "item_trade"));
    }

    /**
     * Collects money
     */
    public void collectMoney(Player player) {
        Economy economy = VMPlugin.getEconomy();
        economy.depositPlayer(player, collectedMoney.doubleValue());
        player.sendMessage(ConfigManager.getCurrencyBuilder("messages.collected_money").replaceCurrency("%amount%", collectedMoney).addPrefix().build());
        player.playSound(player.getLocation(), ConfigManager.getSound("sounds.collect_money"), 1, 1);
        super.collectedMoney = BigDecimal.valueOf(0);
        super.updateMenu(ShopMenu.EDIT_SHOP);
    }

    /**
     * Deposits money to the Shop/Owner
     */
    public void depositOwner(BigDecimal amount) {
        if (ConfigManager.getBoolean("require_collect")) {
            super.collectedMoney = collectedMoney.add(amount);
            super.updateMenu(ShopMenu.EDIT_SHOP);

        } else if (ConfigManager.getBoolean("distribute_income")) {

            List<OfflinePlayer> trusted = trustedPlayers.stream()
                    .map(UUID::fromString)
                    .map(Bukkit::getOfflinePlayer)
                    .collect(Collectors.toList());

            trusted.add(Bukkit.getOfflinePlayer(ownerUUID));
            BigDecimal split = amount.divide(BigDecimal.valueOf(trusted.size()), 2, RoundingMode.HALF_UP);
            for (OfflinePlayer p : trusted) {
                Economy economy = VMPlugin.getEconomy();
                economy.depositPlayer(p, split.doubleValue());
            }

        } else {
            Economy economy = VMPlugin.getEconomy();
            economy.depositPlayer(Bukkit.getOfflinePlayer(ownerUUID), amount.doubleValue());
        }
    }

    @Override
    public int getAvailable(ShopItem shopItem) {
        Economy economy = VMPlugin.getEconomy();
        OfflinePlayer owner = ownerUUID == null ? null : Bukkit.getOfflinePlayer(ownerUUID);

        ItemStack i = shopItem.isItemTrade() ? shopItem.getItemTrade() : shopItem.getRawItem();
        int available = storageHolder.getAvailableSpace(i);

        if (shopItem.getLimit() != 0) {
            int inStorage = storageHolder.getAmount(i);
            available = Math.min(shopItem.getLimit() - inStorage, available);
        }

        if (owner != null && !shopItem.isItemTrade()) {
            available = Math.max(0, Math.min(available, (int) Math.floor(economy.getBalance(owner) / shopItem.getBuyPrice().doubleValue()) * shopItem.getAmount()));
        }

        if (shopItem.isItemTrade()) {
            int inStorage = storageHolder.getAmount(shopItem.getRawItem());
            available = available < shopItem.getItemTradeAmount() ? 0 : available;
            available = Math.min(inStorage, available);
        } else {
            available = available < shopItem.getAmount() ? 0 : available;
        }
        return available;
    }

    public void abandon() {
        Bukkit.getPluginManager().callEvent(new AbandonShopEvent(this));

        closeAllMenus();

        OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(ownerUUID);
        Economy economy = VMPlugin.getEconomy();

        if (cost != -1) {
            economy.depositPlayer(offlinePlayer, ((double) getCost() * (ConfigManager.getDouble("refund_percent") / 100)) * timesRented);
        }
        economy.depositPlayer(offlinePlayer, collectedMoney.doubleValue());

        List<ItemStack> storage = storageHolder.getItems();
        if (!storage.isEmpty()) {
            if (plugin.getShopManager().getExpiredStorages().containsKey(ownerUUID)) {
                plugin.getShopManager().getExpiredStorages().get(ownerUUID).addAll(storage);
            } else {
                plugin.getShopManager().getExpiredStorages().put(ownerUUID, storage);
            }
        }

        plugin.getShopManager().resetShopEntity(entityUUID);

        if (offlinePlayer.isOnline()) {
            Player player = (Player) offlinePlayer;
            player.playSound(player.getLocation(), ConfigManager.getSound("sounds.expired"), 1, 1);
            player.sendMessage(ConfigManager.getMessage("messages.expired"));
        }

        VMPlugin.log.add(new Date() + ": " + offlinePlayer.getName() + " abandoned shop: " + entityUUID.toString());

        storageHolder.clear();
        trustedPlayers.clear();
        shopfrontHolder.closeAll();
        shopfrontHolder.clear();
        super.collectedMoney = BigDecimal.ZERO;
        this.ownerUUID = null;
        this.ownerName = null;
        super.shopStats = new ShopStats(config);
        super.timesRented = 0;
        super.updateMenu(ShopMenu.EDIT_SHOP);
    }

    /**
     * Increase rent time
     */
    public void increaseTime() {
        super.expireDate = expireDate.plusSeconds(seconds);
        this.timesRented++;
    }

    public boolean hasOwner() {
        return ownerUUID != null;
    }

    public String getOwnerName() {
        return ownerName;
    }

    public UUID getOwnerUUID() {
        return ownerUUID;
    }

    /**
     * Returns true if rent has expired, false if not
     */
    public boolean hasExpired() {
        return seconds != 0 && expireDate != null && expireDate.isBefore(Instant.now());
    }

    @Override
    public void closeAllMenus() {
        storageHolder.closeAll();
        super.closeAllMenus();
    }

    @Override
    public void save() {
        config.set("storage", storageHolder.getItems());
        config.set("trusted", trustedPlayers);
        config.set("disable_notifications", disableNotifications);

        config.set("ownerUUID", ownerUUID == null ? null : ownerUUID.toString());
        config.set("ownerName", ownerName);

        super.save();
    }

    /**
     * Sets owner and changes name
     */
    public void setOwner(Player player) {
        this.expireDate = (seconds == 0 ? null : Instant.now().plusSeconds(seconds));

        this.ownerName = player.getName();
        setShopName(ConfigManager.getString("villager.name_taken").replace("%player%", player.getName()));
        this.ownerUUID = player.getUniqueId();

        super.timesRented = 1;
    }

    /**
     * Adds trusted to the trusted list
     */
    public void addTrusted(Player player) {
        trustedPlayers.add(player.getUniqueId().toString());
    }

    /**
     * Removes trusted from the trusted list
     */
    public void removeTrusted(Player player) {
        trustedPlayers.remove(player.getUniqueId().toString());
    }

    /**
     * Returns true if player is trusted, false if not
     */
    public boolean isTrusted(Player player) {
        return trustedPlayers.contains(player.getUniqueId().toString());
    }

    public boolean isDisableNotifications() {
        return disableNotifications;
    }

    public void setDisableNotifications(boolean disableNotifications) {
        this.disableNotifications = disableNotifications;
    }
}
