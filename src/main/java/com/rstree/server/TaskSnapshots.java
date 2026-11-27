package com.rstree.server;

import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.rstree.RsTree;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * RS drops a node from a task as soon as all of its crafts finish, so the live task only
 * ever holds the unfinished part of the tree. We freeze the full structure the first time
 * we see a task and keep it until the task disappears, which lets finished steps stay on
 * screen as DONE instead of vanishing.
 */
public final class TaskSnapshots {
    private static final Map<UUID, TreeBuilder.Snapshot> CACHE = new HashMap<>();
    private static boolean scanFailed;

    private TaskSnapshots() {
    }

    public static void scan(MinecraftServer server) {
        if (scanFailed) {
            return;
        }
        try {
            Set<UUID> live = new HashSet<>();
            for (ServerLevel level : server.getAllLevels()) {
                for (INetwork network : API.instance().getNetworkManager(level).all()) {
                    ICraftingManager manager = network.getCraftingManager();
                    if (manager == null) {
                        continue;
                    }
                    for (ICraftingTask task : manager.getTasks()) {
                        live.add(task.getId());
                        get(task, network.getLevel() != null ? network.getLevel() : level);
                    }
                }
            }
            CACHE.keySet().retainAll(live);
        } catch (RuntimeException e) {
            // Never take the server down over a viewer. Snapshots then only happen when someone opens the tree.
            scanFailed = true;
            RsTree.LOG.error("Task scan failed; finished steps of tasks may not show until reopened", e);
        }
    }

    /** Null when the task is not a v6 crafting task we know how to read. */
    public static TreeBuilder.Snapshot get(ICraftingTask task, Level level) {
        TreeBuilder.Snapshot snap = CACHE.get(task.getId());
        if (snap == null) {
            snap = TreeBuilder.snapshot(task, level);
            if (snap != null) {
                CACHE.put(task.getId(), snap);
            }
        }
        return snap;
    }

    public static void clear() {
        CACHE.clear();
        scanFailed = false;
    }
}
