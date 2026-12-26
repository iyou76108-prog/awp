package ru.example.awp;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import io.papermc.paper.event.player.PlayerStopUsingItemEvent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class AWPPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private NamespacedKey weaponKey;
    private NamespacedKey ammoKey;
    private NamespacedKey customWeaponKey;
    private final Map<UUID, Long> nextShotAt = new HashMap<>();
    private final Map<UUID, Integer> deferredAmmo = new HashMap<>();
    private final Map<UUID, Integer> deferredAmmoSlot = new HashMap<>();
    private final Map<UUID, BukkitTask> reloadTasks = new HashMap<>();
    private final Set<UUID> reloading = new HashSet<>();
    private final Set<UUID> scopedPlayers = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        migrateConfig();
        weaponKey = new NamespacedKey(this, "weapon");
        ammoKey = new NamespacedKey(this, "ammo");
        customWeaponKey = new NamespacedKey(this, "custom_weapon");
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("awp") != null) {
            getCommand("awp").setExecutor(this);
            getCommand("awp").setTabCompleter(this);
        }
        getLogger().info("AWP | Olive Drab enabled.");
    }

    @Override
    public void onDisable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            flushDeferredAmmo(player);
        }
        reloadTasks.values().forEach(BukkitTask::cancel);
        reloadTasks.clear();
        reloading.clear();
        deferredAmmo.clear();
        deferredAmmoSlot.clear();
        scopedPlayers.clear();
    }

    private void migrateConfig() {
        int configVersion = getConfig().getInt("config-version", 1);
        if (configVersion < 2) {
            // Migrate existing servers from the old short-range / high-damage defaults.
            getConfig().set("range", 500.0);
            getConfig().set("body-damage", 14.0);
            getConfig().set("headshot-damage", 16.0);
            getConfig().set("hitbox-radius", 0.14);
            getConfig().set("headshot-height-ratio", 0.78);
            getLogger().info("AWP config migrated to version 2 (500-block range, 7-8 hearts).");
        }
        getConfig().set("config-version", 2);
        saveConfig();
    }

    private boolean isAwp(ItemStack item) {
        if (item == null || item.getType() != Material.SPYGLASS || !item.hasItemMeta()) return false;
        Byte marker = item.getItemMeta().getPersistentDataContainer().get(weaponKey, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    private int ammo(ItemStack item) {
        if (!isAwp(item)) return 0;
        Integer value = item.getItemMeta().getPersistentDataContainer().get(ammoKey, PersistentDataType.INTEGER);
        return value == null ? getConfig().getInt("magazine-size", 5) : value;
    }

    private boolean isAimingWithAwp(Player player) {
        UUID id = player.getUniqueId();
        boolean activeSpyglass = player.hasActiveItem()
                && player.getActiveItemHand() == EquipmentSlot.HAND
                && isAwp(player.getActiveItem());
        return isAwp(player.getInventory().getItemInMainHand())
                && (scopedPlayers.contains(id) || activeSpyglass);
    }

    private int currentAmmo(Player player, ItemStack item) {
        UUID id = player.getUniqueId();
        Integer pending = deferredAmmo.get(id);
        Integer pendingSlot = deferredAmmoSlot.get(id);
        if (pending != null && pendingSlot != null
                && pendingSlot == player.getInventory().getHeldItemSlot()
                && isAwp(item)) {
            return pending;
        }
        return ammo(item);
    }

    private void consumeAmmo(Player player, ItemStack held, int newAmount) {
        UUID id = player.getUniqueId();
        if (isAimingWithAwp(player)) {
            // Do not replace or mutate the active spyglass stack while scoped:
            // doing so can terminate vanilla item use and close the zoom.
            deferredAmmo.put(id, Math.max(0, newAmount));
            deferredAmmoSlot.put(id, player.getInventory().getHeldItemSlot());
            player.sendActionBar(Component.text(
                    "AWP · " + Math.max(0, newAmount) + "/" + getConfig().getInt("magazine-size", 5),
                    NamedTextColor.GRAY));
            return;
        }
        player.getInventory().setItemInMainHand(setAmmo(held, newAmount));
    }

    private void flushDeferredAmmo(Player player) {
        UUID id = player.getUniqueId();
        Integer amount = deferredAmmo.remove(id);
        Integer slot = deferredAmmoSlot.remove(id);
        if (amount == null || slot == null) return;

        if (slot >= 0 && slot < player.getInventory().getStorageContents().length) {
            ItemStack item = player.getInventory().getItem(slot);
            if (isAwp(item)) {
                player.getInventory().setItem(slot, setAmmo(item, amount));
                return;
            }
        }

        ItemStack mainHand = player.getInventory().getItemInMainHand();
        if (isAwp(mainHand)) {
            player.getInventory().setItemInMainHand(setAmmo(mainHand, amount));
        }
    }

    private ItemStack setAmmo(ItemStack item, int amount) {
        if (!isAwp(item)) return item;
        ItemMeta meta = item.getItemMeta();
        int safeAmount = Math.max(0, amount);
        meta.getPersistentDataContainer().set(ammoKey, PersistentDataType.INTEGER, safeAmount);
        meta.lore(List.of(
                Component.text("Магазин: " + safeAmount + "/" + getConfig().getInt("magazine-size", 5), NamedTextColor.GRAY),
                Component.text("ПКМ — держать прицел", NamedTextColor.DARK_GRAY),
                Component.text("F — выстрел в прицеле", NamedTextColor.DARK_GRAY),
                Component.text("ЛКМ — выстрел без прицела", NamedTextColor.DARK_GRAY),
                Component.text("F без прицела — перезарядка", NamedTextColor.DARK_GRAY)
        ));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createAwp() {
        ItemStack item = new ItemStack(Material.SPYGLASS);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("awp", "awp"));
        meta.setDisplayName(ChatColor.GREEN + "AWP | Olive Drab");
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(weaponKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return setAmmo(item, getConfig().getInt("magazine-size", 5));
    }

    /**
     * Creates one of the Hoplite-inspired visual items using the public item-model IDs
     * defined by vred's companion resource pack. The resource pack itself stays separate.
     */
    private ItemStack createHopliteWeapon(String weaponId) {
        return switch (weaponId) {
            case "sonic_crossbow" -> createCustomWeapon(
                    Material.CROSSBOW, "sonic_crossbow", "Sonic Crossbow");
            case "poseidon_trident" -> createCustomWeapon(
                    Material.NETHERITE_SWORD, "poseidon_trident", "Poseidon Trident");
            default -> throw new IllegalArgumentException("Unknown Hoplite weapon: " + weaponId);
        };
    }

    private ItemStack createCustomWeapon(Material material, String modelId, String displayName) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("vred_hoplite", "item/" + modelId));
        meta.setDisplayName(ChatColor.GOLD + displayName);
        meta.setMaxStackSize(1);
        meta.setUnbreakable(true);
        meta.getPersistentDataContainer().set(customWeaponKey, PersistentDataType.STRING, modelId);
        item.setItemMeta(meta);
        return item;
    }

    private String normalizeGiveType(String input) {
        return switch (input.toLowerCase(java.util.Locale.ROOT)) {
            case "awp", "sniper" -> "awp";
            case "sonic", "crossbow", "sonic_crossbow" -> "sonic_crossbow";
            case "poseidon", "trident", "poseidon_trident" -> "poseidon_trident";
            default -> null;
        };
    }

    private int parseGiveAmount(String value) {
        try {
            return Math.max(1, Math.min(16, Integer.parseInt(value)));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;

        Player player = event.getPlayer();
        if (!isAwp(player.getInventory().getItemInMainHand())) return;

        if (!player.hasPermission("awp.use")) {
            player.sendActionBar(Component.text("У тебя нет прав использовать AWP.", NamedTextColor.RED));
            event.setCancelled(true);
            return;
        }

        // Right mouse button keeps the vanilla spyglass use active for optical zoom.
        if (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            scopedPlayers.add(player.getUniqueId());
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.ALLOW);
            player.sendActionBar(Component.text("ПРИЦЕЛ · F — ВЫСТРЕЛ", NamedTextColor.GOLD));
            return;
        }

        // Normal left-click fires when not scoped. During vanilla spyglass use,
        // the client sends no left-click packet; use F for a scoped shot instead.
        if (event.getAction() == Action.LEFT_CLICK_AIR || event.getAction() == Action.LEFT_CLICK_BLOCK) {
            event.setCancelled(true);
            shoot(player);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (!isAwp(player.getInventory().getItemInMainHand())) return;

        // F is a reliable server-visible input even while vanilla spyglass use is active.
        event.setCancelled(true);
        if (isAimingWithAwp(player)) {
            shoot(player);
        } else {
            reload(player);
        }
    }

    @EventHandler
    public void onStopUsingItem(PlayerStopUsingItemEvent event) {
        if (!isAwp(event.getItem())) return;
        Player player = event.getPlayer();
        scopedPlayers.remove(player.getUniqueId());
        Bukkit.getScheduler().runTask(this, () -> flushDeferredAmmo(player));
    }

    @EventHandler(ignoreCancelled = true)
    public void onChangeHeldSlot(PlayerItemHeldEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        scopedPlayers.remove(id);

        Integer pendingSlot = deferredAmmoSlot.get(id);
        if (pendingSlot == null || pendingSlot != event.getPreviousSlot()) return;
        Bukkit.getScheduler().runTask(this, () -> flushDeferredAmmo(player));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        flushDeferredAmmo(player);

        UUID id = player.getUniqueId();
        nextShotAt.remove(id);
        reloading.remove(id);
        deferredAmmo.remove(id);
        deferredAmmoSlot.remove(id);
        scopedPlayers.remove(id);
        BukkitTask task = reloadTasks.remove(id);
        if (task != null) task.cancel();
    }

    private void shoot(Player player) {
        UUID id = player.getUniqueId();
        if (reloading.contains(id)) {
            player.sendActionBar(Component.text("Перезарядка...", NamedTextColor.YELLOW));
            return;
        }
        long now = System.currentTimeMillis();
        long ready = nextShotAt.getOrDefault(id, 0L);
        if (now < ready) {
            long left = Math.max(1L, (ready - now + 999L) / 1000L);
            player.sendActionBar(Component.text("Затвор: " + left + " сек.", NamedTextColor.GRAY));
            return;
        }

        ItemStack held = player.getInventory().getItemInMainHand();
        int currentAmmo = currentAmmo(player, held);
        if (currentAmmo <= 0) {
            player.sendActionBar(Component.text("Магазин пуст! Нажми F для перезарядки.", NamedTextColor.RED));
            player.playSound(player.getLocation(), Sound.BLOCK_DISPENSER_FAIL, 0.6f, 0.8f);
            return;
        }
        consumeAmmo(player, held, currentAmmo - 1);
        nextShotAt.put(id, now + getConfig().getLong("shot-cooldown-ms", 1600L));

        Location eye = player.getEyeLocation();
        Vector direction = eye.getDirection().normalize();
        World world = player.getWorld();
        double range = Math.min(500.0, Math.max(1.0, getConfig().getDouble("range", 500.0)));
        double raySize = getConfig().getDouble("hitbox-radius", 0.18);
        Location muzzle = eye.clone().add(direction.clone().multiply(0.72));
        // Bright muzzle flash, sparks and a short smoke puff.
        world.spawnParticle(Particle.FLAME, muzzle, 10, 0.045, 0.045, 0.045, 0.015);
        world.spawnParticle(Particle.SMOKE, muzzle, 12, 0.07, 0.07, 0.07, 0.025);
        world.spawnParticle(Particle.CRIT, muzzle, 18, 0.055, 0.055, 0.055, 0.22);
        world.playSound(muzzle, Sound.ITEM_CROSSBOW_SHOOT, 3.0f, 0.48f);
        world.playSound(muzzle, Sound.ENTITY_GENERIC_EXPLODE, 1.3f, 1.05f);

        RayTraceResult blockHit = world.rayTraceBlocks(eye, direction, range, FluidCollisionMode.NEVER, true);
        RayTraceResult entityHit = world.rayTraceEntities(eye, direction, range, raySize,
                entity -> entity instanceof LivingEntity living && living != player && living.isValid());
        double blockDistance = blockHit == null ? Double.MAX_VALUE : eye.toVector().distance(blockHit.getHitPosition());
        double entityDistance = entityHit == null ? Double.MAX_VALUE : eye.toVector().distance(entityHit.getHitPosition());
        Location end;

        if (entityHit != null && entityDistance <= blockDistance) {
            Entity hit = entityHit.getHitEntity();
            end = entityHit.getHitPosition().toLocation(world);
            if (hit instanceof LivingEntity target) {
                boolean headshot = isHeadshot(target, end.getY());
                if (!(target instanceof Player) || getConfig().getBoolean("allow-player-damage", true)) {
                    double lowDamage = getConfig().getDouble("body-damage", 14.0);
                    double highDamage = getConfig().getDouble("headshot-damage", 16.0);
                    double precision = calculatePrecision(target, eye.toVector(), direction, raySize);
                    double damage = lowDamage + (highDamage - lowDamage) * precision;
                    if (headshot) damage = highDamage;
                    damage = Math.max(0.0, damage);

                    target.damage(damage, player);
                    world.spawnParticle(Particle.DAMAGE_INDICATOR, end, 10, 0.18, 0.18, 0.18, 0.08);
                    world.spawnParticle(Particle.CRIT, end, 16, 0.22, 0.22, 0.22, 0.18);
                    world.spawnParticle(Particle.SMOKE, end, 5, 0.12, 0.12, 0.12, 0.02);
                    world.playSound(end, Sound.ENTITY_ARROW_HIT_PLAYER, 0.9f, headshot ? 0.68f : 1.05f);

                    double hearts = Math.round((damage / 2.0) * 10.0) / 10.0;
                    String result = headshot ? "HEADSHOT" : "ПОПАДАНИЕ";
                    player.sendActionBar(Component.text(result + " · " + hearts + " ♥",
                            headshot ? NamedTextColor.GOLD : NamedTextColor.GREEN));
                } else {
                    player.sendActionBar(Component.text("Попадание (PvP отключено)", NamedTextColor.GRAY));
                }
            }
        } else if (blockHit != null) {
            end = blockHit.getHitPosition().toLocation(world);
            world.spawnParticle(Particle.BLOCK, end, 20, 0.14, 0.14, 0.14, 0.08, blockHit.getHitBlock().getBlockData());
            world.spawnParticle(Particle.CRIT, end, 10, 0.12, 0.12, 0.12, 0.16);
            world.spawnParticle(Particle.SMOKE, end, 7, 0.1, 0.1, 0.1, 0.025);
            world.playSound(end, Sound.BLOCK_STONE_HIT, 0.85f, 1.25f);
        } else {
            end = eye.clone().add(direction.clone().multiply(range));
        }
        spawnTracer(world, muzzle, end);
    }

    private boolean isHeadshot(LivingEntity target, double hitY) {
        BoundingBox box = target.getBoundingBox();
        double height = box.getMaxY() - box.getMinY();
        return hitY >= box.getMinY() + height * getConfig().getDouble("headshot-height-ratio", 0.78);
    }

    private double calculatePrecision(LivingEntity target, Vector origin, Vector direction, double raySize) {
        BoundingBox box = target.getBoundingBox();
        Vector center = box.getCenter();
        Vector toCenter = center.clone().subtract(origin);
        double alongRay = Math.max(0.0, toCenter.dot(direction));
        Vector nearestPoint = origin.clone().add(direction.clone().multiply(alongRay));
        double distanceFromCenter = center.distance(nearestPoint);
        double targetRadius = Math.max(box.getMaxX() - box.getMinX(), box.getMaxZ() - box.getMinZ()) * 0.5 + raySize;
        double normalized = Math.min(1.0, distanceFromCenter / Math.max(0.01, targetRadius));
        return 1.0 - normalized;
    }

    private void spawnTracer(World world, Location start, Location end) {
        Vector delta = end.toVector().subtract(start.toVector());
        double distance = delta.length();
        if (distance < 0.1) return;
        Vector step = delta.normalize();
        int samples = Math.min(120, Math.max(4, (int) Math.ceil(distance / 4.0)));
        for (int i = 1; i <= samples; i++) {
            Location point = start.clone().add(step.clone().multiply(distance * i / samples));
            world.spawnParticle(Particle.CRIT, point, 1, 0, 0, 0, 0.08);
            if (i % 5 == 0) {
                world.spawnParticle(Particle.SMOKE, point, 1, 0.015, 0.015, 0.015, 0.005);
            }
        }
    }

    private void reload(Player player) {
        UUID id = player.getUniqueId();
        if (reloading.contains(id)) {
            player.sendActionBar(Component.text("Уже перезаряжается...", NamedTextColor.YELLOW));
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (!isAwp(held)) return;
        int maxAmmo = getConfig().getInt("magazine-size", 5);
        if (currentAmmo(player, held) >= maxAmmo) {
            player.sendActionBar(Component.text("Магазин уже полный.", NamedTextColor.GRAY));
            return;
        }
        reloading.add(id);
        player.playSound(player.getLocation(), Sound.ITEM_CROSSBOW_LOADING_START, 0.8f, 0.8f);
        player.sendActionBar(Component.text("Перезарядка AWP...", NamedTextColor.YELLOW));
        long ticks = Math.max(1L, getConfig().getLong("reload-time-ms", 2800L) / 50L);
        BukkitTask task = Bukkit.getScheduler().runTaskLater(this, () -> {
            reloading.remove(id);
            reloadTasks.remove(id);
            Player online = Bukkit.getPlayer(id);
            if (online == null) return;
            int slot = findAwpSlot(online.getInventory());
            if (slot < 0) {
                online.sendActionBar(Component.text("AWP не найдена в инвентаре.", NamedTextColor.RED));
                return;
            }
            deferredAmmo.remove(id);
            deferredAmmoSlot.remove(id);
            ItemStack gun = slot == 40 ? online.getInventory().getItemInOffHand() : online.getInventory().getItem(slot);
            ItemStack loaded = setAmmo(gun, maxAmmo);
            if (slot == 40) online.getInventory().setItemInOffHand(loaded);
            else online.getInventory().setItem(slot, loaded);
            online.playSound(online.getLocation(), Sound.ITEM_CROSSBOW_LOADING_END, 0.8f, 1.0f);
            online.sendActionBar(Component.text("AWP перезаряжена: " + maxAmmo + "/" + maxAmmo, NamedTextColor.GREEN));
        }, ticks);
        reloadTasks.put(id, task);
    }

    private int findAwpSlot(PlayerInventory inventory) {
        ItemStack[] contents = inventory.getStorageContents();
        for (int i = 0; i < contents.length; i++) if (isAwp(contents[i])) return i;
        return isAwp(inventory.getItemInOffHand()) ? 40 : -1;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage(ChatColor.GOLD + "AWP | Olive Drab — команды:");
            sender.sendMessage(ChatColor.YELLOW + "/awp give <игрок> [awp|sonic_crossbow|poseidon_trident] [кол-во]" + ChatColor.GRAY + " — выдать предмет");
            sender.sendMessage(ChatColor.YELLOW + "/awp reload" + ChatColor.GRAY + " — перезарядить AWP в руке");
            sender.sendMessage(ChatColor.GRAY + "Для Hoplite-моделей нужен отдельный ресурс-пак vred's Hoplite Weapons RP 0.2.2.");
            return true;
        }
        if (args[0].equalsIgnoreCase("give")) {
            if (!sender.hasPermission("awp.give")) {
                sender.sendMessage(ChatColor.RED + "Нет прав: awp.give");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage(ChatColor.RED + "Использование: /awp give <игрок> [awp|sonic_crossbow|poseidon_trident] [кол-во]");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + "Игрок не найден или не в сети.");
                return true;
            }

            // Preserve the old syntax: /awp give <player> <amount>.
            String weaponId = "awp";
            int amount = 1;
            if (args.length >= 3) {
                int legacyAmount = parseGiveAmount(args[2]);
                if (legacyAmount > 0) {
                    amount = legacyAmount;
                } else {
                    weaponId = normalizeGiveType(args[2]);
                    if (weaponId == null) {
                        sender.sendMessage(ChatColor.RED + "Неизвестный предмет. Доступно: awp, sonic_crossbow, poseidon_trident.");
                        return true;
                    }
                }
            }
            if (args.length >= 4) {
                amount = parseGiveAmount(args[3]);
                if (amount < 1) {
                    sender.sendMessage(ChatColor.RED + "Количество должно быть числом от 1 до 16.");
                    return true;
                }
            }

            for (int i = 0; i < amount; i++) {
                ItemStack given = weaponId.equals("awp") ? createAwp() : createHopliteWeapon(weaponId);
                Map<Integer, ItemStack> overflow = target.getInventory().addItem(given);
                overflow.values().forEach(extra -> target.getWorld().dropItemNaturally(target.getLocation(), extra));
            }

            String displayName = switch (weaponId) {
                case "sonic_crossbow" -> "Sonic Crossbow";
                case "poseidon_trident" -> "Poseidon Trident";
                default -> "AWP | Olive Drab";
            };
            sender.sendMessage(ChatColor.GREEN + "Выдано " + amount + " шт. " + displayName + " игроку " + target.getName() + ".");
            target.sendMessage(ChatColor.GREEN + "Ты получил: " + displayName + "!");
            if (!weaponId.equals("awp")) {
                target.sendMessage(ChatColor.GRAY + "Для 3D-модели включи vred's Hoplite Weapons RP 0.2.2 вместе с AWP Resource Pack.");
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("Эту команду может выполнить только игрок.");
                return true;
            }
            if (!isAwp(player.getInventory().getItemInMainHand())) {
                player.sendMessage(ChatColor.RED + "Возьми AWP в основную руку.");
                return true;
            }
            reload(player);
            return true;
        }
        sender.sendMessage(ChatColor.RED + "Неизвестная подкоманда. Используй /awp help.");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("give", "reload", "help");
        if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            List<String> names = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) names.add(online.getName());
            return names;
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            return List.of("awp", "sonic_crossbow", "poseidon_trident", "1", "2", "3", "5");
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("give")) return List.of("1", "2", "3", "5");
        return List.of();
    }
}
