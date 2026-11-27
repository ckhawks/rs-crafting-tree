package com.rstree.server;

import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPattern;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPatternContainer;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingRequestInfo;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.CraftingNode;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.Node;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.NodeList;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.ProcessingNode;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.ProcessingState;
import com.rstree.RsTree;
import com.rstree.data.Ingredient;
import com.rstree.data.NodeStatus;
import com.rstree.data.SyncData;
import com.rstree.data.TreeNode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns an RS v6 crafting task into a tree.
 *
 * RS keeps a task as a flat map of pattern to node, with no parent links. We rebuild the
 * links by matching each node's inputs against the outputs of the other nodes; inputs no
 * node produces become storage leaves. The fields we need are private, so they are read
 * by reflection; RS's own classes are not obfuscated, so the names are stable within 1.12.x.
 */
public final class TreeBuilder {
    private static final int MAX_MACHINE_SLOTS = 63;

    private static final Field TASK_NODES;
    private static final Field TASK_TO_EXTRACT;
    private static final Field TASK_TO_EXTRACT_FLUIDS;
    private static final Field NODE_TOTAL;
    private static final Field CRAFTING_RECIPE;
    private static final boolean AVAILABLE;

    static {
        Field nodes = null;
        Field toExtract = null;
        Field toExtractFluids = null;
        Field total = null;
        Field recipe = null;
        boolean ok = false;
        try {
            nodes = field(CraftingTask.class, "nodes");
            toExtract = field(CraftingTask.class, "toExtractInitial");
            toExtractFluids = field(CraftingTask.class, "toExtractInitialFluids");
            total = field(Node.class, "totalQuantity");
            recipe = field(CraftingNode.class, "recipe");
            ok = true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            RsTree.LOG.error("This Refined Storage version does not match what RS Crafting Tree expects; trees are disabled", e);
        }
        TASK_NODES = nodes;
        TASK_TO_EXTRACT = toExtract;
        TASK_TO_EXTRACT_FLUIDS = toExtractFluids;
        NODE_TOTAL = total;
        CRAFTING_RECIPE = recipe;
        AVAILABLE = ok;
    }

    private TreeBuilder() {
    }

    /** Frozen structure of a task. {@code patterns[i]} is null for storage leaves. */
    public record Snapshot(List<TreeNode> nodes, ICraftingPattern[] patterns) {
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    // ---------------------------------------------------------------- snapshot

    public static Snapshot snapshot(ICraftingTask task, Level fallbackLevel) {
        if (!AVAILABLE || !(task instanceof CraftingTask)) {
            return null;
        }
        try {
            return buildSnapshot((CraftingTask) task, fallbackLevel);
        } catch (ReflectiveOperationException | RuntimeException e) {
            RsTree.LOG.warn("Could not read crafting task {}", task.getId(), e);
            return null;
        }
    }

