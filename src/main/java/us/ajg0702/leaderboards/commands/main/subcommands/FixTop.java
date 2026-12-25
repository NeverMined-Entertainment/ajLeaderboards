package us.ajg0702.leaderboards.commands.main.subcommands;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import us.ajg0702.commands.CommandSender;
import us.ajg0702.commands.SubCommand;
import us.ajg0702.leaderboards.LeaderboardPlugin;
import us.ajg0702.leaderboards.boards.StatEntry;
import us.ajg0702.leaderboards.boards.TimedType;
import us.ajg0702.leaderboards.custom.SnapshotManager;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.logging.Level;

import static us.ajg0702.leaderboards.LeaderboardPlugin.message;

public class FixTop extends SubCommand {

    private final LeaderboardPlugin plugin;

    public FixTop(LeaderboardPlugin plugin) {
        super(
                "fix",
                Arrays.asList("snapshot", "fixtop", "freeze"),
                "ajleaderboards.fix",
                "Fix (snapshot) all or a specific leaderboard to a file"
        );
        this.plugin = plugin;
    }

    @Override
    public List<String> autoComplete(CommandSender sender, String[] args) {
        if (!checkPermission(sender)) return Collections.emptyList();
        if (args.length == 1) {
            List<String> options = new ArrayList<>();
            options.add("all");
            options.add("list");
            options.add("view");
            options.addAll(plugin.getTopManager().getBoards());
            return filterCompletion(options, args[0]);
        }
        if (args.length == 2) {
            if (args[0].equalsIgnoreCase("view")) {
                List<String> files = new ArrayList<>();
                for (File f : plugin.getSnapshotManager().listSnapshots()) {
                    files.add(f.getName());
                }
                return filterCompletion(files, args[1]);
            }
            if (!args[0].equalsIgnoreCase("list")) {
                return filterCompletion(Arrays.asList("10", "15", "20", "50"), args[1]);
            }
        }
        if (args.length == 3) {
            if (args[0].equalsIgnoreCase("view")) {
                return filterCompletion(plugin.getTopManager().getBoards(), args[2]);
            }
            if (!args[0].equalsIgnoreCase("list")) {
                return filterCompletion(TimedType.lowerNames(), args[2]);
            }
        }
        return Collections.emptyList();
    }

