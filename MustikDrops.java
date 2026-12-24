package me.mustik;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.TileState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class MustikDrops extends JavaPlugin implements Listener {

    private static final int SIZE = 27;
    private static final double CHANCE = 0.25;
    private final Map<String, Mystic> mystics = new LinkedHashMap<>();

    private static class Mystic {
        String name, world, original;
        int x, y, z;
        long interval, left;
        boolean active;
        ItemStack[] items = new ItemStack[SIZE];

        Block block() {
            World w = Bukkit.getWorld(world);
            return w == null ? null : w.getBlockAt(x, y, z);
        }
    }

    private static class Menu implements InventoryHolder {
        final Mystic mystic;
        Inventory inventory;

        Menu(Mystic mystic) { this.mystic = mystic; }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        load();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 20L);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu) {
                menu.mystic.items = copy(menu.inventory.getContents());
                p.closeInventory();
            }
        }
        save();
    }

    // ---------- команды ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Только для игроков.");
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            if (mystics.isEmpty()) msg(player, "Мистиков пока нет.");
            for (Mystic m : mystics.values()) {
                msg(player, m.name + " (" + m.world + " " + m.x + " " + m.y + " " + m.z + ") — "
                        + (m.active ? "заспавнен" : "через " + m.left + " сек."));
            }
            return true;
        }
        if (args.length < 2) return false;

        String sub = args[0].toLowerCase(Locale.ROOT);
        String name = args[1].toLowerCase(Locale.ROOT);
        if (sub.equals("create")) {
            create(player, name, args);
            return true;
        }

        Mystic m = mystics.get(name);
        if (m == null) {
            msg(player, "Нет такого мистика.");
            return true;
        }
        switch (sub) {
            case "edit" -> openMenu(player, m);
            case "spawn" -> {
                if (m.block() == null) msg(player, "Мир не загружен.");
                else if (m.active) msg(player, "Он уже заспавнен.");
                else if (isEditing(m) || isEmpty(m.items)) msg(player, "Меню открыто или в нём нет ресурсов.");
                else spawn(m);
            }
            case "delete" -> {
                if (isEditing(m)) msg(player, "Сначала закрой меню этого мистика.");
                else if (m.block() == null) msg(player, "Мир не загружен.");
                else {
                    if (m.active) despawn(m);
                    mystics.remove(name);
                    save();
                    msg(player, "Мистик удалён.");
                }
            }
            default -> { return false; }
        }
        return true;
    }

    private void create(Player player, String name, String[] args) {
        if (args.length != 3) {
            msg(player, "/mustik create <название> <время>, например 30s, 10m, 1h");
            return;
        }
        if (!name.matches("[\\p{L}\\p{N}_-]+") || mystics.containsKey(name)) {
            msg(player, "Название занято или содержит лишние символы.");
            return;
        }
        long seconds = parseTime(args[2]);
        if (seconds <= 0) {
            msg(player, "Неверное время. Примеры: 30s, 10m, 1h");
            return;
        }
        Block b = player.getTargetBlockExact(6);
        if (b == null || !b.getType().isOccluding() || b.getState() instanceof TileState) {
            msg(player, "Смотри на обычный целый блок (камень, дерево и т.п.).");
            return;
        }
        for (Mystic other : mystics.values()) {
            if (other.world.equals(b.getWorld().getName()) && other.y == b.getY()
                    && Math.abs(other.x - b.getX()) + Math.abs(other.z - b.getZ()) <= 1) {
                msg(player, "Здесь или вплотную уже есть мистик.");
                return;
            }
        }
        Mystic m = new Mystic();
        m.name = name;
        m.world = b.getWorld().getName();
        m.x = b.getX();
        m.y = b.getY();
        m.z = b.getZ();
        m.original = b.getBlockData().getAsString();
        m.interval = m.left = seconds;
        mystics.put(name, m);
        save();
        openMenu(player, m);
    }

    private long parseTime(String s) {
        if (!s.matches("\\d{1,6}[smh]?")) return -1;
        char last = s.charAt(s.length() - 1);
        long n = Long.parseLong(Character.isDigit(last) ? s : s.substring(0, s.length() - 1));
        return last == 'h' ? n * 3600 : last == 'm' ? n * 60 : n;
    }

    // ---------- меню ----------

    private void openMenu(Player player, Mystic m) {
        if (isEditing(m)) {
            msg(player, "Это меню уже кто-то редактирует.");
            return;
        }
        Menu menu = new Menu(m);
        menu.inventory = Bukkit.createInventory(menu, SIZE, Component.text("Ресурсы: " + m.name));
        menu.inventory.setContents(copy(m.items));
        player.openInventory(menu.inventory);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu menu)) return;
        menu.mystic.items = copy(menu.inventory.getContents());
        menu.mystic.left = menu.mystic.interval;
        save();
        msg((Player) e.getPlayer(), "Ресурсы сохранены.");
    }

    private boolean isEditing(Mystic m) {
        return Bukkit.getOnlinePlayers().stream().anyMatch(p ->
                p.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu && menu.mystic == m);
    }

    // ---------- спавн ----------

    private void tick() {
        for (Mystic m : mystics.values()) {
            Block b = m.block();
            if (b == null) continue;
            if (m.active) {
                if (!b.getWorld().isChunkLoaded(m.x >> 4, m.z >> 4)) continue;
                if (!(b.getState(false) instanceof Chest chest)) {
                    m.active = false;
                    m.left = m.interval;
                    save();
                } else if (chest.getBlockInventory().isEmpty() && chest.getBlockInventory().getViewers().isEmpty()) {
                    despawn(m);
                }
            } else if (!isEmpty(m.items) && !isEditing(m) && --m.left <= 0) {
                spawn(m);
            }
        }
    }

    private void spawn(Mystic m) {
        Block b = m.block();
        b.setType(Material.CHEST, false);
        ((Chest) b.getState(false)).getBlockInventory().setContents(roll(m.items));
        m.active = true;
        save();
        Bukkit.broadcast(Component.text("Мистик «" + m.name + "» появился! Координаты: "
                + m.x + " " + m.y + " " + m.z, NamedTextColor.LIGHT_PURPLE));
    }

    // каждый предмет выпадает с шансом CHANCE, но хотя бы один будет всегда
    private ItemStack[] roll(ItemStack[] items) {
        ItemStack[] result = new ItemStack[SIZE];
        List<Integer> filled = new ArrayList<>();
        boolean any = false;
        for (int i = 0; i < SIZE; i++) {
            if (items[i] == null || items[i].getType().isAir()) continue;
            filled.add(i);
            if (ThreadLocalRandom.current().nextDouble() < CHANCE) {
                result[i] = items[i].clone();
                any = true;
            }
        }
        if (!any) {
            int i = filled.get(ThreadLocalRandom.current().nextInt(filled.size()));
            result[i] = items[i].clone();
        }
        return result;
    }

    private void despawn(Mystic m) {
        Block b = m.block();
        if (b.getState(false) instanceof Chest chest) chest.getBlockInventory().clear();
        b.setBlockData(Bukkit.createBlockData(m.original), false);
        m.active = false;
        m.left = m.interval;
        save();
    }

    // ---------- защита ----------

    private boolean isMystic(Block b) {
        return mystics.values().stream().anyMatch(m -> m.x == b.getX() && m.y == b.getY()
                && m.z == b.getZ() && m.world.equals(b.getWorld().getName()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (isMystic(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (!e.getBlock().getType().name().endsWith("CHEST")) return;
        for (BlockFace face : List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            if (isMystic(e.getBlock().getRelative(face))) e.setCancelled(true);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK || b == null) return;
        // незаспавненный мистик не должен открываться как обычный сундук
        if (b.getType() == Material.CHEST && mystics.values().stream().anyMatch(m -> !m.active
                && m.x == b.getX() && m.y == b.getY() && m.z == b.getZ()
                && m.world.equals(b.getWorld().getName()))) e.setCancelled(true);
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::isMystic); }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::isMystic); }

    @EventHandler(ignoreCancelled = true)
    public void onPistonPush(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isMystic)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonPull(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isMystic)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        if (isMystic(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent e) {
        for (Inventory inv : List.of(e.getSource(), e.getDestination())) {
            if (inv.getLocation() != null && isMystic(inv.getLocation().getBlock())) e.setCancelled(true);
        }
    }

    // ---------- сохранение ----------

    private void load() {
        ConfigurationSection all = getConfig().getConfigurationSection("mystics");
        if (all == null) return;
        for (String name : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(name);
            Mystic m = new Mystic();
            m.name = name;
            m.world = s.getString("world");
            m.original = s.getString("original");
            m.x = s.getInt("x");
            m.y = s.getInt("y");
            m.z = s.getInt("z");
            m.interval = s.getLong("interval");
            m.left = s.getLong("left");
            m.active = s.getBoolean("active");
            List<?> list = s.getList("items", List.of());
            for (int i = 0; i < Math.min(SIZE, list.size()); i++) {
                if (list.get(i) instanceof ItemStack item) m.items[i] = item;
            }
            mystics.put(name, m);
        }
    }

    private void save() {
        getConfig().set("mystics", null);
        for (Mystic m : mystics.values()) {
            ConfigurationSection s = getConfig().createSection("mystics." + m.name);
            s.set("world", m.world);
            s.set("original", m.original);
            s.set("x", m.x);
            s.set("y", m.y);
            s.set("z", m.z);
            s.set("interval", m.interval);
            s.set("left", m.left);
            s.set("active", m.active);
            s.set("items", Arrays.asList(m.items));
        }
        saveConfig();
    }

    private static ItemStack[] copy(ItemStack[] items) {
        return Arrays.stream(items).map(i -> i == null ? null : i.clone()).toArray(ItemStack[]::new);
    }

    private static boolean isEmpty(ItemStack[] items) {
        return Arrays.stream(items).allMatch(i -> i == null || i.getType().isAir());
    }

    private void msg(Player p, String text) {
        p.sendMessage(Component.text("[Mustik] " + text, NamedTextColor.YELLOW));
    }
}