    private static Snapshot buildSnapshot(CraftingTask task, Level fallbackLevel) throws ReflectiveOperationException {
        List<Node> nodes = new ArrayList<>(liveNodes(task).all());
        // Root first so it always gets id 0.
        nodes.sort((a, b) -> Boolean.compare(b.isRoot(), a.isRoot()));

        int n = nodes.size();
        List<List<Ingredient>> outputs = new ArrayList<>(n);
        for (Node node : nodes) {
            outputs.add(outputsPerCraft(node.getPattern()));
        }

        List<Ingredient> leafKinds = new ArrayList<>();
        List<Long> leafTotals = new ArrayList<>();
        List<TreeNode> result = new ArrayList<>(n);

        for (int i = 0; i < n; i++) {
            Node node = nodes.get(i);
            ICraftingPattern pattern = node.getPattern();
            int totalCrafts = NODE_TOTAL.getInt(node);

            List<Ingredient> perCraftInputs = inputsPerCraft(node, outputs, i);
            List<TreeNode.Edge> edges = new ArrayList<>(perCraftInputs.size());
            for (Ingredient in : perCraftInputs) {
                long total = in.amount * totalCrafts;
                int producer = producerOf(in, outputs, i);
                if (producer < 0) {
                    int leaf = indexOfKind(leafKinds, in);
                    if (leaf < 0) {
                        leaf = leafKinds.size();
                        leafKinds.add(in);
                        leafTotals.add(0L);
                    }
                    leafTotals.set(leaf, leafTotals.get(leaf) + total);
                    producer = n + leaf;
                }
                edges.add(new TreeNode.Edge(producer, in, total));
            }

            List<Ingredient> outs = outputs.get(i);
            Ingredient primary = primaryOutput(node.isRoot() ? task.getRequested() : null, outs);
            primary = primary.withAmount(primary.amount * totalCrafts);

            boolean processing = node instanceof ProcessingNode;
            Machine machine = machineOf(pattern, processing, fallbackLevel);

            result.add(new TreeNode(i,
                    processing ? TreeNode.Kind.PROCESSING : TreeNode.Kind.CRAFTING,
                    node.isRoot(),
                    primary,
                    List.copyOf(outs),
                    totalCrafts,
                    List.copyOf(edges),
                    machine.crafterName,
                    machine.icon,
                    machine.blockName,
                    machine.crafterPos));
        }

        for (int l = 0; l < leafKinds.size(); l++) {
            Ingredient kind = leafKinds.get(l);
            result.add(new TreeNode(n + l, TreeNode.Kind.STORAGE, false,
                    kind.withAmount(leafTotals.get(l)), List.of(), 0, List.of(),
                    null, ItemStack.EMPTY, Component.empty(), BlockPos.ZERO));
        }

        ICraftingPattern[] patterns = new ICraftingPattern[result.size()];
        for (int i = 0; i < n; i++) {
            patterns[i] = nodes.get(i).getPattern();
        }
        return new Snapshot(Collections.unmodifiableList(result), patterns);
    }

    private static NodeList liveNodes(CraftingTask task) throws IllegalAccessException {
        return (NodeList) TASK_NODES.get(task);
    }

    private static List<Ingredient> outputsPerCraft(ICraftingPattern pattern) {
        List<Ingredient> outs = new ArrayList<>();
        for (ItemStack s : pattern.getOutputs()) {
            if (!s.isEmpty()) {
                outs.add(Ingredient.of(s, s.getCount()));
            }
        }
        if (pattern.isProcessing()) {
            for (FluidStack f : pattern.getFluidOutputs()) {
                if (!f.isEmpty()) {
                    outs.add(Ingredient.of(f, f.getAmount()));
                }
            }
        }
        if (outs.isEmpty()) {
            // A pattern with no readable output would leave an unnamed box; show the pattern item instead.
            outs.add(Ingredient.of(pattern.getStack(), 1));
        }
        return outs;
    }

    private static Ingredient primaryOutput(ICraftingRequestInfo requested, List<Ingredient> outs) {
        if (requested != null) {
            Ingredient want = requested.getItem() != null && !requested.getItem().isEmpty()
                    ? Ingredient.of(requested.getItem(), 1)
                    : requested.getFluid() != null && !requested.getFluid().isEmpty() ? Ingredient.of(requested.getFluid(), 1) : null;
            if (want != null) {
                for (Ingredient o : outs) {
                    if (o.sameKind(want)) {
                        return o;
                    }
                }
            }
        }
        return outs.get(0);
    }

