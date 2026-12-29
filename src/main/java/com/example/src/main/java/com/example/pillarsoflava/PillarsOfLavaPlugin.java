package com.example.pillarsoflava;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

public class PillarsOfLavaPlugin extends JavaPlugin implements Listener {

    private enum GameState { LOBBY, COUNTDOWN, ACTIVE, ENDING }

    private static final int ARENA_RADIUS = 24;
    private static final int PILLAR_RADIUS = 14;
    private static final int BASE_Y = 64;
    private static final int PILLAR_HEIGHT = 18;
    private static final int MAX_LAVA_Y = BASE_Y + PILLAR_HEIGHT + 12;
    private static final int LOOT_INTERVAL_SECONDS = 5;
    private static final int LAVA_INTERVAL_SECONDS = 3;

    private static final List<Material> LOOT_POOL = List.of(
            Material.SNOWBALL, Material.EGG, Material.ENDER_PEARL, Material.WIND_CHARGE,
            Material.COBBLESTONE, Material.OAK_PLANKS, Material.WATER_BUCKET,
            Material.BOW, Material.ARROW, Material.SHIELD, Material.TNT,
            Material.FLINT_AND_STEEL, Material.GOLDEN_APPLE, Material.FISHING_ROD
    );

    private final Random random = new Random();
    private final Set<UUID> alivePlayers = new HashSet<>();
    private final Map<UUID, Integer> matchWins = new HashMap<>();
    private final List<Location> placedPillarBlocks = new ArrayList<>();

    private GameState state = GameState.LOBBY;
    private int currentRound = 0;
    private int totalRounds = 3;
    private int countdownSeconds = 10;
    private int currentLavaY = BASE_Y - 1;
    private int lootTimer = LOOT_INTERVAL_SECONDS;
    private int lavaTimer = LAVA_INTERVAL_SECONDS;

