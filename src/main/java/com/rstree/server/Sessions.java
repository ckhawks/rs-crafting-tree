package com.rstree.server;

import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingRequestInfo;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.blockentity.craftingmonitor.ICraftingMonitor;
import com.refinedmods.refinedstorage.container.CraftingMonitorContainerMenu;
import com.rstree.data.Ingredient;
import com.rstree.data.SyncData;
import com.rstree.data.TreeNode;
import com.rstree.net.Net;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Players currently looking at a tree. A session lives only while the player still has an
 * RS crafting monitor menu open on the server; that menu is what ties them to a network and
 * what RS already range- and permission-checks.
 */
public final class Sessions {
    private static final class Session {
        UUID task;
        int inspect = -1;
    }

    private static final Map<UUID, Session> SESSIONS = new HashMap<>();

    private Sessions() {
    }

    public static void open(ServerPlayer player) {
        if (monitor(player) == null) {
            Net.sendTo(player, SyncData.closed());
            return;
        }
        Session s = new Session();
        SESSIONS.put(player.getUUID(), s);
        send(player, s);
    }

    public static void close(ServerPlayer player) {
        SESSIONS.remove(player.getUUID());
    }

    public static void select(ServerPlayer player, UUID task, int inspect) {
        Session s = SESSIONS.get(player.getUUID());
        if (s == null) {
            return;
        }
        s.task = task;
        s.inspect = inspect;
        send(player, s);
    }

    public static void cancel(ServerPlayer player, UUID task) {
        ICraftingMonitor monitor = monitor(player);
        if (monitor != null && SESSIONS.containsKey(player.getUUID())) {
            // Goes through RS so its own permission check applies.
            monitor.onCancelled(player, task);
        }
    }

    public static void tick(MinecraftServer server) {
        for (Map.Entry<UUID, Session> e : new ArrayList<>(SESSIONS.entrySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
            if (player == null) {
                SESSIONS.remove(e.getKey());
                continue;
            }
            send(player, e.getValue());
        }
    }

    public static void forget(UUID player) {
        SESSIONS.remove(player);
    }

    public static void clear() {
        SESSIONS.clear();
    }

    private static ICraftingMonitor monitor(ServerPlayer player) {
        if (player.containerMenu instanceof CraftingMonitorContainerMenu menu) {
            return menu.getCraftingMonitor();
        }
        return null;
    }

    private static void send(ServerPlayer player, Session s) {
        ICraftingMonitor monitor = monitor(player);
        if (monitor == null) {
            SESSIONS.remove(player.getUUID());
            Net.sendTo(player, SyncData.closed());
            return;
        }
        ICraftingManager manager = monitor.getCraftingManager();
        if (manager == null) {
            // Network is off or the wireless monitor is out of range; keep the session and show nothing.
            Net.sendTo(player, new SyncData(true, List.of(), null, List.of(), null));
            return;
        }

        List<ICraftingTask> tasks = new ArrayList<>(manager.getTasks());
        tasks.sort(Comparator.comparingLong(ICraftingTask::getStartTime));

        long now = System.currentTimeMillis();
        List<SyncData.TaskSummary> summaries = new ArrayList<>(tasks.size());
        ICraftingTask selected = null;
        for (ICraftingTask task : tasks) {
            summaries.add(new SyncData.TaskSummary(task.getId(), requested(task),
                    task.getCompletionPercentage(),
                    task.getStartTime() > 0 ? Math.max(0, now - task.getStartTime()) : 0));
            if (task.getId().equals(s.task)) {
                selected = task;
            }
        }
        if (selected == null && !tasks.isEmpty()) {
            selected = tasks.get(0);
            s.inspect = -1;
        }

        List<TreeNode> nodes = List.of();
        SyncData.MachineInfo machine = null;
        if (selected != null) {
            TreeBuilder.Snapshot snap = TaskSnapshots.get(selected, player.level());
            if (snap != null) {
                nodes = TreeBuilder.view(snap, selected);
                if (s.inspect >= 0) {
                    machine = TreeBuilder.machine(snap, s.inspect);
                }
            }
        }
        Net.sendTo(player, new SyncData(true, summaries, selected != null ? selected.getId() : null, nodes, machine));
    }

    private static Ingredient requested(ICraftingTask task) {
        ICraftingRequestInfo info = task.getRequested();
        ItemStack item = info.getItem();
        if (item != null && !item.isEmpty()) {
            return Ingredient.of(item, task.getQuantity());
        }
        if (info.getFluid() != null && !info.getFluid().isEmpty()) {
            return Ingredient.of(info.getFluid(), task.getQuantity());
        }
        return Ingredient.of(task.getPattern().getStack(), task.getQuantity());
    }
}