    private static List<Ingredient> inputsPerCraft(Node node, List<List<Ingredient>> outputs, int self) throws IllegalAccessException {
        List<Ingredient> merged = new ArrayList<>();
        ICraftingPattern pattern = node.getPattern();
        if (node instanceof CraftingNode) {
            // The node stores the exact items it settled on for tag/alternative slots.
            @SuppressWarnings("unchecked")
            List<ItemStack> recipe = (List<ItemStack>) CRAFTING_RECIPE.get(node);
            for (ItemStack s : recipe) {
                if (!s.isEmpty()) {
                    merge(merged, Ingredient.of(s, s.getCount()));
                }
            }
            return merged;
        }
        for (List<ItemStack> alternatives : pattern.getInputs()) {
            ItemStack chosen = ItemStack.EMPTY;
            for (ItemStack alt : alternatives) {
                if (alt.isEmpty()) {
                    continue;
                }
                if (chosen.isEmpty()) {
                    chosen = alt;
                }
                if (producerOf(Ingredient.of(alt, 1), outputs, self) >= 0) {
                    chosen = alt;
                    break;
                }
            }
            if (!chosen.isEmpty()) {
                merge(merged, Ingredient.of(chosen, chosen.getCount()));
            }
        }
        for (List<FluidStack> alternatives : pattern.getFluidInputs()) {
            FluidStack chosen = FluidStack.EMPTY;
            for (FluidStack alt : alternatives) {
                if (alt.isEmpty()) {
                    continue;
                }
                if (chosen.isEmpty()) {
                    chosen = alt;
                }
                if (producerOf(Ingredient.of(alt, 1), outputs, self) >= 0) {
                    chosen = alt;
                    break;
                }
            }
            if (!chosen.isEmpty()) {
                merge(merged, Ingredient.of(chosen, chosen.getAmount()));
            }
        }
        return merged;
    }