    private BukkitTask tickTask;
    private BukkitTask roundTransitionTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        startHudLoop();
        getLogger().info("PillarsOfLava enabled!");
    }

    @Override
    public void onDisable() {
        if (tickTask != null) tickTask.cancel();
        if (roundTransitionTask != null) roundTransitionTask.cancel();
        resetArena();
        clearScoreboards();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("pillarsoflava")) return false;
        if (args.length == 0) {
            sender.sendMessage("Usage: /pillarsoflava <start [rounds]|stop|reset|setlobby>");
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "start" -> {
                int rounds = 3;
                if (args.length >= 2) {
                    try {
                        rounds = Integer.parseInt(args[1]);
                    } catch (NumberFormatException ignored) {
                        sender.sendMessage("Rounds must be a number.");
                        return true;
                    }
                }
                startMatch(sender, rounds);
            }
            case "stop" -> stopMatch(true);
            case "reset" -> {
                resetArena();
                sender.sendMessage("Arena reset.");
            }
            case "setlobby" -> {
                if (sender instanceof Player player) setLobby(player);
                else sender.sendMessage("Only players can set the lobby.");
            }
            default -> sender.sendMessage("Usage: /pillarsoflava <start [rounds]|stop|reset|setlobby>");
        }
        return true;
    }

    private void setLobby(Player player) {
        Location loc = player.getLocation();
        FileConfiguration cfg = getConfig();
        cfg.set("lobby.world", loc.getWorld().getName());
        cfg.set("lobby.x", loc.getX());
        cfg.set("lobby.y", loc.getY());
        cfg.set("lobby.z", loc.getZ());
        saveConfig();
        player.sendMessage("Lobby location saved.");
    }

    private Location getLobbyLocation() {
        FileConfiguration cfg = getConfig();
        String worldName = cfg.getString("lobby.world");
        World world = (worldName != null) ? Bukkit.getWorld(worldName) : Bukkit.getWorlds().getFirst();
        if (world == null) world = Bukkit.getWorlds().getFirst();
        return new Location(
                world,
                cfg.getDouble("lobby.x", 0.5),
                cfg.getDouble("lobby.y", 80.0),
                cfg.getDouble("lobby.z", 0.5)
        );
    }

    private void startMatch(CommandSender sender, int rounds) {
        if (state == GameState.ACTIVE || state == GameState.COUNTDOWN) {
            sender.sendMessage("A match is already in progress.");
            return;
        }
        if (Bukkit.getOnlinePlayers().size() < 2) {
            sender.sendMessage("Need at least 2 online players to start.");
            return;
        }
        this.totalRounds = Math.max(1, rounds);
        this.currentRound = 0;
        this.matchWins.clear();
        beginCountdown();
    }

    private void beginCountdown() {
        state = GameState.COUNTDOWN;
        countdownSeconds = 10;
        teleportAllToLobby();
        Bukkit.broadcastMessage("Match starting in 10 seconds...");
    }

    private void beginRound() {
        currentRound++;
        resetArena();

        World world = Bukkit.getWorlds().getFirst();
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        alivePlayers.clear();
        currentLavaY = BASE_Y - 1;
        lootTimer = LOOT_INTERVAL_SECONDS;
        lavaTimer = LAVA_INTERVAL_SECONDS;

        int count = players.size();
        for (int i = 0; i < count; i++) {
            double angle = (2 * Math.PI * i) / count;
            int px = (int) Math.round(Math.cos(angle) * PILLAR_RADIUS);
            int pz = (int) Math.round(Math.sin(angle) * PILLAR_RADIUS);
            buildPillar(world, px, pz, BASE_Y, BASE_Y + PILLAR_HEIGHT);

            Player player = players.get(i);
            alivePlayers.add(player.getUniqueId());
            player.getInventory().clear();
            player.setHealth(20.0);
            player.setFoodLevel(20);
            player.setGameMode(GameMode.SURVIVAL);
            player.teleport(new Location(world, px + 0.5, BASE_Y + PILLAR_HEIGHT + 1.0, pz + 0.5));
        }

        state = GameState.ACTIVE;
        Bukkit.broadcastMessage("Round " + currentRound + "/" + totalRounds + " started!");
    }

    private void startHudLoop() {
        tickTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (state == GameState.COUNTDOWN) {
                if (Bukkit.getOnlinePlayers().size() < 2) {
                    state = GameState.LOBBY;
                    Bukkit.broadcastMessage("Countdown cancelled: not enough players.");
                } else if (--countdownSeconds <= 0) {
                    beginRound();
                }
            } else if (state == GameState.ACTIVE) {
                if (--lootTimer <= 0) {
                    lootTimer = LOOT_INTERVAL_SECONDS;
                    giveRandomLoot();
                }
                if (--lavaTimer <= 0) {
                    lavaTimer = LAVA_INTERVAL_SECONDS;
                    advanceLava();
                }
            }
            updateScoreboards();
        }, 20L, 20L);
    }

    private void giveRandomLoot() {
        for (UUID id : alivePlayers) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline() && p.getGameMode() == GameMode.SURVIVAL) {
                Material mat = LOOT_POOL.get(random.nextInt(LOOT_POOL.size()));
                p.getInventory().addItem(new ItemStack(mat, 1));
            }
        }
    }

    private void advanceLava() {
        World world = Bukkit.getWorlds().getFirst();
        currentLavaY++;
        if (currentLavaY > MAX_LAVA_Y) {
            finishRound(null);
            return;
        }
        fillLavaLayer(world, currentLavaY);
    }

    private void checkRoundWinner() {
        if (state == GameState.ACTIVE && alivePlayers.size() <= 1) {
            finishRound(alivePlayers.stream().findFirst().orElse(null));
        }
    }

    private void finishRound(UUID winnerId) {
        state = GameState.ENDING;
        alivePlayers.clear();

        if (winnerId != null) {
            matchWins.merge(winnerId, 1, Integer::sum);
            Player winner = Bukkit.getPlayer(winnerId);
            Bukkit.broadcastMessage((winner != null ? winner.getName() : "Unknown") + " won Round " + currentRound + "!");
        } else {
            Bukkit.broadcastMessage("Round " + currentRound + " ended in a draw.");
        }

        roundTransitionTask = Bukkit.getScheduler().runTaskLater(this, () -> {
            resetArena();
            if (currentRound < totalRounds && Bukkit.getOnlinePlayers().size() >= 2) {
                beginCountdown();
            } else {
                announceChampion();
                returnToLobby();
            }
        }, 20L * 5);
    }

    private void announceChampion() {
        if (matchWins.isEmpty()) return;
        Map.Entry<UUID, Integer> top = matchWins.entrySet().stream()
                .max(Comparator.comparingInt(Map.Entry::getValue))
                .orElse(null);
        if (top != null) {
            Player champion = Bukkit.getPlayer(top.getKey());
            Bukkit.broadcastMessage("Match Champion: " + (champion != null ? champion.getName() : "Unknown") + " (" + top.getValue() + " wins)!");
        }
    }

    private void returnToLobby() {
        state = GameState.LOBBY;
        alivePlayers.clear();
        resetArena();
        teleportAllToLobby();
    }

    private void teleportAllToLobby() {
        Location lobby = getLobbyLocation();
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.getInventory().clear();
            p.setGameMode(GameMode.ADVENTURE);
            p.teleport(lobby);
        }
    }

    private void stopMatch(boolean announce) {
        if (roundTransitionTask != null) {
            roundTransitionTask.cancel();
            roundTransitionTask = null;
        }
        returnToLobby();
        if (announce) Bukkit.broadcastMessage("Match stopped; returned to lobby.");
    }

    private void buildPillar(World world, int x, int z, int minY, int maxY) {
        for (int y = minY; y <= maxY; y++) {
            Location loc = new Location(world, x, y, z);
            loc.getBlock().setType((y == maxY) ? Material.BEDROCK : Material.STONE_BRICKS, false);
            placedPillarBlocks.add(loc);
        }
    }

    private void fillLavaLayer(World world, int y) {
        for (int x = -ARENA_RADIUS; x <= ARENA_RADIUS; x++) {
            for (int z = -ARENA_RADIUS; z <= ARENA_RADIUS; z++) {
                var block = world.getBlockAt(x, y, z);
                if (block.getType().isAir() || block.isLiquid()) {
                    block.setType(Material.LAVA, false);
                }
            }
        }
    }

    private void resetArena() {
        World world = Bukkit.getWorlds().getFirst();
        for (int y = BASE_Y - 1; y <= MAX_LAVA_Y; y++) {
            for (int x = -ARENA_RADIUS; x <= ARENA_RADIUS; x++) {
                for (int z = -ARENA_RADIUS; z <= ARENA_RADIUS; z++) {
                    var block = world.getBlockAt(x, y, z);
                    if (block.getType() == Material.LAVA) block.setType(Material.AIR, false);
                }
            }
        }
        for (Location loc : placedPillarBlocks) loc.getBlock().setType(Material.AIR, false);
        placedPillarBlocks.clear();
    }

    private void updateScoreboards() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            Scoreboard board = Bukkit.getScoreboardManager().getNewScoreboard();
            Objective obj = board.registerNewObjective("pol_board", Criteria.DUMMY, ChatColor.GOLD + "" + ChatColor.BOLD + "PILLARS OF LAVA");
            obj.setDisplaySlot(DisplaySlot.SIDEBAR);

            List<String> lines = switch (state) {
                case LOBBY -> List.of(
                        ChatColor.GRAY + "State: " + ChatColor.YELLOW + "Waiting",
                        ChatColor.GRAY + "Players: " + ChatColor.WHITE + Bukkit.getOnlinePlayers().size(),
                        ChatColor.GRAY + "Rounds: " + ChatColor.WHITE + totalRounds
                );
                case COUNTDOWN -> List.of(
                        ChatColor.GRAY + "State: " + ChatColor.AQUA + "Starting",
                        ChatColor.GRAY + "Round: " + ChatColor.WHITE + currentRound + "/" + totalRounds,
                        ChatColor.GRAY + "Launch in: " + ChatColor.GOLD + countdownSeconds + "s"
                );
                case ACTIVE -> List.of(
                        ChatColor.GRAY + "Round: " + ChatColor.WHITE + currentRound + "/" + totalRounds,
                        ChatColor.GRAY + "Alive: " + ChatColor.GREEN + alivePlayers.size(),
                        ChatColor.GRAY + "Lava Y: " + ChatColor.RED + currentLavaY,
                        ChatColor.GRAY + "Next Item: " + ChatColor.YELLOW + lootTimer + "s"
                );
                case ENDING -> List.of(
                        ChatColor.GRAY + "State: " + ChatColor.LIGHT_PURPLE + "Round Over",
                        ChatColor.GRAY + "Round: " + ChatColor.WHITE + currentRound + "/" + totalRounds
                );
            };

            int score = lines.size();
            for (String line : lines) obj.getScore(line).setScore(score--);
            player.setScoreboard(board);
        }
    }

    private void clearScoreboards() {
        Scoreboard main = Bukkit.getScoreboardManager().getMainScoreboard();
        for (Player player : Bukkit.getOnlinePlayers()) player.setScoreboard(main);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (state == GameState.LOBBY || state == GameState.COUNTDOWN) {
            Player p = event.getPlayer();
            p.getInventory().clear();
            p.setGameMode(GameMode.ADVENTURE);
            p.teleport(getLobbyLocation());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (alivePlayers.remove(event.getPlayer().getUniqueId())) checkRoundWinner();
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (state != GameState.ACTIVE) return;
        if (!alivePlayers.remove(event.getEntity().getUniqueId())) return;
        event.getEntity().setGameMode(GameMode.SPECTATOR);
        checkRoundWinner();
    }
}