    @Override
    public void execute(CommandSender sender, String[] args, String label) {
        if (!checkPermission(sender)) {
            sender.sendMessage(plugin.getMessages().getComponent("noperm"));
            return;
        }
        if (args.length < 1) {
            sendUsage(sender, label);
            return;
        }

        String sub = args[0];

        if (sub.equalsIgnoreCase("list")) {
            List<File> files = plugin.getSnapshotManager().listSnapshots();
            if (files.isEmpty()) {
                sender.sendMessage(message("<yellow>Сохранённых фиксаций топов пока нет."));
                return;
            }
            sender.sendMessage(message("<gold>Зафиксированные топы (" + files.size() + "):"));
            int shown = 0;
            for (File f : files) {
                if (++shown > 15) {
                    sender.sendMessage(message("<gray>... и ещё " + (files.size() - 15) + " файлов в plugins/ajLeaderboards/snapshots/"));
                    break;
                }
                String cmd = "/" + label + " fix view " + f.getName();
                sender.sendMessage(message(
                        "<gray>- <click:run_command:'" + cmd + "'><hover:show_text:'<yellow>Нажмите для просмотра'><aqua>"
                                + f.getName() + "</aqua></hover></click>"
                ));
            }
            return;
        }

        if (sub.equalsIgnoreCase("view")) {
            if (args.length < 2) {
                sender.sendMessage(message("<red>Укажите имя файла: <yellow>/" + label + " fix view <файл> [топ]"));
                return;
            }
            String fileName = args[1];
            String filterBoard = args.length >= 3 ? args[2] : null;
            plugin.getScheduler().runTaskAsynchronously(() -> {
                YamlConfiguration yaml = plugin.getSnapshotManager().loadSnapshot(fileName);
                if (yaml == null) {
                    sender.sendMessage(message("<red>Фиксация '<white>" + fileName + "</white>' не найдена."));
                    return;
                }
                String createdAt = yaml.getString("meta.created-at", "?");
                String createdBy = yaml.getString("meta.created-by", "?");
                String timed = yaml.getString("meta.timed-type", "ALLTIME");
                sender.sendMessage(message("<gold>=== Фиксация: <white>" + fileName + " <gray>(" + createdAt + ", " + createdBy + ", " + timed + ") ==="));

                ConfigurationSection boardsSec = yaml.getConfigurationSection("boards");
                if (boardsSec == null) {
                    sender.sendMessage(message("<gray>Нет данных по топам."));
                    return;
                }
                Set<String> boardKeys = boardsSec.getKeys(false);
                for (String b : boardKeys) {
                    if (filterBoard != null && !b.equalsIgnoreCase(filterBoard)) continue;
                    List<Map<?, ?>> rows = boardsSec.getMapList(b);
                    sender.sendMessage(message("<yellow>Топ <gold>" + b + " <gray>(" + rows.size() + "):"));
                    if (rows.isEmpty()) {
                        sender.sendMessage(message("  <gray>(пусто)"));
                        continue;
                    }
                    for (Map<?, ?> row : rows) {
                        Object pos = row.get("position");
                        Object name = row.get("name");
                        Object formatted = row.get("formatted");
                        sender.sendMessage(message("  <gold>#" + pos + " <white>" + name + " <gray>- <aqua>" + formatted));
                    }
                }
            });
            return;
        }

        // Fix "all" or a specific board
        int defaultLimit = plugin.getAntiBoostManager().getDefaultSnapshotLimit();
        TimedType defaultTimed = plugin.getAntiBoostManager().getDefaultSnapshotTimedType();

        int limit = defaultLimit;
        TimedType timedType = defaultTimed;
        String customLabel = null;

        int argIdx = 1;
        if (args.length > argIdx) {
            try {
                limit = Math.max(1, Math.min(500, Integer.parseInt(args[argIdx])));
                argIdx++;
            } catch (NumberFormatException ignored) {
                // Maybe they skipped limit and passed timedType or label
            }
        }
        if (args.length > argIdx) {
            TimedType parsed = parseTimedType(args[argIdx]);
            if (parsed != null) {
                timedType = parsed;
                argIdx++;
            }
        }
        if (args.length > argIdx) {
            StringBuilder sb = new StringBuilder();
            for (int i = argIdx; i < args.length; i++) {
                if (i > argIdx) sb.append("_");
                sb.append(args[i]);
            }
            customLabel = sb.toString();
        }

        final boolean fixAll = sub.equalsIgnoreCase("all");
        final List<String> boardsToFix;
        if (fixAll) {
            boardsToFix = new ArrayList<>(plugin.getTopManager().getBoards());
            if (boardsToFix.isEmpty()) {
                sender.sendMessage(message("<red>Нет ни одного активного топа для фиксации."));
                return;
            }
        } else {
            if (!plugin.getTopManager().boardExists(sub)) {
                sender.sendMessage(message("<red>Топ '<white>" + sub + "</white>' не найден. Используйте <yellow>/" + label + " list</yellow>."));
                return;
            }
            boardsToFix = Collections.singletonList(sub);
        }

        final int finalLimit = limit;
        final TimedType finalTimed = timedType;
        final String finalLabel = customLabel;
        final String scopeName = fixAll ? "all" : sub;

        sender.sendMessage(message("<yellow>Фиксирую " + (fixAll ? "все топы (" + boardsToFix.size() + ")" : "топ <gold>" + sub + "</gold>")
                + " <gray>(топ-" + finalLimit + ", " + finalTimed.lowerName() + ")..."));

        final String creatorName = (sender.getHandle() instanceof org.bukkit.command.CommandSender)
                ? ((org.bukkit.command.CommandSender) sender.getHandle()).getName()
                : "CONSOLE";

        plugin.getScheduler().runTaskAsynchronously(() -> {
            try {
                SnapshotManager.SnapshotResult res = plugin.getSnapshotManager().createSnapshot(
                        creatorName,
                        boardsToFix,
                        scopeName,
                        finalLimit,
                        finalTimed,
                        finalLabel
                );
                String viewCmd = "/" + label + " fix view " + res.file.getName();
                sender.sendMessage(message(
                        "<green>Топы зафиксированы! Файл: <white>snapshots/" + res.file.getName() + " "
                                + "<click:run_command:'" + viewCmd + "'><hover:show_text:'<yellow>Показать в чате'><aqua>[Открыть]</aqua></hover></click>"
                ));

                if (!fixAll) {
                    List<StatEntry> entries = res.boards.get(sub);
                    if (entries != null && !entries.isEmpty()) {
                        for (StatEntry entry : entries) {
                            sender.sendMessage(message("  <gold>#" + entry.getPosition() + " <white>" + entry.getPlayerName()
                                    + " <gray>- <aqua>" + entry.getScorePretty()));
                        }
                    } else {
                        sender.sendMessage(message("  <gray>(в топе пока нет записей)"));
                    }
                }
            } catch (IOException e) {
                plugin.getLogger().log(Level.SEVERE, "Failed to save leaderboard snapshot", e);
                sender.sendMessage(message("<red>Ошибка сохранения фиксации топа: " + e.getMessage()));
            }
        });
    }

    private TimedType parseTimedType(String raw) {
        try {
            return TimedType.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private void sendUsage(CommandSender sender, String label) {
        sender.sendMessage(message("<gold>Фиксация топов:"));
        sender.sendMessage(message("  <yellow>/" + label + " fix all [кол-во] [период] [метка] <gray>- зафиксировать все топы"));
        sender.sendMessage(message("  <yellow>/" + label + " fix <топ> [кол-во] [период] [метка] <gray>- зафиксировать один топ"));
        sender.sendMessage(message("  <yellow>/" + label + " fix list <gray>- список фиксаций"));
        sender.sendMessage(message("  <yellow>/" + label + " fix view <файл> [топ] <gray>- просмотр фиксации"));
    }
}
