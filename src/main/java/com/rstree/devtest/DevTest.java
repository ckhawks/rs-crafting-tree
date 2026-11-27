package com.rstree.devtest;

import com.refinedmods.refinedstorage.api.autocrafting.task.ICalculationResult;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.network.node.CrafterNetworkNode;
import com.refinedmods.refinedstorage.blockentity.NetworkNodeBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import com.rstree.RsTree;
import com.rstree.data.TreeNode;
import com.rstree.server.TaskSnapshots;
import com.rstree.server.TreeBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;

/**
 * Dev-only end-to-end check, run from the dev client with {@code -Pdevtest}. Builds a small RS
 * network next to the player, requests sticky pistons (crafting + furnace processing + storage
 * leaves), and logs the tree the server builds. Excluded from the release jar.
 */
public final class DevTest {
    private static BlockPos base;

    private DevTest() {
    }

    public static boolean enabled() {
        return Boolean.getBoolean("rstree.devtest");
    }

    private static BlockPos importerPos() {
        return base;
    }

    private static BlockPos furnacePos() {
        return base.above();
    }

    private static BlockPos crafterPos() {
        return base.above(2);
    }

    private static BlockPos controllerPos() {
        return base.offset(1, 2, 0);
    }

    private static BlockPos diskDrivePos() {
        return base.offset(2, 2, 0);
    }

    public static BlockPos monitorPos() {
        return base.offset(2, 3, 0);
    }