    private static void merge(List<Ingredient> list, Ingredient add) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).sameKind(add)) {
                list.set(i, list.get(i).withAmount(list.get(i).amount + add.amount));
                return;
            }
        }
        list.add(add);
    }

    private static int producerOf(Ingredient in, List<List<Ingredient>> outputs, int self) {
        for (int j = 0; j < outputs.size(); j++) {
            if (j == self) {
                continue;
            }
            for (Ingredient o : outputs.get(j)) {
                if (o.sameKind(in)) {
                    return j;
                }
            }
        }
        return -1;
    }

    private static int indexOfKind(List<Ingredient> list, Ingredient in) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).sameKind(in)) {
                return i;
            }
        }
        return -1;
    }

    private record Machine(Component crafterName, ItemStack icon, Component blockName, BlockPos crafterPos) {
    }

    private static Machine machineOf(ICraftingPattern pattern, boolean processing, Level fallbackLevel) {
        ICraftingPatternContainer container = pattern.getContainer();
        if (container == null) {
            return new Machine(Component.literal("Unknown crafter"), ItemStack.EMPTY, Component.empty(), BlockPos.ZERO);
        }
        // getName() on a crafter returns the name of the block it faces, so only trust a custom name.
        Component crafterName = container.getCustomName() != null ? container.getCustomName() : Component.literal("Crafter");
        if (!processing) {
            return new Machine(crafterName, ItemStack.EMPTY, crafterName, container.getPosition());
        }
        ICraftingPatternContainer facingContainer = rootOf(container);
        Level level = facingContainer instanceof INetworkNode node && node.getLevel() != null ? node.getLevel() : fallbackLevel;
        Direction dir = facingContainer.getDirection();
        ItemStack icon = ItemStack.EMPTY;
        Component blockName = Component.literal("Nothing connected");
        if (level != null && dir != null) {
            BlockPos facing = facingContainer.getPosition().relative(dir);
            if (level.isLoaded(facing)) {
                BlockState state = level.getBlockState(facing);
                if (!state.isAir()) {
                    icon = new ItemStack(state.getBlock());
                    blockName = state.getBlock().getName();
                }
            } else {
                blockName = Component.literal("Machine not loaded");
            }
        }
        return new Machine(crafterName, icon, blockName, container.getPosition());
    }

    /** Chained crafters forward to the one at the end of the chain, which is the one touching the machine. */
    private static ICraftingPatternContainer rootOf(ICraftingPatternContainer container) {
        ICraftingPatternContainer root = container.getRootContainer();
        return root != null ? root : container;
    }

    // ---------------------------------------------------------------- live status

    public static List<TreeNode> view(Snapshot snap, ICraftingTask task) {
        try {
            return buildView(snap, (CraftingTask) task);
        } catch (ReflectiveOperationException | RuntimeException e) {
            RsTree.LOG.warn("Could not read status of crafting task {}", task.getId(), e);
            return snap.nodes();
        }
    }

    private static List<TreeNode> buildView(Snapshot snap, CraftingTask task) throws ReflectiveOperationException {
        Map<ICraftingPattern, Node> live = new IdentityHashMap<>();
        Collection<Node> nodes = liveNodes(task).all();
        for (Node node : nodes) {
            live.put(node.getPattern(), node);
        }
        @SuppressWarnings("unchecked")
        IStackList<ItemStack> toExtract = (IStackList<ItemStack>) TASK_TO_EXTRACT.get(task);
        @SuppressWarnings("unchecked")
        IStackList<FluidStack> toExtractFluids = (IStackList<FluidStack>) TASK_TO_EXTRACT_FLUIDS.get(task);

        List<TreeNode> out = new ArrayList<>(snap.nodes().size());
        for (TreeNode t : snap.nodes()) {
            if (t.kind == TreeNode.Kind.STORAGE) {
                boolean pending = t.output.isFluid()
                        ? toExtractFluids.get(t.output.fluid) != null
                        : toExtract.get(t.output.item) != null;
                out.add(t.withStatus(pending ? NodeStatus.WAITING_STORAGE : NodeStatus.STORAGE, 0, 0));
                continue;
            }
            Node node = live.get(snap.patterns()[t.id]);
            if (node == null) {
                out.add(t.withStatus(NodeStatus.DONE, 0, 0));
                continue;
            }
            int remaining = node.getQuantity();
            int total = NODE_TOTAL.getInt(node);
            if (node instanceof ProcessingNode p) {
                int inMachine = Math.max(0, p.getCurrentlyProcessing());
                NodeStatus status;
                if (inMachine > 0) {
                    status = NodeStatus.IN_MACHINE;
                } else if (p.getState() == ProcessingState.MACHINE_NONE || p.getState() == ProcessingState.MACHINE_DOES_NOT_ACCEPT) {
                    status = NodeStatus.PROBLEM;
                } else if (p.getState() == ProcessingState.LOCKED) {
                    status = NodeStatus.LOCKED;
                } else {
                    status = remaining < total ? NodeStatus.ACTIVE : NodeStatus.TODO;
                }
                out.add(t.withStatus(status, remaining, inMachine));
            } else {
                out.add(t.withStatus(remaining < total ? NodeStatus.ACTIVE : NodeStatus.TODO, remaining, 0));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- machine contents

    public static SyncData.MachineInfo machine(Snapshot snap, int nodeId) {
        if (nodeId < 0 || nodeId >= snap.patterns().length || snap.patterns()[nodeId] == null) {
            return null;
        }
        TreeNode t = snap.nodes().get(nodeId);
        if (t.kind != TreeNode.Kind.PROCESSING) {
            return null;
        }
        ICraftingPatternContainer container = snap.patterns()[nodeId].getContainer();
        if (container == null) {
            return null;
        }
        ICraftingPatternContainer facing = rootOf(container);
        List<ItemStack> slots = new ArrayList<>();
        List<Ingredient> tanks = new ArrayList<>();
        try {
            IItemHandler items = facing.getConnectedInventory();
            if (items != null) {
                for (int i = 0; i < items.getSlots() && i < MAX_MACHINE_SLOTS; i++) {
                    slots.add(items.getStackInSlot(i).copy());
                }
            }
            IFluidHandler fluids = facing.getConnectedFluidInventory();
            if (fluids != null) {
                for (int i = 0; i < fluids.getTanks(); i++) {
                    FluidStack f = fluids.getFluidInTank(i);
                    if (!f.isEmpty()) {
                        tanks.add(Ingredient.of(f, f.getAmount()));
                    }
                }
            }
        } catch (RuntimeException e) {
            // Some machines throw from their handlers when half-formed; show what we got.
            RsTree.LOG.debug("Machine inventory read failed", e);
        }
        return new SyncData.MachineInfo(nodeId, t.machineName, slots, tanks);
    }
}
