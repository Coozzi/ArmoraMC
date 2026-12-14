package org.mcserver;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.mcserver.acceleration.NativeEngine;
import org.mcserver.diagnostics.PermissionTrace;

public final class MCServer extends Command {
    private final Server server;
    private final List<String> required;
    private final boolean diagnostics;

    private MCServer(Server server, YamlConfiguration config) {
        super("mcserver");
        setPermission("mcserver.admin");
        this.server = server;
        Object configuredRequired = config.get("plugins.required");
        if (configuredRequired == null && !config.contains("plugins.required")) {
            this.required = List.of();
        } else if (configuredRequired instanceof List<?> entries) {
            var names = new ArrayList<String>(entries.size());
            for (Object entry : entries) {
                if (!(entry instanceof String name) || name.isBlank())
                    throw new IllegalStateException("plugins.required must be a list of non-blank plugin names");
                names.add(name);
            }
            this.required = List.copyOf(names);
        } else {
            throw new IllegalStateException("plugins.required must be a list of non-blank plugin names");
        }
        diagnostics = config.getBoolean("plugins.diagnostics.enabled", true);
    }

    // Invoked after both plugin load phases and before normal service.
    public static void ready(Server server) {
        var config = new YamlConfiguration();
        File file = new File("mcserver.yml");
        if (file.exists()) {
            try {
                config.load(file);
            } catch (IOException | InvalidConfigurationException e) {
                throw new IllegalStateException("Invalid mcserver.yml", e);
            }
        }
        var controls = new MCServer(server, config);
        for (String name : controls.required) {
            var plugin = server.getPluginManager().getPlugin(name);
            if (plugin == null || !plugin.isEnabled())
                throw new IllegalStateException("ArmoraMC required plugin unavailable: " + name);
            server.getLogger().info("ArmoraMC enabled: " + plugin.getDescription().getFullName());
        }
        String raw = config.getString("native.mode", "OFF").toUpperCase(Locale.ROOT);
        // SnakeYAML may interpret unquoted OFF as boolean false.
        NativeEngine.Mode mode = NativeEngine.Mode.valueOf(raw.equals("FALSE") ? "OFF" : raw);
        if (Boolean.getBoolean("mcserver.forceJava") || !config.getBoolean("native.acceleration.palette-packing", true))
            mode = NativeEngine.Mode.OFF;
        if (mode == NativeEngine.Mode.NATIVE && !Boolean.getBoolean("mcserver.approved")) {
            server.getLogger().warning("ArmoraMC has no validated release approval, using Java");
            mode = NativeEngine.Mode.OFF;
        }
        String preferred = config.getString("native.simd.preferred", "neon");
        if ("neon".equals(preferred) && !"aarch64".equals(System.getProperty("os.arch"))
            && config.getBoolean("native.simd.scalar-fallback", true)) preferred = "scalar";
        Path library = Path.of(config.getString("native.library", "libmc_native.so"));
        NativeEngine.INSTANCE.start(mode, library, preferred, config.getInt("native.abi-version", 1));
        controls.setAliases(List.of("armoramc"));
        server.getCommandMap().register("mcserver", controls);
        server.getLogger().info("ArmoraMC ready " + NativeEngine.INSTANCE.status());
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (sender != server.getConsoleSender()) {
            sender.sendMessage("Local server console only");
            return true;
        }
        String action = String.join(" ", args).toLowerCase(Locale.ROOT);
        if ("native status".equals(action)) {
            sender.sendMessage(NativeEngine.INSTANCE.status());
            long[] ticks = server.getTickTimes().clone();
            Arrays.sort(ticks);
            if (ticks.length > 0) {
                sender.sendMessage("TPS=" + server.getTPS()[0]
                    + " tickP95Ms=" + ticks[(ticks.length * 95 - 1) / 100] / 1e6
                    + " tickP99Ms=" + ticks[(ticks.length * 99 - 1) / 100] / 1e6);
            }
        } else if ("doctor".equals(action)) {
            if (required.isEmpty()) {
                sender.sendMessage("No required plugins configured");
            } else {
                for (String name : required)
                    sender.sendMessage(name + " enabled=" + server.getPluginManager().isPluginEnabled(name));
            }
        } else if (diagnostics && args.length == 3 && action.startsWith("permission trace ")) {
            PermissionTrace.inspect(args[2]).forEach(sender::sendMessage);
        } else {
            sender.sendMessage("mcserver doctor | native status | permission trace <player|stop>");
        }
        return true;
    }
}
