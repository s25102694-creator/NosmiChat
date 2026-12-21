package ru.nosmiworld.nosmichat;

import me.clip.placeholderapi.PlaceholderAPI;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NosmiChat extends JavaPlugin implements Listener {
    private static final Pattern HEX = Pattern.compile("&#([A-Fa-f0-9]{6})|#([A-Fa-f0-9]{6})");
    private static final Pattern UNPARSED_PAPI = Pattern.compile("%[a-zA-Z0-9_]+%");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("(?:&[0-9a-fk-orA-FK-OR]|&#[A-Fa-f0-9]{6})*\\[(?:&[0-9a-fk-orA-FK-OR]|&#[A-Fa-f0-9]{6}|\\s)*\\]");

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("nosmichat.admin")) {
            sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
            return true;
        }
        reloadConfig();
        sender.sendMessage(color(getConfig().getString("messages.reloaded", "&aПерезагружено!")));
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        String raw = e.getMessage();
        String sym = getConfig().getString("global-symbol", "!");
        boolean isGlobal = raw.startsWith(sym);

        if (isGlobal) {
            raw = raw.substring(sym.length()).trim();
            if (raw.isEmpty()) {
                p.sendMessage(color(getConfig().getString("messages.empty-global", "&cВведите сообщение!")));
                e.setCancelled(true);
                return;
            }
        }

        String template = getConfig().getString(isGlobal ? "global-format" : "local-format");
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            template = PlaceholderAPI.setPlaceholders(p, template);
        }
        template = UNPARSED_PAPI.matcher(template).replaceAll("");
        template = EMPTY_BRACKETS.matcher(template).replaceAll("");
        template = template.replaceAll(" {2,}", " ").trim();

        String safeMsg = p.hasPermission("nosmichat.color") ? color(raw) : raw;
        String finalMsg = color(template.replace("{player}", p.getName())).replace("{message}", safeMsg);

        e.setCancelled(true);
        if (isGlobal) {
            for (Player online : Bukkit.getOnlinePlayers()) {
                online.sendMessage(finalMsg);
            }
        } else {
            double radius = getConfig().getDouble("local-radius", 200.0);
            double maxDistSq = radius * radius;
            int heard = 0;
            for (Player other : p.getWorld().getPlayers()) {
                if (other.getLocation().distanceSquared(p.getLocation()) <= maxDistSq) {
                    other.sendMessage(finalMsg);
                    if (!other.equals(p)) heard++;
                }
            }
            if (heard == 0) {
                p.sendMessage(color(getConfig().getString("messages.no-one-nearby", "")));
            }
        }
        Bukkit.getConsoleSender().sendMessage(finalMsg);
    }

    private String color(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = HEX.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String hex = m.group(1) != null ? m.group(1) : m.group(2);
            m.appendReplacement(sb, ChatColor.of("#" + hex).toString());
        }
        m.appendTail(sb);
        return ChatColor.translateAlternateColorCodes('&', sb.toString());
    }
}
