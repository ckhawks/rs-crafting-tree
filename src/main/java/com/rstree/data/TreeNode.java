package com.rstree.data;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * One box in the tree. Structure fields are fixed for the life of a task; status fields
 * are refreshed on every sync.
 */
public final class TreeNode {
    public enum Kind {
        /** A crafting-table pattern; RS crafts it internally. */
        CRAFTING,
        /** A processing pattern; inputs go into a machine next to a crafter. */
        PROCESSING,
        /** No pattern makes this; it comes out of storage. */
        STORAGE
    }

    public record Edge(int childId, Ingredient perCraft, long total) {
    }

    public final int id;
    public final Kind kind;
    public final boolean root;
    /** Primary output; amount is the total this node produces over the whole task. */
    public final Ingredient output;
    /** Every output of one craft, byproducts included. */
    public final List<Ingredient> outputsPerCraft;
    public final int totalCrafts;
    public final List<Edge> inputs;

    /** Crafter name, or null for storage leaves. */
    public final Component crafterName;
    /** Block the crafter faces, or empty when nothing is there / crafting patterns. */
    public final ItemStack machineIcon;
    public final Component machineName;
    public final BlockPos crafterPos;

    public NodeStatus status;
    public int craftsRemaining;
    public int inMachine;

    public TreeNode(int id, Kind kind, boolean root, Ingredient output, List<Ingredient> outputsPerCraft, int totalCrafts,
                    List<Edge> inputs, Component crafterName, ItemStack machineIcon, Component machineName, BlockPos crafterPos) {
        this.id = id;
        this.kind = kind;
        this.root = root;
        this.output = output;
        this.outputsPerCraft = outputsPerCraft;
        this.totalCrafts = totalCrafts;
        this.inputs = inputs;
        this.crafterName = crafterName;
        this.machineIcon = machineIcon;
        this.machineName = machineName;
        this.crafterPos = crafterPos;
        this.status = kind == Kind.STORAGE ? NodeStatus.STORAGE : NodeStatus.TODO;
        this.craftsRemaining = totalCrafts;
    }

    /**
     * Copy with fresh status. The server hands the copy to the network layer, which in
     * singleplayer passes the object straight to the client thread without encoding it.
     */
    public TreeNode withStatus(NodeStatus newStatus, int newRemaining, int newInMachine) {
        TreeNode n = new TreeNode(id, kind, root, output, outputsPerCraft, totalCrafts, inputs, crafterName, machineIcon, machineName, crafterPos);
        n.status = newStatus;
        n.craftsRemaining = newRemaining;
        n.inMachine = newInMachine;
        return n;
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeVarInt(id);
        buf.writeEnum(kind);
        buf.writeBoolean(root);
        output.write(buf);
        buf.writeVarInt(outputsPerCraft.size());
        for (Ingredient o : outputsPerCraft) {
            o.write(buf);
        }
        buf.writeVarInt(totalCrafts);
        buf.writeVarInt(inputs.size());
        for (Edge e : inputs) {
            buf.writeVarInt(e.childId());
            e.perCraft().write(buf);
            buf.writeVarLong(e.total());
        }
        buf.writeBoolean(crafterName != null);
        if (crafterName != null) {
            buf.writeComponent(crafterName);
            buf.writeItem(machineIcon);
            buf.writeComponent(machineName);
            buf.writeBlockPos(crafterPos);
        }
        buf.writeEnum(status);
        buf.writeVarInt(craftsRemaining);
        buf.writeVarInt(inMachine);
    }

    public static TreeNode read(FriendlyByteBuf buf) {
        int id = buf.readVarInt();
        Kind kind = buf.readEnum(Kind.class);
        boolean root = buf.readBoolean();
        Ingredient output = Ingredient.read(buf);
        int outCount = buf.readVarInt();
        List<Ingredient> outputs = new ArrayList<>(outCount);
        for (int i = 0; i < outCount; i++) {
            outputs.add(Ingredient.read(buf));
        }
        int totalCrafts = buf.readVarInt();
        int edgeCount = buf.readVarInt();
        List<Edge> edges = new ArrayList<>(edgeCount);
        for (int i = 0; i < edgeCount; i++) {
            edges.add(new Edge(buf.readVarInt(), Ingredient.read(buf), buf.readVarLong()));
        }
        Component crafterName = null;
        ItemStack machineIcon = ItemStack.EMPTY;
        Component machineName = Component.empty();
        BlockPos crafterPos = BlockPos.ZERO;
        if (buf.readBoolean()) {
            crafterName = buf.readComponent();
            machineIcon = buf.readItem();
            machineName = buf.readComponent();
            crafterPos = buf.readBlockPos();
        }
        TreeNode node = new TreeNode(id, kind, root, output, outputs, totalCrafts, edges, crafterName, machineIcon, machineName, crafterPos);
        node.status = buf.readEnum(NodeStatus.class);
        node.craftsRemaining = buf.readVarInt();
        node.inMachine = buf.readVarInt();
        return node;
    }
}
