package ru.nosmiworld.nosmichat;

import me.clip.placeholderapi.PlaceholderAPI;
import net.md_5.bungee.api.ChatColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class NosmiChat extends JavaPlugin implements Listener {
    private static final Pattern HEX = Pattern.compile("&#([A-Fa-f0-9]{6})|#([A-Fa-f0-9]{6})");
    private static final Pattern UNPARSED_PAPI = Pattern.compile("%[a-zA-Z0-9_]+%");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("(?:&[0-9a-fk-orA-FK-OR]|&#[A-Fa-f0-9]{6})*\\[(?:&[0-9a-fk-orA-FK-OR]|&#[A-Fa-f0-9]{6}|\\s)*\\]");
    private static final Pattern TIME_PATTERN = Pattern.compile("^(\\d+)([smhdSMHD])$");

    private final Map<String, Punishment> bans = new ConcurrentHashMap<>();
    private final Map<String, Punishment> mutes = new ConcurrentHashMap<>();
    private final Map<UUID, Long> bcCooldowns = new ConcurrentHashMap<>();

    // Анти-спам (кулдаун 3 сек) и анти-флуд (5 одинаковых сообщений -> автомут на 3 мин)
    private final Map<UUID, Long> chatCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, SpamTracker> spamTrackers = new ConcurrentHashMap<>();

    private File punishFile;
    private FileConfiguration punishConfig;

    private static class SpamTracker {
        String lastMessage;
        int count;

        SpamTracker(String lastMessage, int count) {
            this.lastMessage = lastMessage;
            this.count = count;
        }
    }

    private static class Punishment {
        final String staff;
        final String reason;
        final long expiresAt;

        Punishment(String staff, String reason, long expiresAt) {
            this.staff = staff;
            this.reason = reason;
            this.expiresAt = expiresAt;
        }

        boolean isExpired() {
            return expiresAt != -1 && System.currentTimeMillis() >= expiresAt;
        }
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadPunishments();
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        savePunishments();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        String name = cmd.getName().toLowerCase();

        if (name.equals("nosmichat")) {
            if (!sender.hasPermission("nosmichat.admin")) {
                sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
                return true;
            }
            reloadConfig();
            sender.sendMessage(color(getConfig().getString("messages.reloaded", "&aПерезагружено!")));
            return true;
        }

        if (name.equals("ban")) {
            if (!sender.hasPermission("nosmichat.ban")) {
                sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage(color(getConfig().getString("messages.ban-usage", "&cИспользование: /ban <ник> <причина> [время]")));
                return true;
            }
            handlePunish(sender, args, true);
            return true;
        }

        if (name.equals("unban")) {
            if (!sender.hasPermission("nosmichat.unban")) {
                sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
                return true;
            }
            if (args.length < 1) {
                sender.sendMessage(color(getConfig().getString("messages.unban-usage", "&cИспользование: /unban <ник>")));
                return true;
            }
            String target = args[0];
            if (bans.remove(target.toLowerCase()) == null) {
                sender.sendMessage(color(getConfig().getString("messages.not-banned", "&cИгрок не забанен.").replace("{player}", target)));
                return true;
            }
            savePunishments();
            String msg = getConfig().getString("messages.unban-broadcast", "")
                    .replace("{staff}", sender.getName())
                    .replace("{player}", target);
            broadcastMultiline(msg);
            return true;
        }

        if (name.equals("mute")) {
            if (!sender.hasPermission("nosmichat.mute")) {
                sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage(color(getConfig().getString("messages.mute-usage", "&cИспользование: /mute <ник> <причина> [время]")));
                return true;
            }
            handlePunish(sender, args, false);
            return true;
        }

        if (name.equals("unmute")) {
            if (!sender.hasPermission("nosmichat.unmute")) {
                sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
                return true;
            }
            if (args.length < 1) {
                sender.sendMessage(color(getConfig().getString("messages.unmute-usage", "&cИспользование: /unmute <ник>")));
                return true;
            }
            String target = args[0];
            if (mutes.remove(target.toLowerCase()) == null) {
                sender.sendMessage(color(getConfig().getString("messages.not-muted", "&cИгрок не в муте.").replace("{player}", target)));
                return true;
            }
            savePunishments();
            String msg = getConfig().getString("messages.unmute-broadcast", "")
                    .replace("{staff}", sender.getName())
                    .replace("{player}", target);
            broadcastMultiline(msg);
            return true;
        }

        if (name.equals("bc")) {
            if (!sender.hasPermission("nosmichat.bc")) {
                sender.sendMessage(color(getConfig().getString("messages.no-perm", "&cНет прав.")));
                return true;
            }
            if (args.length < 1) {
                sender.sendMessage(color(getConfig().getString("messages.bc-usage", "&cИспользование: /bc <сообщение>")));
                return true;
            }

            if (sender instanceof Player && !sender.hasPermission("nosmichat.bc.bypass")) {
                UUID uuid = ((Player) sender).getUniqueId();
                long cdMillis = getConfig().getLong("broadcast-cooldown", 210) * 1000L;
                long now = System.currentTimeMillis();
                if (bcCooldowns.containsKey(uuid)) {
                    long left = (bcCooldowns.get(uuid) + cdMillis) - now;
                    if (left > 0) {
                        sender.sendMessage(color(getConfig().getString("messages.bc-cooldown", "&cПодождите {time}")
                                .replace("{time}", formatDuration(left))));
                        return true;
                    }
                }
                bcCooldowns.put(uuid, now);
            }

            String text = String.join(" ", args);
            String formatted = getConfig().getString("messages.bc-format", "&6[Объявление] &f{message}")
                    .replace("{staff}", sender.getName())
                    .replace("{message}", text);
            broadcastMultiline(formatted);
            return true;
        }

        return false;
    }

    private void handlePunish(CommandSender sender, String[] args, boolean isBan) {
        String targetName = args[0];
        Player onlineTarget = Bukkit.getPlayerExact(targetName);
        if (onlineTarget != null) {
            targetName = onlineTarget.getName();
        }

        long durationMillis = -1;
        int reasonEndIndex = args.length;

        if (args.length >= 3) {
            long parsed = parseTime(args[args.length - 1]);
            if (parsed > 0) {
                durationMillis = parsed;
                reasonEndIndex = args.length - 1;
            }
        }

        String reason = String.join(" ", Arrays.copyOfRange(args, 1, reasonEndIndex));
        long expiresAt = durationMillis == -1 ? -1 : System.currentTimeMillis() + durationMillis;
        String durationStr = durationMillis == -1
                ? getConfig().getString("messages.permanent", "Навсегда")
                : formatDuration(durationMillis);

        Punishment p = new Punishment(sender.getName(), reason, expiresAt);

        if (isBan) {
            bans.put(targetName.toLowerCase(), p);
            savePunishments();

            String bc = getConfig().getString("messages.ban-broadcast", "")
                    .replace("{player}", targetName)
                    .replace("{staff}", sender.getName())
                    .replace("{reason}", reason)
                    .replace("{duration}", durationStr);
            broadcastMultiline(bc);

            if (onlineTarget != null) {
                String screen = color(getConfig().getString("messages.ban-screen", "&cВы забанены!")
                        .replace("{staff}", sender.getName())
                        .replace("{reason}", reason)
                        .replace("{duration}", durationStr));
                onlineTarget.kickPlayer(screen);
            }
} else {
mutes.put(targetName.toLowerCase(), p);
savePunishments();
String bc = getConfig().getString("messages.mute-broadcast", "")
.replace("{player}", targetName)
.replace("{staff}", sender.getName())
.replace("{reason}", reason)
.replace("{duration}", durationStr);
broadcastMultiline(bc);
}
}
@EventHandler(priority = EventPriority.HIGHEST)
public void onPreLogin(AsyncPlayerPreLoginEvent e) {
String key = e.getName().toLowerCase();
Punishment ban = bans.get(key);
if (ban == null) return;
if (ban.isExpired()) {
bans.remove(key);
savePunishments();
return;
}
String remaining = ban.expiresAt == -1
? getConfig().getString("messages.permanent", "Навсегда")
: formatDuration(ban.expiresAt - System.currentTimeMillis());
String screen = color(getConfig().getString("messages.ban-screen", "&cВы забанены!")
.replace("{staff}", ban.staff)
.replace("{reason}", ban.reason)
.replace("{duration}", remaining));
e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, screen);
}
@EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
public void onChat(AsyncPlayerChatEvent e) {
Player p = e.getPlayer();
String key = p.getName().toLowerCase();
Punishment mute = mutes.get(key);
if (mute != null) {
if (mute.isExpired()) {
mutes.remove(key);
savePunishments();
} else {
e.setCancelled(true);
String remaining = mute.expiresAt == -1
? getConfig().getString("messages.permanent", "Навсегда")
: formatDuration(mute.expiresAt - System.currentTimeMillis());
String warn = getConfig().getString("messages.muted-chat", "&cУ вас мут!")
.replace("{reason}", mute.reason)
.replace("{remaining}", remaining);
for (String line : warn.split("\n")) {
p.sendMessage(color(line));
}
return;
}
}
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
// Проверка кулдауна 3 секунды и авто-мут за 5 одинаковых сообщений подряд
if (!p.hasPermission("nosmichat.spam.bypass")) {
UUID uuid = p.getUniqueId();
long now = System.currentTimeMillis();
long cdMillis = getConfig().getLong("chat-cooldown", 3) * 1000L;
if (cdMillis > 0 && chatCooldowns.containsKey(uuid)) {
long left = (chatCooldowns.get(uuid) + cdMillis) - now;
if (left > 0) {
e.setCancelled(true);
double sec = Math.ceil(left / 100.0) / 10.0;
p.sendMessage(color(getConfig().getString("messages.chat-cooldown", "&cПодождите &e{time} сек. &cперед следующим сообщением!")
.replace("{time}", String.valueOf(sec))));
return;
}
}
chatCooldowns.put(uuid, now);
String normalized = raw.toLowerCase().trim();
int maxRepeats = getConfig().getInt("anti-flood.max-repeats", 5);
SpamTracker tracker = spamTrackers.get(uuid);
if (tracker != null && tracker.lastMessage.equals(normalized)) {
tracker.count++;
if (tracker.count >= maxRepeats) {
spamTrackers.remove(uuid);
e.setCancelled(true);
long muteMillis = getConfig().getLong("anti-flood.mute-seconds", 180) * 1000L;
String staffName = getConfig().getString("anti-flood.staff-name", "АнтиФлуд");
String reason = getConfig().getString("anti-flood.reason", "Флуд одинаковыми сообщениями");
String durationStr = formatDuration(muteMillis);
Punishment autoMute = new Punishment(staffName, reason, now + muteMillis);
mutes.put(key, autoMute);
savePunishments();
String bc = getConfig().getString("messages.mute-broadcast", "")
.replace("{player}", p.getName())
.replace("{staff}", staffName)
.replace("{reason}", reason)
.replace("{duration}", durationStr);
broadcastMultiline(bc);
return;
}
} else {
spamTrackers.put(uuid, new SpamTracker(normalized, 1));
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
String noOneMsg = getConfig().getString("messages.no-one-nearby", "");
if (noOneMsg != null && !noOneMsg.isEmpty()) {
p.sendMessage(color(noOneMsg));
}
}
}
Bukkit.getConsoleSender().sendMessage(finalMsg);
}
private void broadcastMultiline(String text) {
if (text == null || text.isEmpty()) return;
for (String line : text.split("\n")) {
String colored = color(line);
for (Player online : Bukkit.getOnlinePlayers()) {
online.sendMessage(colored);
}
Bukkit.getConsoleSender().sendMessage(colored);
}
}
private long parseTime(String input) {
Matcher m = TIME_PATTERN.matcher(input);
if (!m.matches()) return -1;
long val = Long.parseLong(m.group(1));
switch (m.group(2).toLowerCase()) {
case "s": return val * 1000L;
case "m": return val * 60_000L;
case "h": return val * 3_600_000L;
case "d": return val * 86_400_000L;
default: return -1;
}
}
private String formatDuration(long millis) {
if (millis <= 0) return "0с";
long seconds = millis / 1000;
long days = seconds / 86400;
seconds %= 86400;
long hours = seconds / 3600;
seconds %= 3600;
long minutes = seconds / 60;
seconds %= 60;
StringBuilder sb = new StringBuilder();
if (days > 0) sb.append(days).append("д ");
if (hours > 0) sb.append(hours).append("ч ");
if (minutes > 0) sb.append(minutes).append("м ");
if (seconds > 0 || sb.length() == 0) sb.append(seconds).append("с");
return sb.toString().trim();
}
private void loadPunishments() {
punishFile = new File(getDataFolder(), "punishments.yml");
if (!punishFile.exists()) {
try {
getDataFolder().mkdirs();
punishFile.createNewFile();
} catch (IOException ignored) {}
}
punishConfig = YamlConfiguration.loadConfiguration(punishFile);
if (punishConfig.isConfigurationSection("bans")) {
for (String key : punishConfig.getConfigurationSection("bans").getKeys(false)) {
String staff = punishConfig.getString("bans." + key + ".staff", "Console");
String reason = punishConfig.getString("bans." + key + ".reason", "Не указана");
long exp = punishConfig.getLong("bans." + key + ".expires", -1);
bans.put(key.toLowerCase(), new Punishment(staff, reason, exp));
}
}
if (punishConfig.isConfigurationSection("mutes")) {
for (String key : punishConfig.getConfigurationSection("mutes").getKeys(false)) {
String staff = punishConfig.getString("mutes." + key + ".staff", "Console");
String reason = punishConfig.getString("mutes." + key + ".reason", "Не указана");
long exp = punishConfig.getLong("mutes." + key + ".expires", -1);
mutes.put(key.toLowerCase(), new Punishment(staff, reason, exp));
}
}
}
private void savePunishments() {
if (punishConfig == null || punishFile == null) return;
punishConfig.set("bans", null);
punishConfig.set("mutes", null);
for (Map.Entry<String, Punishment> entry : bans.entrySet()) {
String path = "bans." + entry.getKey();
punishConfig.set(path + ".staff", entry.getValue().staff);
punishConfig.set(path + ".reason", entry.getValue().reason);
punishConfig.set(path + ".expires", entry.getValue().expiresAt);
}
for (Map.Entry<String, Punishment> entry : mutes.entrySet()) {
String path = "mutes." + entry.getKey();
punishConfig.set(path + ".staff", entry.getValue().staff);
punishConfig.set(path + ".reason", entry.getValue().reason);
punishConfig.set(path + ".expires", entry.getValue().expiresAt);
}
try {
punishConfig.save(punishFile);
} catch (IOException ignored) {}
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
