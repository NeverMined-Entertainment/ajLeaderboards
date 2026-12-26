package us.ajg0702.leaderboards.custom;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import us.ajg0702.leaderboards.LeaderboardPlugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.UUID;

/**
 * Safely hooks external AFK plugins (org.bigcraft.afk.Afk and Essentials) without hard dependencies.
 */
public class ExternalAfkBridge {

    private final LeaderboardPlugin plugin;

    private boolean initialized = false;
    private Object bigcraftAfkService;
    private Field bigcraftAfkPlayersField;
    private Method bigcraftIsAfkMethod;

    private Plugin essentialsPlugin;
    private Method essentialsGetUserMethod;
    private Method essentialsUserIsAfkMethod;

    public ExternalAfkBridge(LeaderboardPlugin plugin) {
        this.plugin = plugin;
    }

    public void init() {
        initialized = true;
        initBigcraftAfk();
        initEssentials();
    }

    private void initBigcraftAfk() {
        try {
            Plugin afkPlugin = Bukkit.getPluginManager().getPlugin("Afk");
            if (afkPlugin == null || !afkPlugin.isEnabled()) return;

            Class<?> afkClass = afkPlugin.getClass();
            Object injector = null;
            try {
                Method getInjector = afkClass.getMethod("getInjector");
                injector = getInjector.invoke(afkPlugin);
            } catch (NoSuchMethodException ignored) {
                for (Field f : afkClass.getDeclaredFields()) {
                    if (f.getName().equalsIgnoreCase("injector")) {
                        f.setAccessible(true);
                        injector = f.get(afkPlugin);
                        break;
                    }
                }
            }
            if (injector == null) return;

            Class<?> serviceClass = Class.forName("org.bigcraft.afk.service.AfkService", false, afkClass.getClassLoader());
            Method getInstance = injector.getClass().getMethod("getInstance", Class.class);
            Object service = getInstance.invoke(injector, serviceClass);
            if (service == null) return;

            this.bigcraftAfkService = service;

            for (Method m : serviceClass.getMethods()) {
                if ((m.getName().equals("isAfk") || m.getName().equals("isPlayerAfk"))
                        && m.getParameterCount() == 1
                        && (m.getReturnType() == boolean.class || m.getReturnType() == Boolean.class)) {
                    this.bigcraftIsAfkMethod = m;
                    break;
                }
            }

            if (this.bigcraftIsAfkMethod == null) {
                for (Field f : serviceClass.getDeclaredFields()) {
                    if (f.getName().toLowerCase().contains("afkplayers")) {
                        f.setAccessible(true);
                        this.bigcraftAfkPlayersField = f;
                        break;
                    }
                }
            }

            if (this.bigcraftIsAfkMethod != null || this.bigcraftAfkPlayersField != null) {
                plugin.getLogger().info("[AntiBoost] Hooked into Afk plugin (org.bigcraft.afk)");
            }
        } catch (Throwable ignored) {
            // Optional hook
        }
    }

    private void initEssentials() {
        try {
            Plugin ess = Bukkit.getPluginManager().getPlugin("Essentials");
            if (ess == null || !ess.isEnabled()) return;
            Method getUser = ess.getClass().getMethod("getUser", Player.class);
            Class<?> userClass = getUser.getReturnType();
            Method isAfk = userClass.getMethod("isAfk");
            this.essentialsPlugin = ess;
            this.essentialsGetUserMethod = getUser;
            this.essentialsUserIsAfkMethod = isAfk;
        } catch (Throwable ignored) {
            // Optional hook
        }
    }

    public boolean isExternallyAfk(Player player) {
        if (!initialized) {
            init();
        }
        if (checkBigcraftAfk(player)) return true;
        return checkEssentialsAfk(player);
    }

    private boolean checkBigcraftAfk(Player player) {
        if (bigcraftAfkService == null) return false;
        try {
            if (bigcraftIsAfkMethod != null) {
                Class<?> paramType = bigcraftIsAfkMethod.getParameterTypes()[0];
                Object arg = UUID.class.isAssignableFrom(paramType) ? player.getUniqueId() : player;
                Object res = bigcraftIsAfkMethod.invoke(bigcraftAfkService, arg);
                return Boolean.TRUE.equals(res);
            }
            if (bigcraftAfkPlayersField != null) {
                Object val = bigcraftAfkPlayersField.get(bigcraftAfkService);
                if (val instanceof Collection<?>) {
                    Collection<?> col = (Collection<?>) val;
                    return col.contains(player.getUniqueId()) || col.contains(player);
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean checkEssentialsAfk(Player player) {
        if (essentialsPlugin == null || essentialsGetUserMethod == null || essentialsUserIsAfkMethod == null) {
            return false;
        }
        try {
            Object user = essentialsGetUserMethod.invoke(essentialsPlugin, player);
            if (user == null) return false;
            return Boolean.TRUE.equals(essentialsUserIsAfkMethod.invoke(user));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
