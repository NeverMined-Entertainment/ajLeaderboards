package us.ajg0702.leaderboards.custom;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.leaderboards.boards.StatEntry;
import us.ajg0702.leaderboards.boards.TimedType;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * Anti-boost system for kill leaderboards and active playtime leaderboards.
 */
public class AntiBoostManager {

    private final LeaderboardPlugin plugin;
    private final ExternalAfkBridge externalAfkBridge;

    private final File configFile;
    private final File dataFile;

    // Snapshot defaults
    private volatile int defaultSnapshotLimit = 10;
    private volatile TimedType defaultSnapshotTimedType = TimedType.ALLTIME;

    // Kill anti-farm config
    private volatile boolean killsEnabled = true;
    private volatile Set<String> killBoards = Collections.singleton("statistic_player_kills");
    private volatile boolean killsSeedFromCache = true;
    private volatile boolean killsBlockSameIp = true;
    private volatile long killsVictimCooldownMs = 300_000L;
    private volatile int killsMaxPerVictimWindow = 3;
    private volatile long killsVictimWindowMs = 3_600_000L;
    private volatile int killsMaxPerVictimDay = 5;
    private volatile boolean killsBlockPingPong = true;
    private volatile long killsPingPongWindowMs = 120_000L;
    private volatile int killsMinVictimArmor = 0;
    private volatile boolean killsDebug = false;

    // Activity / anti-AFK config
    private volatile boolean activityEnabled = true;
    private volatile Set<String> activityBoards = Collections.singleton("statistic_time_played");
    private volatile boolean activitySeedFromCache = true;
    private volatile long inactivityTimeoutMs = 120_000L;
    private volatile boolean ignoreCameraOnly = true;
    private volatile boolean ignoreLiquidAndVehicle = true;
    private volatile double minMoveDistance = 6.0;
    private volatile int minMoveBoxSpan = 6;
    private volatile int minUniqueBlocks = 6;
    private volatile long maxMoveOnlyMs = 5 * 60_000L;
    private volatile Set<String> afkCommands = new HashSet<>(Arrays.asList("afk", "essentials:afk", "afk:afk"));
    private volatile boolean hookAfkPlugin = true;
    private volatile boolean activityDebug = false;

    // Persistent counters
    private final Map<UUID, Long> validKills = new ConcurrentHashMap<>();
    private final Map<UUID, Long> activePlaytimeSeconds = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean(false);

    // Ephemeral kill anti-farm tracking: killer -> (victim -> list of kill timestamps)
    private final Map<UUID, Map<UUID, Deque<Long>>> killHistory = new ConcurrentHashMap<>();
    // Last kill timestamp of (killer, victim) for ping-pong check
    private final Map<String, Long> lastKillPair = new ConcurrentHashMap<>();

    // Ephemeral online player activity states
    private final Map<UUID, PlayerActivityState> activityStates = new ConcurrentHashMap<>();

    public AntiBoostManager(LeaderboardPlugin plugin) {
        this.plugin = plugin;
        this.externalAfkBridge = plugin != null ? new ExternalAfkBridge(plugin) : null;
        File dataFolder = plugin != null ? plugin.getDataFolder() : new File(".");
        this.configFile = new File(dataFolder, "antiboost.yml");
        this.dataFile = new File(dataFolder, "antiboost-data.yml");
    }

    public void init() {
        if (plugin != null && !configFile.exists()) {
            plugin.saveResource("antiboost.yml", false);
        }
        reload();
        loadData();
        if (externalAfkBridge != null && hookAfkPlugin) {
            externalAfkBridge.init();
        }
        if (plugin != null) {
            long now = System.currentTimeMillis();
            for (Player player : Bukkit.getOnlinePlayers()) {
                onPlayerJoin(player, now);
            }
        }
    }

