package com.yunexal.hub;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Lightweight hub controller providing void teleport, player visibility toggle, time sync, and hub protection.
 */
public final class YunexalHub extends JavaPlugin implements Listener, CommandExecutor {

    private static final TextColor CYAN = TextColor.color(0x00F0FF);
    private static final TextColor GREEN = TextColor.color(0x3FB950);
    private static final TextColor GOLD = TextColor.color(0xF0B90B);
    private static final long MINECRAFT_DAY_TICKS = 24_000L;
    private static final long MILLIS_PER_DAY = 86_400_000L;
    private static final long SUNRISE_OFFSET_MILLIS = 21_600_000L; // 06:00 -> tick 0
    private static final ZoneId DEFAULT_SYNC_ZONE = ZoneId.of("Europe/Kyiv");
    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final Set<UUID> hiddenViewers = new HashSet<>();
    private Location spawnLocation;
    private double voidY;
    private boolean timeSyncEnabled;
    private ZoneId timeSyncZone;
    private String timeSyncWorldName;
    private BukkitTask timeSyncTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();

        getServer().getPluginManager().registerEvents(this, this);
        registerCommand("spawn");
        registerCommand("toggleplayers");

        if (timeSyncEnabled) {
            startTimeSync();
        }

        getLogger().info("YunexalHub активовано.");
    }

    @Override
    public void onDisable() {
        if (timeSyncTask != null) {
            timeSyncTask.cancel();
            timeSyncTask = null;
        }
    }

    private void registerCommand(String name) {
        if (getCommand(name) != null) {
            getCommand(name).setExecutor(this);
        }
    }

    private void loadSettings() {
        String worldName = getConfig().getString("spawn.world", "world");
        World world = Bukkit.getWorld(worldName);
        if (world == null && !Bukkit.getWorlds().isEmpty()) {
            world = Bukkit.getWorlds().getFirst();
        }
        this.spawnLocation = new Location(
                world,
                getConfig().getDouble("spawn.x", 0.5),
                getConfig().getDouble("spawn.y", 91.0),
                getConfig().getDouble("spawn.z", 0.5),
                (float) getConfig().getDouble("spawn.yaw", 90.0),
                (float) getConfig().getDouble("spawn.pitch", 0.0)
        );
        this.voidY = getConfig().getDouble("void-y", 45.0);
        this.timeSyncEnabled = getConfig().getBoolean("time-sync.enabled", true);
        this.timeSyncWorldName = getConfig().getString("time-sync.world", worldName);
        String zoneName = getConfig().getString("time-sync.timezone", DEFAULT_SYNC_ZONE.getId());
        try {
            this.timeSyncZone = ZoneId.of(zoneName);
        } catch (Exception ex) {
            getLogger().warning("Невідомий часовий пояс '" + zoneName + "', використано " + DEFAULT_SYNC_ZONE.getId());
            this.timeSyncZone = DEFAULT_SYNC_ZONE;
        }
    }

    private void startTimeSync() {
        World syncWorld = resolveTimeSyncWorld();
        if (syncWorld != null) {
            disableDaylightCycle(syncWorld);
        }
        ZonedDateTime now = ZonedDateTime.now(timeSyncZone);
        long initialTick = computeMinecraftTime(now);
        applyWorldTime(syncWorld, initialTick);
        this.timeSyncTask = getServer().getScheduler().runTaskTimer(this, this::syncWorldTime, 20L, 20L);
        getLogger().info("Синхронізація сонця: " + now.format(LOG_TIME_FORMAT)
                + " (" + timeSyncZone.getId() + ") -> тік " + initialTick);
    }

    private World resolveTimeSyncWorld() {
        World world = timeSyncWorldName != null ? Bukkit.getWorld(timeSyncWorldName) : null;
        if (world == null && spawnLocation != null) {
            world = spawnLocation.getWorld();
        }
        return world;
    }

    @SuppressWarnings("unchecked")
    private void disableDaylightCycle(World world) {
        GameRule<Boolean> rule = (GameRule<Boolean>) GameRule.getByName("advance_time");
        if (rule == null) {
            rule = GameRule.DO_DAYLIGHT_CYCLE;
        }
        if (rule != null && Boolean.TRUE.equals(world.getGameRuleValue(rule))) {
            world.setGameRule(rule, false);
        }
    }

    private void syncWorldTime() {
        applyWorldTime(resolveTimeSyncWorld(), computeMinecraftTime(ZonedDateTime.now(timeSyncZone)));
    }

    private static void applyWorldTime(World world, long targetTime) {
        if (world != null && world.getTime() != targetTime) {
            world.setTime(targetTime);
        }
    }

    private static long computeMinecraftTime(ZonedDateTime now) {
        long millisOfDay = now.toLocalTime().toNanoOfDay() / 1_000_000L;
        long shiftedMillis = (millisOfDay - SUNRISE_OFFSET_MILLIS + MILLIS_PER_DAY) % MILLIS_PER_DAY;
        return (shiftedMillis * MINECRAFT_DAY_TICKS) / MILLIS_PER_DAY;
    }

    private Location resolveSpawn(Player fallback) {
        if (spawnLocation != null && spawnLocation.getWorld() != null) {
            return spawnLocation.clone();
        }
        return fallback.getWorld().getSpawnLocation();
    }

    private void teleportToSpawn(Player player, boolean showActionBar) {
        player.setFallDistance(0f);
        player.setFireTicks(0);
        player.teleport(resolveSpawn(player));
        player.playSound(player.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 0.55f, 1.35f);
        if (showActionBar) {
            player.sendActionBar(Component.text("Повернення на спавн", CYAN));
        }
    }

    private void applyVisibility(Player viewer, boolean hideOthers) {
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other.getUniqueId().equals(viewer.getUniqueId())) {
                continue;
            }
            if (hideOthers) {
                viewer.hidePlayer(this, other);
            } else {
                viewer.showPlayer(this, other);
            }
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Команда доступна лише для гравців.");
            return true;
        }

        if (command.getName().equalsIgnoreCase("spawn")) {
            teleportToSpawn(player, true);
            return true;
        }

        if (command.getName().equalsIgnoreCase("toggleplayers")) {
            boolean nowHidden;
            if (hiddenViewers.contains(player.getUniqueId())) {
                hiddenViewers.remove(player.getUniqueId());
                nowHidden = false;
            } else {
                hiddenViewers.add(player.getUniqueId());
                nowHidden = true;
            }
            applyVisibility(player, nowHidden);
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, nowHidden ? 0.85f : 1.25f);
            player.sendActionBar(
                    nowHidden
                            ? Component.text("Інших гравців приховано", GOLD)
                            : Component.text("Інших гравців показано", GREEN)
            );
            return true;
        }

        return false;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        player.setFallDistance(0f);
        player.setFireTicks(0);
        AttributeInstance maxHealth = player.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        if (maxHealth != null) {
            player.setHealth(maxHealth.getValue());
        }
        player.setFoodLevel(20);
        player.setSaturation(20f);

        for (UUID viewerId : hiddenViewers) {
            if (viewerId.equals(player.getUniqueId())) {
                continue;
            }
            Player viewer = Bukkit.getPlayer(viewerId);
            if (viewer != null && viewer.isOnline()) {
                viewer.hidePlayer(this, player);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        hiddenViewers.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo().getY() >= voidY) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE && player.hasPermission("yunexalhub.admin")) {
            return;
        }
        teleportToSpawn(player, true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player) {
            event.setCancelled(true);
            player.setFallDistance(0f);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFoodChange(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player) {
            event.setCancelled(true);
            player.setFoodLevel(20);
            player.setSaturation(20f);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE && player.hasPermission("yunexalhub.admin")) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWeatherChange(WeatherChangeEvent event) {
        if (event.toWeatherState()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onThunderChange(ThunderChangeEvent event) {
        if (event.toThunderState()) {
            event.setCancelled(true);
        }
    }
}
