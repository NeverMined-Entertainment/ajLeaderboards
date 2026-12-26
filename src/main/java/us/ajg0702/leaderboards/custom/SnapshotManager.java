package us.ajg0702.leaderboards.custom;

import org.bukkit.configuration.file.YamlConfiguration;
import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.leaderboards.boards.StatEntry;
import us.ajg0702.leaderboards.boards.TimedType;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * Manages admin leaderboard snapshots (fixation) for wipe rewards.
 */
public class SnapshotManager {

    private final LeaderboardPlugin plugin;
    private final File snapshotsDir;
    private final SimpleDateFormat fileDateFormat = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss");
    private final SimpleDateFormat displayDateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
    private static final Pattern SAFE_NAME = Pattern.compile("[^a-zA-Z0-9._-]");

    public SnapshotManager(LeaderboardPlugin plugin) {
        this.plugin = plugin;
        this.snapshotsDir = new File(plugin.getDataFolder(), "snapshots");
        if (!snapshotsDir.exists()) {
            snapshotsDir.mkdirs();
        }
    }

    public static class SnapshotResult {
        public final File file;
        public final Map<String, List<StatEntry>> boards;
        public final TimedType timedType;
        public final int limit;

        public SnapshotResult(File file, Map<String, List<StatEntry>> boards, TimedType timedType, int limit) {
            this.file = file;
            this.boards = boards;
            this.timedType = timedType;
            this.limit = limit;
        }
    }

    public SnapshotResult createSnapshot(
            String creatorName,
            List<String> boardsToFix,
            String scopeName,
            int limit,
            TimedType timedType,
            String label
    ) throws IOException {
        if (!snapshotsDir.exists()) {
            snapshotsDir.mkdirs();
        }

        Map<String, List<StatEntry>> captured = new LinkedHashMap<>();
        for (String board : boardsToFix) {
            List<StatEntry> entries = new ArrayList<>();
            for (int pos = 1; pos <= limit; pos++) {
                StatEntry entry = plugin.getCache().getStat(pos, board, timedType);
                if (entry == null || !entry.hasPlayer()) {
                    break;
                }
                entries.add(entry);
            }
            captured.put(board, entries);
        }

        Date now = new Date();
        String safeScope = SAFE_NAME.matcher(scopeName).replaceAll("_");
        String fileName = fileDateFormat.format(now) + "_" + safeScope;
        if (label != null && !label.trim().isEmpty()) {
            fileName += "_" + SAFE_NAME.matcher(label.trim()).replaceAll("_");
        }
        fileName += ".yml";

        File outFile = new File(snapshotsDir, fileName);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("meta.created-at", displayDateFormat.format(now));
        yaml.set("meta.created-timestamp", now.getTime());
        yaml.set("meta.created-by", creatorName);
        yaml.set("meta.scope", scopeName);
        yaml.set("meta.timed-type", timedType.name());
        yaml.set("meta.limit", limit);
        if (label != null && !label.trim().isEmpty()) {
            yaml.set("meta.label", label.trim());
        }

        for (Map.Entry<String, List<StatEntry>> boardEntry : captured.entrySet()) {
            String board = boardEntry.getKey();
            List<Map<String, Object>> rows = new ArrayList<>();
            for (StatEntry stat : boardEntry.getValue()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("position", stat.getPosition());
                row.put("name", stat.getPlayerName());
                row.put("uuid", stat.getPlayerID() != null ? stat.getPlayerID().toString() : "");
                row.put("value", stat.getScore());
                row.put("formatted", stat.getScorePretty());
                rows.add(row);
            }
            yaml.set("boards." + board, rows);
        }

        yaml.save(outFile);
        plugin.getLogger().info("[Snapshot] Saved snapshot '" + outFile.getName()
                + "' (" + captured.size() + " board(s), top " + limit + ", " + timedType.name()
                + ") by " + creatorName);
        return new SnapshotResult(outFile, captured, timedType, limit);
    }

    public List<File> listSnapshots() {
        if (!snapshotsDir.exists()) return Collections.emptyList();
        File[] files = snapshotsDir.listFiles((dir, name) -> name.endsWith(".yml"));
        if (files == null || files.length == 0) return Collections.emptyList();
        List<File> list = new ArrayList<>(Arrays.asList(files));
        list.sort((a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        return list;
    }

    public YamlConfiguration loadSnapshot(String fileName) {
        if (fileName == null || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
            return null;
        }
        String normalized = fileName.endsWith(".yml") ? fileName : fileName + ".yml";
        File file = new File(snapshotsDir, normalized);
        if (!file.exists() || !file.isFile()) return null;
        try {
            return YamlConfiguration.loadConfiguration(file);
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Failed to load snapshot " + file.getName(), e);
            return null;
        }
    }
}