    public void reload() {
        if (!configFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(configFile);

        defaultSnapshotLimit = Math.max(1, cfg.getInt("snapshots.default-limit", 10));
        try {
            defaultSnapshotTimedType = TimedType.valueOf(cfg.getString("snapshots.default-timed-type", "ALLTIME").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            defaultSnapshotTimedType = TimedType.ALLTIME;
        }

        killsEnabled = cfg.getBoolean("kills.enabled", true);
        killBoards = toLowerSet(cfg.getStringList("kills.boards"), "statistic_player_kills");
        killsSeedFromCache = cfg.getBoolean("kills.seed-from-existing-cache", true);
        killsBlockSameIp = cfg.getBoolean("kills.block-same-ip", true);
        killsVictimCooldownMs = Math.max(0L, cfg.getLong("kills.victim-cooldown-seconds", 300L)) * 1000L;
        killsMaxPerVictimWindow = cfg.getInt("kills.max-kills-per-victim-window", 3);
        killsVictimWindowMs = Math.max(1L, cfg.getLong("kills.victim-window-seconds", 3600L)) * 1000L;
        killsMaxPerVictimDay = cfg.getInt("kills.max-kills-per-victim-day", 5);
        killsBlockPingPong = cfg.getBoolean("kills.block-ping-pong", true);
        killsPingPongWindowMs = Math.max(0L, cfg.getLong("kills.ping-pong-window-seconds", 120L)) * 1000L;
        killsMinVictimArmor = Math.max(0, cfg.getInt("kills.min-victim-armor-pieces", 0));
        killsDebug = cfg.getBoolean("kills.debug", false);

        activityEnabled = cfg.getBoolean("activity.enabled", true);
        activityBoards = toLowerSet(cfg.getStringList("activity.boards"), "statistic_time_played");
        activitySeedFromCache = cfg.getBoolean("activity.seed-from-existing-cache", true);
        inactivityTimeoutMs = Math.max(5L, cfg.getLong("activity.inactivity-timeout-seconds", 120L)) * 1000L;
        ignoreCameraOnly = cfg.getBoolean("activity.ignore-camera-only-movement", true);
        ignoreLiquidAndVehicle = cfg.getBoolean("activity.ignore-liquid-and-vehicle-movement", true);
        minMoveDistance = Math.max(1.0, cfg.getDouble("activity.min-move-distance", 6.0));
        minMoveBoxSpan = Math.max(1, cfg.getInt("activity.min-move-box-span", 6));
        minUniqueBlocks = Math.max(1, cfg.getInt("activity.min-unique-blocks", 6));
        long moveOnlyMin = cfg.getLong("activity.max-move-only-minutes", 5L);
        maxMoveOnlyMs = moveOnlyMin <= 0 ? 0L : moveOnlyMin * 60_000L;
        afkCommands = toLowerSet(cfg.getStringList("activity.afk-commands"), "afk");
        hookAfkPlugin = cfg.getBoolean("activity.hook-afk-plugin", true);
        activityDebug = cfg.getBoolean("activity.debug", false);
    }

    private Set<String> toLowerSet(List<String> list, String fallback) {
        Set<String> set = new HashSet<>();
        if (list != null) {
            for (String s : list) {
                if (s != null && !s.trim().isEmpty()) {
                    set.add(s.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (set.isEmpty() && fallback != null) {
            set.add(fallback.toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(set);
    }

    public int getDefaultSnapshotLimit() {
        return defaultSnapshotLimit;
    }

    public TimedType getDefaultSnapshotTimedType() {
        return defaultSnapshotTimedType;
    }

    // ==================== PERSISTENCE ====================

    public void loadData() {
        if (!dataFile.exists()) return;
        YamlConfiguration data = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection killsSec = data.getConfigurationSection("kills");
        if (killsSec != null) {
            for (String key : killsSec.getKeys(false)) {
                try {
                    validKills.put(UUID.fromString(key), killsSec.getLong(key));
                } catch (IllegalArgumentException ignored) {}
            }
        }
        ConfigurationSection actSec = data.getConfigurationSection("activity");
        if (actSec != null) {
            for (String key : actSec.getKeys(false)) {
                try {
                    activePlaytimeSeconds.put(UUID.fromString(key), actSec.getLong(key));
                } catch (IllegalArgumentException ignored) {}
            }
        }
        if (plugin != null) {
            plugin.getLogger().info("[AntiBoost] Loaded data: " + validKills.size()
                    + " kill record(s), " + activePlaytimeSeconds.size() + " activity record(s)");
        }
    }

    public synchronized void saveData(boolean force) {
        if (!force && !dirty.get()) return;
        if (plugin == null) return;
        YamlConfiguration data = new YamlConfiguration();
        for (Map.Entry<UUID, Long> e : validKills.entrySet()) {
            data.set("kills." + e.getKey().toString(), e.getValue());
        }
        for (Map.Entry<UUID, Long> e : activePlaytimeSeconds.entrySet()) {
            data.set("activity." + e.getKey().toString(), e.getValue());
        }
        try {
            File tmp = new File(dataFile.getParentFile(), dataFile.getName() + ".tmp");
            data.save(tmp);
            if (!tmp.renameTo(dataFile)) {
                data.save(dataFile);
                tmp.delete();
            }
            dirty.set(false);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "[AntiBoost] Failed to save antiboost-data.yml", e);
        }
    }

    // ==================== CACHE OVERRIDE ====================

    /**
     * Returns an overridden stat value for boards managed by AntiBoost, or null to fall back to PlaceholderAPI.
     */
    public Double getOverrideValue(String board, OfflinePlayer player) {
        if (board == null || player == null) return null;
        String lower = board.toLowerCase(Locale.ROOT);
        UUID uuid = player.getUniqueId();

        if (killsEnabled && killBoards.contains(lower)) {
            long val = getOrSeed(validKills, uuid, board, player, killsSeedFromCache);
            return (double) val;
        }
        if (activityEnabled && activityBoards.contains(lower)) {
            long val = getOrSeed(activePlaytimeSeconds, uuid, board, player, activitySeedFromCache);
            return (double) val;
        }
        return null;
    }

    private long getOrSeed(Map<UUID, Long> map, UUID uuid, String board, OfflinePlayer player, boolean seedFromCache) {
        Long existing = map.get(uuid);
        if (existing != null) return existing;
        long seeded = 0L;
        if (seedFromCache && plugin != null && plugin.getCache() != null) {
            try {
                StatEntry entry = plugin.getCache().getStatEntry(player, board, TimedType.ALLTIME);
                if (entry != null && entry.hasPlayer() && entry.getScore() > 0) {
                    seeded = Math.round(entry.getScore());
                }
            } catch (Exception ignored) {
            }
        }
        Long prev = map.putIfAbsent(uuid, seeded);
        if (prev == null && seeded > 0) {
            dirty.set(true);
        }
        return prev != null ? prev : seeded;
    }

    public void resetBoard(String board) {
        if (board == null) return;
        String lower = board.toLowerCase(Locale.ROOT);
        if (killBoards.contains(lower)) {
            validKills.clear();
            killHistory.clear();
            lastKillPair.clear();
            dirty.set(true);
        }
        if (activityBoards.contains(lower)) {
            activePlaytimeSeconds.clear();
            dirty.set(true);
        }
    }

    // ==================== ANTI-FARM KILLS ====================

    public boolean recordKill(Player killer, Player victim) {
        if (!killsEnabled || killer == null || victim == null) return false;
        String killerIp = extractIp(killer);
        String victimIp = extractIp(victim);
        int armorPieces = countArmorPieces(victim);
        boolean accepted = evaluateAndRecordKill(
                killer.getUniqueId(),
                victim.getUniqueId(),
                killerIp,
                victimIp,
                armorPieces,
                System.currentTimeMillis(),
                killer.getName(),
                victim.getName()
        );
        if (accepted && plugin != null) {
            for (String board : killBoards) {
                if (plugin.getTopManager().boardExists(board)) {
                    plugin.getScheduler().runTaskAsynchronously(() -> plugin.getCache().updateStat(board, killer));
                }
            }
        }
        return accepted;
    }

    /**
     * Pure testable kill evaluation and recording.
     */
    public boolean evaluateAndRecordKill(
            UUID killerId,
            UUID victimId,
            String killerIp,
            String victimIp,
            int victimArmorPieces,
            long nowMs,
            String killerName,
            String victimName
    ) {
        if (!killsEnabled) return false;
        if (killerId.equals(victimId)) return false;

        if (killsBlockSameIp && killerIp != null && killerIp.equals(victimIp)) {
            logKillReject(killerName, victimName, "same-ip (" + killerIp + ")");
            return false;
        }

        if (killsMinVictimArmor > 0 && victimArmorPieces < killsMinVictimArmor) {
            logKillReject(killerName, victimName, "min-armor (" + victimArmorPieces + "<" + killsMinVictimArmor + ")");
            return false;
        }

        // Ping-pong check: did victim kill killer recently?
        if (killsBlockPingPong && killsPingPongWindowMs > 0) {
            String reverseKey = victimId.toString() + "->" + killerId.toString();
            Long reverseTime = lastKillPair.get(reverseKey);
            if (reverseTime != null && (nowMs - reverseTime) <= killsPingPongWindowMs) {
                logKillReject(killerName, victimName, "ping-pong");
                return false;
            }
        }

        Map<UUID, Deque<Long>> byVictim = killHistory.computeIfAbsent(killerId, k -> new ConcurrentHashMap<>());
        Deque<Long> timestamps = byVictim.computeIfAbsent(victimId, k -> new ArrayDeque<>());

        synchronized (timestamps) {
            long dayCutoff = nowMs - 86_400_000L;
            while (!timestamps.isEmpty() && timestamps.peekFirst() < dayCutoff) {
                timestamps.pollFirst();
            }

            if (killsVictimCooldownMs > 0 && !timestamps.isEmpty()) {
                long last = timestamps.peekLast();
                if ((nowMs - last) < killsVictimCooldownMs) {
                    logKillReject(killerName, victimName, "victim-cooldown");
                    return false;
                }
            }

            if (killsMaxPerVictimDay > 0 && timestamps.size() >= killsMaxPerVictimDay) {
                logKillReject(killerName, victimName, "daily-cap");
                return false;
            }

            if (killsMaxPerVictimWindow > 0) {
                long winCutoff = nowMs - killsVictimWindowMs;
                int inWindow = 0;
                for (Long ts : timestamps) {
                    if (ts >= winCutoff) inWindow++;
                }
                if (inWindow >= killsMaxPerVictimWindow) {
                    logKillReject(killerName, victimName, "window-cap");
                    return false;
                }
            }

            timestamps.addLast(nowMs);
        }

        lastKillPair.put(killerId.toString() + "->" + victimId.toString(), nowMs);

        // Ensure seeded before incrementing if online
        if (plugin != null && !validKills.containsKey(killerId) && killsSeedFromCache) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(killerId);
            String firstBoard = killBoards.iterator().next();
            getOrSeed(validKills, killerId, firstBoard, op, true);
        }
        validKills.merge(killerId, 1L, Long::sum);
        dirty.set(true);
        return true;
    }

    public long getValidKills(UUID uuid) {
        return validKills.getOrDefault(uuid, 0L);
    }

    private void logKillReject(String killer, String victim, String reason) {
        if (killsDebug && plugin != null) {
            plugin.getLogger().info("[AntiBoost/Kills] Ignored kill " + killer + " -> " + victim + " (" + reason + ")");
        }
    }

    private String extractIp(Player player) {
        InetSocketAddress addr = player.getAddress();
        if (addr == null || addr.getAddress() == null) return null;
        return addr.getAddress().getHostAddress();
    }

    private int countArmorPieces(Player player) {
        ItemStack[] armor = player.getInventory().getArmorContents();
        if (armor == null) return 0;
        int count = 0;
        for (ItemStack item : armor) {
            if (item != null && !item.getType().isAir()) {
                count++;
            }
        }
        return count;
    }

    // ==================== ANTI-AFK & ACTIVITY TRACKER ====================

    public static class PlayerActivityState {
        volatile long lastActiveMs;
        volatile long lastStrongActionMs;
        volatile boolean manualAfk;

        // Movement anchor & anti-macro window
        int anchorX;
        int anchorZ;
        boolean hasAnchor;
        final Deque<long[]> recentBlocks = new ArrayDeque<>(); // {blockX, blockZ, timestampMs}

        PlayerActivityState(long nowMs) {
            this.lastActiveMs = nowMs;
            this.lastStrongActionMs = nowMs;
            this.manualAfk = false;
            this.hasAnchor = false;
        }
    }

    public void onPlayerJoin(Player player, long nowMs) {
        PlayerActivityState state = new PlayerActivityState(nowMs);
        Location loc = player.getLocation();
        state.anchorX = loc.getBlockX();
        state.anchorZ = loc.getBlockZ();
        state.hasAnchor = true;
        activityStates.put(player.getUniqueId(), state);
    }

    public void onPlayerQuit(UUID uuid) {
        activityStates.remove(uuid);
    }

    public void markStrongActivity(UUID uuid, int blockX, int blockZ, long nowMs) {
        if (!activityEnabled) return;
        PlayerActivityState state = activityStates.computeIfAbsent(uuid, k -> new PlayerActivityState(nowMs));
        synchronized (state) {
            state.lastActiveMs = nowMs;
            state.lastStrongActionMs = nowMs;
            state.manualAfk = false;
            state.anchorX = blockX;
            state.anchorZ = blockZ;
            state.hasAnchor = true;
            state.recentBlocks.clear();
        }
    }

    public void markStrongActivity(Player player) {
        Location loc = player.getLocation();
        markStrongActivity(player.getUniqueId(), loc.getBlockX(), loc.getBlockZ(), System.currentTimeMillis());
    }

    public boolean isAfkCommand(String rawMessage) {
        if (rawMessage == null) return false;
        String trimmed = rawMessage.trim();
        if (!trimmed.startsWith("/")) return false;
        String label = trimmed.substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return afkCommands.contains(label);
    }

    public void markManualAfk(UUID uuid, boolean afk, long nowMs) {
        PlayerActivityState state = activityStates.computeIfAbsent(uuid, k -> new PlayerActivityState(nowMs));
        synchronized (state) {
            state.manualAfk = afk;
            if (afk) {
                state.recentBlocks.clear();
            } else {
                state.lastActiveMs = nowMs;
                state.lastStrongActionMs = nowMs;
            }
        }
    }

    public void handleCommand(Player player, String rawMessage) {
        if (!activityEnabled) return;
        if (isAfkCommand(rawMessage)) {
            long now = System.currentTimeMillis();
            PlayerActivityState state = activityStates.computeIfAbsent(player.getUniqueId(), k -> new PlayerActivityState(now));
            // Toggle manual AFK on /afk (if Afk plugin is hooked, ExternalAfkBridge also checks its live state)
            boolean nextManual = !state.manualAfk;
            markManualAfk(player.getUniqueId(), nextManual, now);
            if (activityDebug && plugin != null) {
                plugin.getLogger().info("[AntiBoost/Activity] " + player.getName() + " used /afk -> manualAfk=" + nextManual);
            }
        } else {
            markStrongActivity(player);
        }
    }

    public boolean handleMove(
            UUID uuid,
            int fromX, int fromY, int fromZ,
            int toX, int toY, int toZ,
            boolean inLiquidOrVehicle,
            long nowMs
    ) {
        if (!activityEnabled) return false;

        // 1. Camera-only rotation (AntiAFK camera spin/jitter mod): block didn't change -> ignore!
        if (ignoreCameraOnly && fromX == toX && fromY == toY && fromZ == toZ) {
            return false;
        }

        // 2. AFK water pool / minecart / boat loop -> ignore movement alone!
        if (ignoreLiquidAndVehicle && inLiquidOrVehicle) {
            return false;
        }

        PlayerActivityState state = activityStates.computeIfAbsent(uuid, k -> new PlayerActivityState(nowMs));
        synchronized (state) {
            // If manually marked /afk, don't let minor movement un-AFK unless real distance + not externally AFK
            if (!state.hasAnchor) {
                state.anchorX = toX;
                state.anchorZ = toZ;
                state.hasAnchor = true;
                return false;
            }

            // Cap pure movement-only streak without any real game interaction
            if (maxMoveOnlyMs > 0 && (nowMs - state.lastStrongActionMs) > maxMoveOnlyMs) {
                return false;
            }

            // Record recent block positions (30-second sliding window)
            long windowCutoff = nowMs - 30_000L;
            while (!state.recentBlocks.isEmpty() && state.recentBlocks.peekFirst()[2] < windowCutoff) {
                state.recentBlocks.pollFirst();
            }
            if (state.recentBlocks.isEmpty()
                    || state.recentBlocks.peekLast()[0] != toX
                    || state.recentBlocks.peekLast()[1] != toZ) {
                state.recentBlocks.addLast(new long[]{toX, toZ, nowMs});
                if (state.recentBlocks.size() > 128) {
                    state.recentBlocks.pollFirst();
                }
            }

            double dx = toX - state.anchorX;
            double dz = toZ - state.anchorZ;
            double dist = Math.hypot(dx, dz);
            if (dist < minMoveDistance) {
                return false;
            }

            // Compute bounding box & unique block count to defeat small-box circle / back-and-forth macros
            int minX = toX, maxX = toX, minZ = toZ, maxZ = toZ;
            Set<Long> unique = new HashSet<>();
            for (long[] entry : state.recentBlocks) {
                int bx = (int) entry[0];
                int bz = (int) entry[1];
                if (bx < minX) minX = bx;
                if (bx > maxX) maxX = bx;
                if (bz < minZ) minZ = bz;
                if (bz > maxZ) maxZ = bz;
                unique.add((((long) bx) << 32) ^ (bz & 0xffffffffL));
            }
            int span = Math.max(maxX - minX, maxZ - minZ);
            if (span < minMoveBoxSpan || unique.size() < minUniqueBlocks) {
                return false;
            }

            // Genuine sustained movement! Reset timer & advance anchor.
            state.lastActiveMs = nowMs;
            state.manualAfk = false;
            state.anchorX = toX;
            state.anchorZ = toZ;
            state.recentBlocks.clear();
            return true;
        }
    }

    public boolean isPlayerActive(UUID uuid, boolean externallyAfk, long nowMs) {
        if (externallyAfk) return false;
        PlayerActivityState state = activityStates.get(uuid);
        if (state == null) return false;
        if (state.manualAfk) return false;
        return (nowMs - state.lastActiveMs) < inactivityTimeoutMs;
    }

    public void tickOnlinePlayers() {
        if (!activityEnabled || plugin == null) return;
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            if (!activityStates.containsKey(uuid)) {
                onPlayerJoin(player, now);
            }
            boolean extAfk = hookAfkPlugin && externalAfkBridge != null && externalAfkBridge.isExternallyAfk(player);
            if (isPlayerActive(uuid, extAfk, now)) {
                // Seed once if needed
                if (!activePlaytimeSeconds.containsKey(uuid) && activitySeedFromCache && !activityBoards.isEmpty()) {
                    String firstBoard = activityBoards.iterator().next();
                    getOrSeed(activePlaytimeSeconds, uuid, firstBoard, player, true);
                }
                activePlaytimeSeconds.merge(uuid, 1L, Long::sum);
                dirty.set(true);
            }
        }
    }

    public long getActivePlaytimeSeconds(UUID uuid) {
        return activePlaytimeSeconds.getOrDefault(uuid, 0L);
    }

    public boolean isActivityEnabled() {
        return activityEnabled;
    }

    public boolean isKillsEnabled() {
        return killsEnabled;
    }
}