    /** Step 1: place blocks. Network nodes need a few ticks to join before they can be configured. */
    public static void build(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        player.setGameMode(GameType.CREATIVE);
        base = player.blockPosition().offset(3, 0, 2);
        for (int x = -1; x <= 4; x++) {
            for (int z = -1; z <= 1; z++) {
                level.setBlockAndUpdate(base.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                for (int y = 0; y <= 5; y++) {
                    level.setBlockAndUpdate(base.offset(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        place(level, importerPos(), rs("importer"), Direction.UP);
        level.setBlockAndUpdate(furnacePos(), Blocks.FURNACE.defaultBlockState());
        place(level, crafterPos(), rs("crafter"), Direction.DOWN);
        place(level, controllerPos(), rs("creative_controller"), null);
        place(level, base.offset(1, 1, 0), rs("cable"), null);
        place(level, base.offset(1, 0, 0), rs("cable"), null);
        place(level, diskDrivePos(), rs("64k_storage_block"), null);
        place(level, monitorPos(), rs("crafting_monitor"), Direction.NORTH);
        player.teleportTo(base.getX() + 1.5, base.getY(), base.getZ() - 3.5);
        player.setYRot(0);
        RsTree.LOG.info("[devtest] built network at {}", base);
    }

    /** Step 2: disk, fuel, patterns, stock. */
    public static void configure(ServerLevel level) {
        if (level.getBlockEntity(furnacePos()) instanceof AbstractFurnaceBlockEntity furnace) {
            furnace.setItem(1, new ItemStack(Items.COAL, 64));
        }

        CrafterNetworkNode crafter = node(level, crafterPos(), CrafterNetworkNode.class);
        IItemHandlerModifiable patterns = crafter.getPatternInventory();
        ItemStack planks = new ItemStack(Items.OAK_PLANKS);
        ItemStack cobble = new ItemStack(Items.COBBLESTONE);
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        ItemStack redstone = new ItemStack(Items.REDSTONE);
        patterns.setStackInSlot(0, crafting(planks, planks, planks, cobble, iron, cobble, cobble, redstone, cobble));
        patterns.setStackInSlot(1, crafting(new ItemStack(Items.SLIME_BALL), ItemStack.EMPTY, ItemStack.EMPTY,
                new ItemStack(Items.PISTON), ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY));
        patterns.setStackInSlot(2, crafting(new ItemStack(Items.OAK_LOG), ItemStack.EMPTY, ItemStack.EMPTY,
                ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY));
        patterns.setStackInSlot(3, processing(new ItemStack(Items.RAW_IRON), new ItemStack(Items.IRON_INGOT)));

        INetwork network = network(level);
        RsTree.LOG.info("[devtest] configured; crafter has {} patterns, network has {} patterns",
                crafter.getPatterns().size(), network.getCraftingManager().getPatterns().size());
    }

    /** Step 3: stock storage. Separate tick, because the disk only joins the storage cache after configure. */
    public static void stock(ServerLevel level) {
        INetwork network = network(level);
        RsTree.LOG.info("[devtest] network sees {} item storages", network.getItemStorageCache().getStorages().size());
        insert(network, Items.OAK_LOG, 64);
        insert(network, Items.COBBLESTONE, 256);
        insert(network, Items.REDSTONE, 64);
        insert(network, Items.RAW_IRON, 64);
        insert(network, Items.SLIME_BALL, 16);
    }

    private static void insert(INetwork network, Item item, int count) {
        ItemStack rest = network.insertItem(new ItemStack(item), count, Action.PERFORM);
        int stored = network.getItemStorageCache().getList().getCount(new ItemStack(item));
        RsTree.LOG.info("[devtest] stocked {}: rejected {}, now stored {}", item, rest.isEmpty() ? 0 : rest.getCount(), stored);
    }

    /** Step 4: request the craft and log the structure the server builds. */
    public static void request(ServerLevel level, int quantity) {
        INetwork network = network(level);
        ICalculationResult result = network.getCraftingManager().create(new ItemStack(Items.STICKY_PISTON), quantity);
        RsTree.LOG.info("[devtest] calculation: {}", result.getType());
        if (!result.isOk() || result.getTask() == null) {
            return;
        }
        ICraftingTask task = result.getTask();
        network.getCraftingManager().start(task);
        TreeBuilder.Snapshot snap = TaskSnapshots.get(task, level);
        if (snap == null) {
            RsTree.LOG.error("[devtest] snapshot failed");
            return;
        }
        RsTree.LOG.info("[devtest] task {} snapshot:", task.getId());
        dump(snap.nodes());
    }

    /** Logs live status of every task; called every few seconds by the client driver. */
    public static void logStatus(ServerLevel level) {
        INetwork network = network(level);
        for (ICraftingTask task : network.getCraftingManager().getTasks()) {
            TreeBuilder.Snapshot snap = TaskSnapshots.get(task, level);
            if (snap == null) {
                continue;
            }
            StringBuilder sb = new StringBuilder("[devtest] status " + task.getCompletionPercentage() + "%:");
            for (TreeNode n : TreeBuilder.view(snap, task)) {
                sb.append(' ').append(n.output.name().getString()).append('=').append(n.status)
                        .append('(').append(n.totalCrafts - n.craftsRemaining).append('/').append(n.totalCrafts)
                        .append(n.inMachine > 0 ? ",m" + n.inMachine : "").append(')');
            }
            RsTree.LOG.info(sb.toString());
        }
        if (network.getCraftingManager().getTasks().isEmpty()) {
            RsTree.LOG.info("[devtest] no tasks running");
        }
    }

    /** Opens the crafting monitor the way a right-click would. */
    public static void openMonitor(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        BlockPos pos = monitorPos();
        BlockState state = level.getBlockState(pos);
        state.use(level, player, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(pos), Direction.SOUTH, pos, false));
    }

    private static void dump(List<TreeNode> nodes) {
        for (TreeNode n : nodes) {
            StringBuilder sb = new StringBuilder();
            sb.append("  #").append(n.id).append(' ').append(n.kind).append(n.root ? " ROOT " : " ")
                    .append(n.output.name().getString()).append(" x").append(n.output.amount)
                    .append(" crafts=").append(n.totalCrafts);
            if (n.crafterName != null) {
                sb.append(" crafter=").append(n.crafterName.getString()).append(" machine=").append(n.machineName.getString());
            }
            sb.append(" inputs=[");
            for (TreeNode.Edge e : n.inputs) {
                sb.append(" #").append(e.childId()).append(':').append(e.perCraft().name().getString()).append(" x").append(e.total());
            }
            sb.append(" ]");
            RsTree.LOG.info(sb.toString());
        }
    }

    private static ItemStack crafting(ItemStack... grid) {
        ItemStack pattern = new ItemStack(rsItem("pattern"));
        PatternItem.setProcessing(pattern, false);
        for (int i = 0; i < grid.length; i++) {
            if (!grid[i].isEmpty()) {
                PatternItem.setInputSlot(pattern, i, grid[i].copy());
            }
        }
        PatternItem.setToCurrentVersion(pattern);
        return pattern;
    }

    private static ItemStack processing(ItemStack in, ItemStack out) {
        ItemStack pattern = new ItemStack(rsItem("pattern"));
        PatternItem.setProcessing(pattern, true);
        PatternItem.setInputSlot(pattern, 0, in.copy());
        PatternItem.setOutputSlot(pattern, 0, out.copy());
        PatternItem.setToCurrentVersion(pattern);
        return pattern;
    }

    private static INetwork network(ServerLevel level) {
        INetwork network = API.instance().getNetworkManager(level).getNetwork(controllerPos());
        if (network == null) {
            throw new IllegalStateException("no RS network at " + controllerPos());
        }
        return network;
    }

    private static <T> T node(ServerLevel level, BlockPos pos, Class<T> type) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof NetworkNodeBlockEntity<?> nnbe && type.isInstance(nnbe.getNode())) {
            return type.cast(nnbe.getNode());
        }
        throw new IllegalStateException("expected " + type.getSimpleName() + " at " + pos + ", found " + be);
    }

    private static Block rs(String id) {
        return ForgeRegistries.BLOCKS.getValue(new ResourceLocation("refinedstorage", id));
    }

    private static Item rsItem(String id) {
        return ForgeRegistries.ITEMS.getValue(new ResourceLocation("refinedstorage", id));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void place(ServerLevel level, BlockPos pos, Block block, Direction facing) {
        BlockState state = block.defaultBlockState();
        if (facing != null) {
            for (Property<?> p : state.getProperties()) {
                if (p.getName().equals("direction") || p.getName().equals("facing")) {
                    var value = ((Property) p).getValue(facing.getSerializedName());
                    if (value.isPresent()) {
                        state = state.setValue((Property) p, (Comparable) value.get());
                    }
                }
            }
        }
        level.setBlockAndUpdate(pos, state);
    }
}
