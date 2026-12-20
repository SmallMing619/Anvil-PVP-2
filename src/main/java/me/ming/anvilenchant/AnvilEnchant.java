package me.ming.anvilenchant;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AnvilEnchant extends JavaPlugin implements Listener, CommandExecutor {

    static final int ITEM_SLOT = 4;
    static final int[] SLOTS = {
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43};

    static class Gui implements InventoryHolder {
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    final Map<UUID, Long> combat = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("anvilench").setExecutor(this);
    }

    @Override
    public void onDisable() {
        for (Player p : new ArrayList<>(Bukkit.getOnlinePlayers())) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Gui) p.closeInventory();
        }
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length == 1 && a[0].equalsIgnoreCase("reload") && s.hasPermission("anvilenchant.admin")) {
            reloadConfig();
            s.sendMessage(Component.text("設定已重新載入", NamedTextColor.GREEN));
            return true;
        }
        if (!(s instanceof Player p)) return true;
        if (!p.hasPermission("anvilenchant.use")) {
            p.sendMessage(Component.text("你沒有權限", NamedTextColor.RED));
            return true;
        }
        open(p);
        return true;
    }

    // ---------- 戰鬥紀錄 ----------

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player damager = null;
        if (e.getDamager() instanceof Player d) damager = d;
        else if (e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player d) damager = d;
        if (damager == null) return;
        long now = System.currentTimeMillis();
        combat.put(victim.getUniqueId(), now);
        combat.put(damager.getUniqueId(), now);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        combat.remove(e.getPlayer().getUniqueId());
    }

    boolean inCombat(Player p) {
        int sec = getConfig().getInt("combat-block-seconds", 10);
        if (sec <= 0) return false;
        Long t = combat.get(p.getUniqueId());
        return t != null && System.currentTimeMillis() - t < sec * 1000L;
    }

    // ---------- 開啟介面 ----------

    @EventHandler
    public void onAnvil(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND) return;
        Block b = e.getClickedBlock();
        if (b == null || !Tag.ANVIL.isTagged(b.getType())) return;
        Player p = e.getPlayer();
        if (p.isSneaking() || !p.hasPermission("anvilenchant.use")) return;
        e.setCancelled(true);
        open(p);
    }

    boolean worldAllowed(Player p) {
        List<String> worlds = getConfig().getStringList("enabled-worlds");
        return worlds.isEmpty() || worlds.contains(p.getWorld().getName());
    }

    void open(Player p) {
        if (!worldAllowed(p)) {
            p.sendMessage(Component.text("這個世界不能使用附魔介面", NamedTextColor.RED));
            return;
        }
        if (inCombat(p)) {
            p.sendMessage(Component.text("戰鬥中無法使用附魔介面", NamedTextColor.RED));
            return;
        }
        Gui holder = new Gui();
        holder.inv = Bukkit.createInventory(holder, 54, Component.text("鐵砧附魔"));
        render(holder.inv);
        p.openInventory(holder.inv);
    }

    // ---------- 附魔邏輯 ----------

    boolean banned(Enchantment e) {
        return getConfig().getStringList("blacklist").contains(e.getKey().getKey());
    }

    int maxLevel(Enchantment e) {
        int vanilla = e.getMaxLevel();
        int cap = getConfig().getBoolean("allow-exceed-max", false)
                ? getConfig().getInt("exceed-max-level", 10) : vanilla;
        int custom = getConfig().getInt("max-levels." + e.getKey().getKey(), cap);
        return Math.min(cap, custom);
    }

    int cost(int nextLevel) {
        return nextLevel * getConfig().getInt("cost-per-level", 3);
    }

    record Entry(Enchantment e, Component lock) {}

    /** 列出這個物品能附的所有附魔；lock 不為 null 代表目前不能升級（但仍顯示）。 */
    List<Entry> entries(ItemStack item) {
        List<Entry> list = new ArrayList<>();
        if (item == null || item.getType().isAir() || item.getAmount() > 1
                || item.getType() == Material.ENCHANTED_BOOK || item.getType() == Material.BOOK) return list;
        for (Enchantment e : RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)) {
            if (!e.canEnchantItem(item)) continue;
            Component lock = null;
            if (banned(e)) {
                lock = Component.text("此附魔已被禁用");
            } else if (item.getEnchantmentLevel(e) == 0) {
                for (Enchantment have : item.getEnchantments().keySet()) {
                    if (have.conflictsWith(e)) {
                        lock = Component.text("與 ")
                                .append(Component.translatable(have.translationKey()))
                                .append(Component.text(" 衝突"));
                        break;
                    }
                }
            }
            list.add(new Entry(e, lock));
        }
        list.sort(Comparator.comparing(en -> en.e().getKey().getKey()));
        return list;
    }

    Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    void render(Inventory inv) {
        ItemStack pane = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        pane.editMeta(m -> m.displayName(Component.text(" ")));
        ItemStack item = inv.getItem(ITEM_SLOT);
        for (int i = 0; i < 54; i++) if (i != ITEM_SLOT) inv.setItem(i, pane);
        for (int s : SLOTS) inv.setItem(s, null);

        if (item == null || item.getType().isAir()) {
            ItemStack tip = new ItemStack(Material.PAPER);
            tip.editMeta(m -> m.displayName(line("把要附魔的物品放到上方格子", NamedTextColor.YELLOW)));
            inv.setItem(22, tip);
            return;
        }

        List<Entry> list = entries(item);
        if (list.isEmpty()) {
            ItemStack tip = new ItemStack(Material.BARRIER);
            tip.editMeta(m -> m.displayName(line(item.getAmount() > 1
                    ? "一次只能放一個物品" : "這個物品沒有可附的魔", NamedTextColor.RED)));
            inv.setItem(22, tip);
            return;
        }

        for (int i = 0; i < list.size() && i < SLOTS.length; i++) {
            Entry en = list.get(i);
            Enchantment e = en.e();
            int cur = item.getEnchantmentLevel(e);
            int max = maxLevel(e);
            boolean locked = en.lock() != null;
            ItemStack icon = new ItemStack(locked ? Material.BOOK : Material.ENCHANTED_BOOK);
            icon.editMeta(m -> {
                m.displayName(Component.translatable(e.translationKey(),
                        locked ? NamedTextColor.GRAY : NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
                List<Component> lore = new ArrayList<>();
                lore.add(line("目前等級: " + cur + " / " + max, NamedTextColor.GRAY));
                if (locked) {
                    lore.add(en.lock().color(NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
                    lore.add(line("無法附魔", NamedTextColor.DARK_RED));
                } else if (cur >= max) {
                    lore.add(line("已滿級", NamedTextColor.GREEN));
                } else {
                    lore.add(line("左鍵: 升到 " + (cur + 1) + " 級（花費 " + cost(cur + 1) + " 經驗等級）",
                            NamedTextColor.YELLOW));
                }
                if (cur > 0) {
                    lore.add(line("右鍵: 降到 " + (cur - 1) + " 級", NamedTextColor.RED));
                }
                m.lore(lore);
            });
            inv.setItem(SLOTS[i], icon);
        }
    }

    boolean combatCheck(Player p) {
        if (!inCombat(p)) return false;
        p.sendMessage(Component.text("戰鬥中無法附魔", NamedTextColor.RED));
        p.closeInventory();
        return true;
    }

    void upgrade(Player p, Inventory inv, int idx) {
        if (combatCheck(p)) return;
        ItemStack item = inv.getItem(ITEM_SLOT);
        if (item == null) return;
        List<Entry> list = entries(item);
        if (idx >= list.size()) return;
        Entry en = list.get(idx);
        Enchantment e = en.e();
        if (en.lock() != null) {
            p.sendMessage(Component.text("這個附魔現在不能附：", NamedTextColor.RED).append(en.lock()));
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }
        int cur = item.getEnchantmentLevel(e);
        if (cur >= maxLevel(e)) {
            p.sendMessage(Component.text("已經滿級了", NamedTextColor.RED));
            return;
        }
        int cost = cost(cur + 1);
        boolean free = p.getGameMode() == GameMode.CREATIVE;
        if (!free && p.getLevel() < cost) {
            p.sendMessage(Component.text("經驗等級不足，需要 " + cost + " 級", NamedTextColor.RED));
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 1f, 1f);
            return;
        }
        if (!free) p.setLevel(p.getLevel() - cost);
        ItemStack n = item.clone();
        n.addUnsafeEnchantment(e, cur + 1);
        inv.setItem(ITEM_SLOT, n);
        p.playSound(p.getLocation(), Sound.BLOCK_ENCHANTMENT_TABLE_USE, 1f, 1f);
    }

    void downgrade(Player p, Inventory inv, int idx) {
        if (combatCheck(p)) return;
        ItemStack item = inv.getItem(ITEM_SLOT);
        if (item == null) return;
        List<Entry> list = entries(item);
        if (idx >= list.size()) return;
        Enchantment e = list.get(idx).e();
        int cur = item.getEnchantmentLevel(e);
        if (cur <= 0) return;
        ItemStack n = item.clone();
        if (cur == 1) n.removeEnchantment(e);
        else n.addUnsafeEnchantment(e, cur - 1);
        inv.setItem(ITEM_SLOT, n);

        int pct = getConfig().getInt("refund-percent", 0);
        if (pct > 0 && p.getGameMode() != GameMode.CREATIVE) {
            int refund = cost(cur) * pct / 100;
            if (refund > 0) p.giveExpLevels(refund);
        }
        p.playSound(p.getLocation(), Sound.BLOCK_GRINDSTONE_USE, 0.6f, 1f);
    }

    void giveBack(Player p, ItemStack it) {
        Map<Integer, ItemStack> left = p.getInventory().addItem(it);
        for (ItemStack r : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), r);
    }

    // ---------- 介面事件 ----------

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Gui)) return;
        Player p = (Player) e.getWhoClicked();

        if (e.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            e.setCancelled(true);
            return;
        }

        Inventory clicked = e.getClickedInventory();
        if (clicked == null) return;

        if (clicked.equals(top)) {
            int raw = e.getSlot();
            if (raw != ITEM_SLOT) {
                e.setCancelled(true);
                int idx = -1;
                for (int i = 0; i < SLOTS.length; i++) if (SLOTS[i] == raw) idx = i;
                if (idx >= 0) {
                    if (e.getClick().isRightClick()) downgrade(p, top, idx);
                    else if (e.getClick().isLeftClick()) upgrade(p, top, idx);
                }
                Bukkit.getScheduler().runTask(this, () -> render(top));
                return;
            }
            if (e.getClick().isShiftClick()) {
                e.setCancelled(true);
                ItemStack it = top.getItem(ITEM_SLOT);
                if (it != null) {
                    top.setItem(ITEM_SLOT, null);
                    giveBack(p, it);
                }
            }
        } else if (e.isShiftClick()) {
            e.setCancelled(true);
            ItemStack cur = e.getCurrentItem();
            if (cur != null && !cur.getType().isAir() && top.getItem(ITEM_SLOT) == null) {
                top.setItem(ITEM_SLOT, cur.clone());
                e.setCurrentItem(null);
            }
        }
        Bukkit.getScheduler().runTask(this, () -> render(top));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Gui)) return;
        for (int raw : e.getRawSlots()) {
            if (raw < 54 && raw != ITEM_SLOT) { e.setCancelled(true); return; }
        }
        Bukkit.getScheduler().runTask(this, () -> render(top));
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Gui)) return;
        ItemStack it = e.getInventory().getItem(ITEM_SLOT);
        if (it != null && !it.getType().isAir()) {
            e.getInventory().setItem(ITEM_SLOT, null);
            giveBack((Player) e.getPlayer(), it);
        }
    }
}
