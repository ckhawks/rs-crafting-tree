package com.rstree.data;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Everything the tree screen shows, sent server to client a few times a second. */
public final class SyncData {
    public record TaskSummary(UUID id, Ingredient requested, int percent, long elapsedMs) {
    }

    /** Contents of the inventory a crafter pushes into. */
    public record MachineInfo(int nodeId, Component blockName, List<ItemStack> slots, List<Ingredient> tanks) {
    }

    /** False when the server closed the session (monitor closed, out of range, network gone). */
    public final boolean open;
    public final List<TaskSummary> tasks;
    /** Null when there are no tasks. */
    public final UUID selected;
    /** Empty when nothing is selected or the task could not be read. */
    public final List<TreeNode> nodes;
    /** Null unless the client asked to inspect a node that has a machine. */
    public final MachineInfo machine;

    public SyncData(boolean open, List<TaskSummary> tasks, UUID selected, List<TreeNode> nodes, MachineInfo machine) {
        this.open = open;
        this.tasks = tasks;
        this.selected = selected;
        this.nodes = nodes;
        this.machine = machine;
    }

    public static SyncData closed() {
        return new SyncData(false, List.of(), null, List.of(), null);
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeBoolean(open);
        buf.writeVarInt(tasks.size());
        for (TaskSummary t : tasks) {
            buf.writeUUID(t.id());
            t.requested().write(buf);
            buf.writeVarInt(t.percent());
            buf.writeVarLong(t.elapsedMs());
        }
        buf.writeBoolean(selected != null);
        if (selected != null) {
            buf.writeUUID(selected);
        }
        buf.writeVarInt(nodes.size());
        for (TreeNode n : nodes) {
            n.write(buf);
        }
        buf.writeBoolean(machine != null);
        if (machine != null) {
            buf.writeVarInt(machine.nodeId());
            buf.writeComponent(machine.blockName());
            buf.writeVarInt(machine.slots().size());
            for (ItemStack s : machine.slots()) {
                buf.writeItem(s);
            }
            buf.writeVarInt(machine.tanks().size());
            for (Ingredient t : machine.tanks()) {
                t.write(buf);
            }
        }
    }

    public static SyncData read(FriendlyByteBuf buf) {
        boolean open = buf.readBoolean();
        int taskCount = buf.readVarInt();
        List<TaskSummary> tasks = new ArrayList<>(taskCount);
        for (int i = 0; i < taskCount; i++) {
            tasks.add(new TaskSummary(buf.readUUID(), Ingredient.read(buf), buf.readVarInt(), buf.readVarLong()));
        }
        UUID selected = buf.readBoolean() ? buf.readUUID() : null;
        int nodeCount = buf.readVarInt();
        List<TreeNode> nodes = new ArrayList<>(nodeCount);
        for (int i = 0; i < nodeCount; i++) {
            nodes.add(TreeNode.read(buf));
        }
        MachineInfo machine = null;
        if (buf.readBoolean()) {
            int nodeId = buf.readVarInt();
            Component name = buf.readComponent();
            int slotCount = buf.readVarInt();
            List<ItemStack> slots = new ArrayList<>(slotCount);
            for (int i = 0; i < slotCount; i++) {
                slots.add(buf.readItem());
            }
            int tankCount = buf.readVarInt();
            List<Ingredient> tanks = new ArrayList<>(tankCount);
            for (int i = 0; i < tankCount; i++) {
                tanks.add(Ingredient.read(buf));
            }
            machine = new MachineInfo(nodeId, name, slots, tanks);
        }
        return new SyncData(open, tasks, selected, nodes, machine);
    }
}
