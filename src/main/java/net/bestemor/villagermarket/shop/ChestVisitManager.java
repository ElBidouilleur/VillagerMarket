package net.bestemor.villagermarket.shop;

import net.bestemor.core.config.ConfigManager;
import net.bestemor.villagermarket.VMPlugin;
import net.bestemor.villagermarket.utils.VMUtils;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Lidded;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Makes player shop villagers walk to their stock containers from time to time,
 * open them, restock, and walk back to their spot, as if they were tidying up.
 * Configured under "nearby_restock.chest_visits".
 * <p>
 * Shop villagers have no AI, so the walk is done by moving the entity a little
 * every tick (the client animates the legs from the movement).
 */
public class ChestVisitManager {

    /** How often (ticks) the manager checks if a villager should start a visit. */
    private static final long CHECK_PERIOD_TICKS = 20L;
    /** A visit only happens when a player is close enough to see it (blocks). */
    private static final double VIEW_DISTANCE = 32;
    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};

    private final VMPlugin plugin;
    private final Map<UUID, ChestVisit> visitsByEntity = new HashMap<>();
    private BukkitTask checkTask;

    public ChestVisitManager(VMPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        checkTask = Bukkit.getScheduler().runTaskTimer(plugin, this::startRandomVisits, 100L, CHECK_PERIOD_TICKS);
    }

    /** Stops every visit right away and puts the villagers back on their spot. */
    public void stop() {
        if (checkTask != null) {
            checkTask.cancel();
            checkTask = null;
        }
        for (ChestVisit visit : new ArrayList<>(visitsByEntity.values())) {
            visit.finishNow();
        }
        visitsByEntity.clear();
    }

    private boolean isEnabled() {
        return ConfigManager.getBoolean("nearby_restock.enabled")
                && ConfigManager.getBoolean("nearby_restock.chest_visits.enabled");
    }

    private void startRandomVisits() {
        if (!isEnabled()) {
            return;
        }
        // Each villager starts a visit on average once every "average_interval" seconds.
        double averageInterval = Math.max(10, ConfigManager.getInt("nearby_restock.chest_visits.average_interval"));
        double chancePerCheck = (CHECK_PERIOD_TICKS / 20.0) / averageInterval;

        for (VillagerShop shop : new ArrayList<>(plugin.getShopManager().getShops())) {
            if (!(shop instanceof PlayerShop playerShop) || !playerShop.hasOwner()) {
                continue;
            }
            UUID entityUUID = shop.getEntityUUID();
            if (visitsByEntity.containsKey(entityUUID) || ThreadLocalRandom.current().nextDouble() >= chancePerCheck) {
                continue;
            }
            Entity entity = VMUtils.getEntity(entityUUID);
            if (!(entity instanceof LivingEntity villager) || !villager.isValid()) {
                continue;
            }
            // Citizens NPCs and villagers with AI move on their own: leave them alone.
            if (villager.hasMetadata("NPC") || villager.hasAI() || villager.isInsideVehicle()) {
                continue;
            }
            if (!isPlayerNearby(villager)) {
                continue;
            }
            ChestVisit visit = planVisit(playerShop, villager);
            if (visit != null) {
                visitsByEntity.put(entityUUID, visit);
                visit.begin();
            }
        }
    }

    private boolean isPlayerNearby(Entity entity) {
        for (Player player : entity.getWorld().getPlayers()) {
            if (player.getLocation().distanceSquared(entity.getLocation()) <= VIEW_DISTANCE * VIEW_DISTANCE) {
                return true;
            }
        }
        return false;
    }

    /**
     * Picks a random stock container and a free spot next to it, on the villager's floor,
     * reachable in a straight line. Returns null if there is no such spot.
     */
    private ChestVisit planVisit(PlayerShop shop, LivingEntity villager) {
        List<Block> containers = shop.findNearbyContainerBlocks();
        if (containers.isEmpty()) {
            return null;
        }
        Block container = containers.get(ThreadLocalRandom.current().nextInt(containers.size()));
        Location home = villager.getLocation().clone();
        int floorY = home.getBlockY();

        Location bestSpot = null;
        for (BlockFace side : SIDES) {
            Block next = container.getRelative(side);
            Block spot = next.getWorld().getBlockAt(next.getX(), floorY, next.getZ());
            if (!canStandIn(spot)) {
                continue;
            }
            Location spotCenter = spot.getLocation().add(0.5, 0, 0.5);
            if (!isPathClear(home, spotCenter)) {
                continue;
            }
            if (bestSpot == null || home.distanceSquared(spotCenter) < home.distanceSquared(bestSpot)) {
                bestSpot = spotCenter;
            }
        }
        return bestSpot == null ? null : new ChestVisit(shop, villager, container, home, bestSpot);
    }

    /** True if an entity can stand in this block: free space for feet and head, solid floor. */
    private static boolean canStandIn(Block block) {
        return block.isPassable() && !block.isLiquid()
                && block.getRelative(BlockFace.UP).isPassable()
                && block.getRelative(BlockFace.DOWN).getType().isSolid();
    }

    /** Checks every quarter of a block along the straight line between the two points. */
    private static boolean isPathClear(Location from, Location to) {
        Vector step = to.toVector().subtract(from.toVector()).setY(0);
        double length = step.length();
        if (length < 0.01) {
            return true;
        }
        step.normalize().multiply(0.25);
        Location point = from.clone();
        for (double walked = 0; walked < length; walked += 0.25) {
            point.add(step);
            Block block = point.getBlock();
            if (block.getY() != from.getBlockY() || !canStandIn(block)) {
                return false;
            }
        }
        return true;
    }

    /** One villager walking to a container and back. */
    private class ChestVisit {

        private final PlayerShop shop;
        private final LivingEntity villager;
        private final Block container;
        private final Location home;
        private final Location spot;
        private final double speed;
        private final int pauseTicks;

        private BukkitTask walkTask;
        private boolean goingBack = false;
        private int pauseLeft = -1;
        private boolean lidOpen = false;
        private Location lastPosition;

        ChestVisit(PlayerShop shop, LivingEntity villager, Block container, Location home, Location spot) {
            this.shop = shop;
            this.villager = villager;
            this.container = container;
            this.home = home;
            this.spot = spot;
            this.speed = Math.max(0.03, Math.min(0.3, ConfigManager.getDouble("nearby_restock.chest_visits.speed")));
            this.pauseTicks = Math.max(10, ConfigManager.getInt("nearby_restock.chest_visits.pause"));
        }

        void begin() {
            lastPosition = villager.getLocation();
            walkTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        }

        private void tick() {
            if (!villager.isValid()) {
                // Chunk unloaded or villager removed: nothing more we can do.
                end();
                return;
            }
            if (villager.getLocation().distanceSquared(lastPosition) > 1) {
                // Someone else moved the villager (e.g. /vm move): keep its new place.
                end();
                return;
            }
            if (pauseLeft > 0) {
                pauseLeft--;
                if (pauseLeft == 0) {
                    closeLid();
                    goingBack = true;
                }
                return;
            }
            Location target = goingBack ? home : spot;
            if (moveTowards(target)) {
                if (goingBack) {
                    villager.teleport(home);
                    end();
                } else {
                    arriveAtContainer();
                }
            }
        }

        /** Moves one step towards the target. Returns true once the target is reached. */
        private boolean moveTowards(Location target) {
            Location current = villager.getLocation();
            Vector toTarget = target.toVector().subtract(current.toVector()).setY(0);
            double distance = toTarget.length();
            if (distance <= speed) {
                Location arrived = target.clone();
                arrived.setDirection(toTarget.lengthSquared() > 0.0001 ? toTarget : current.getDirection());
                arrived.setPitch(0);
                villager.teleport(arrived);
                lastPosition = arrived;
                return true;
            }
            Vector step = toTarget.clone().normalize().multiply(speed);
            Location next = current.clone().add(step);
            next.setDirection(step);
            next.setPitch(0);
            villager.teleport(next);
            lastPosition = next;
            return false;
        }

        private void arriveAtContainer() {
            Location look = villager.getLocation();
            Vector toContainer = container.getLocation().add(0.5, 0.5, 0.5).toVector()
                    .subtract(villager.getEyeLocation().toVector());
            look.setDirection(toContainer);
            villager.teleport(look);
            lastPosition = look;

            openLid();
            shop.restockAndRefresh();
            pauseLeft = pauseTicks;
        }

        private void openLid() {
            try {
                BlockState state = container.getState();
                if (state instanceof Lidded lidded) {
                    lidded.open();
                    lidOpen = true;
                }
            } catch (NoClassDefFoundError | NoSuchMethodError ignored) {
                // Old server without the Lidded API: no lid animation.
            }
            container.getWorld().playSound(container.getLocation(), isBarrel() ? Sound.BLOCK_BARREL_OPEN : Sound.BLOCK_CHEST_OPEN, 0.5f, 1f);
        }

        private void closeLid() {
            if (!lidOpen) {
                return;
            }
            lidOpen = false;
            try {
                BlockState state = container.getState();
                if (state instanceof Lidded lidded) {
                    lidded.close();
                }
            } catch (NoClassDefFoundError | NoSuchMethodError ignored) {
                // Old server without the Lidded API.
            }
            container.getWorld().playSound(container.getLocation(), isBarrel() ? Sound.BLOCK_BARREL_CLOSE : Sound.BLOCK_CHEST_CLOSE, 0.5f, 1f);
        }

        private boolean isBarrel() {
            return container.getType() == Material.BARREL;
        }

        /** Ends the visit immediately: closes the container and puts the villager back home. */
        void finishNow() {
            closeLid();
            if (villager.isValid()) {
                villager.teleport(home);
            }
            end();
        }

        private void end() {
            closeLid();
            if (walkTask != null) {
                walkTask.cancel();
                walkTask = null;
            }
            visitsByEntity.remove(villager.getUniqueId());
        }
    }
}
