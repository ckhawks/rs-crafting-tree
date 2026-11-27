package com.rstree.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.rstree.data.Fmt;
import com.rstree.data.Ingredient;
import com.rstree.data.NodeStatus;
import com.rstree.data.SyncData;
import com.rstree.data.TreeNode;
import com.rstree.net.Net;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class TreeScreen extends Screen {
    private static final int PAD = 6;
    private static final int LIST_W = 116;
    private static final int HEADER_H = 22;
    private static final int LEGEND_H = 14;
    private static final int ENTRY_H = 26;
    private static final int POPUP_W = 182;
    private static final int SLOT = 18;

    private static final int PANEL_BG = 0xFFC6C6C6;
    private static final int PANEL_EDGE = 0xFF555555;
    private static final int CANVAS_BG = 0xFFEAEAEA;
    private static final int TEXT = 0xFF303030;
    private static final int TEXT_DIM = 0xFF707070;
    private static final int EDGE = 0xFF9C9C9C;
    private static final int EDGE_DONE = 0xFFC8C8C8;
    private static final int EDGE_HOT = 0xFF2F7FD0;
    private static final int STRIP = 0xFF3C3C3C;
    private static final int SELECTED = 0xFF59B8D0;

    private final Screen parent;
    private SyncData data;
    private TreeLayout layout;
    private final Map<Integer, TreeNode> byId = new HashMap<>();

    private UUID selected;
    /** Task the player clicked that the server has not confirmed yet. */
    private UUID pendingSelect;
    private int inspect = -1;

    private float panX;
    private float panY;
    private float zoom = 1f;
    private boolean needFit = true;

    private boolean dragging;
    private boolean dragMoved;
    private double dragDistance;
    private int listScroll;

    private Button cancelButton;
    private Button viewButton;
    /** Tree view (every consumer gets its own copy of a sub-recipe) versus Graph view (one box per step). */
    private boolean treeView = true;
    /** Last task that finished while selected; shown greyed out until another task starts. */
    private String finishedName;
    private List<TreeNode> finishedNodes;
    private long cancelArmedUntil;

    public TreeScreen(Screen parent) {
        super(Component.literal("Crafting Tree"));
        this.parent = parent;
    }

    // ---------------------------------------------------------------- geometry

    private int canvasX0() {
        return PAD + LIST_W + PAD;
    }

    private int canvasY0() {
        return PAD + HEADER_H;
    }

    private int canvasX1() {
        return width - PAD;
    }

    private int canvasY1() {
        return height - PAD - LEGEND_H;
    }

    private boolean inCanvas(double mx, double my) {
        return mx >= canvasX0() && mx < canvasX1() && my >= canvasY0() && my < canvasY1();
    }

    private double toWorldX(double mx) {
        return (mx - canvasX0() - panX) / zoom;
    }

    private double toWorldY(double my) {
        return (my - canvasY0() - panY) / zoom;
    }

    private int popupX() {
        return canvasX1() - POPUP_W - 6;
    }

    private int popupY() {
        return canvasY0() + 6;
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void init() {
        int right = width - PAD - 4;
        int y = PAD + 3;
        addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose()).bounds(right - 40, y, 40, 16).build());
        addRenderableWidget(Button.builder(Component.literal("Fit"), b -> fit()).bounds(right - 40 - 4 - 30, y, 30, 16).build());
        viewButton = addRenderableWidget(Button.builder(viewLabel(), b -> toggleView())
                .bounds(right - 40 - 4 - 30 - 4 - 70 - 4 - 66, y, 66, 16)
                .tooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal(
                        "Tree: each step that uses an ingredient gets its own copy of its sub-recipe. No crossing lines.\n"
                                + "Graph: one box per pattern, shared between the steps that use it.")))
                .build());
        cancelButton = addRenderableWidget(Button.builder(Component.literal("Cancel task"), b -> onCancelPressed())
                .bounds(right - 40 - 4 - 30 - 4 - 70, y, 70, 16).build());
        cancelButton.active = selected != null;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Net.CHANNEL.sendToServer(new Net.CloseMsg());
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public void tick() {
        if (cancelArmedUntil != 0 && System.currentTimeMillis() > cancelArmedUntil) {
            cancelArmedUntil = 0;
            cancelButton.setMessage(Component.literal("Cancel task"));
        }
    }

    void onSync(SyncData d) {
        if (d.open && data != null && data.selected != null && !data.nodes.isEmpty()
                && d.tasks.stream().noneMatch(t -> t.id().equals(data.selected))) {
            // The selected task just finished (or was cancelled); RS forgets it, we keep the picture.
            finishedName = data.tasks.stream().filter(t -> t.id().equals(data.selected)).findFirst()
                    .map(t -> t.requested().name().getString()).orElse("Task");
            finishedNodes = new ArrayList<>();
            for (TreeNode n : data.nodes) {
                boolean leaf = n.kind == TreeNode.Kind.STORAGE;
                finishedNodes.add(n.withStatus(leaf ? NodeStatus.STORAGE : NodeStatus.DONE, 0, 0));
            }
        }
        if (d.open && d.tasks.isEmpty() && finishedNodes != null) {
            d = new SyncData(true, List.of(), null, finishedNodes, null);
        } else if (!d.tasks.isEmpty()) {
            finishedName = null;
            finishedNodes = null;
        }
        if (d.open && pendingSelect != null && !pendingSelect.equals(d.selected)) {
            boolean stillExists = d.tasks.stream().anyMatch(t -> t.id().equals(pendingSelect));
            if (stillExists) {
                // A sync that left the server before it saw our click; wait for the next one.
                return;
            }
        }
        pendingSelect = null;

        boolean taskChanged = !Objects.equals(d.selected, selected);
        boolean shapeChanged = data == null || data.nodes.size() != d.nodes.size();
        data = d;
        selected = d.selected;
        byId.clear();
        for (TreeNode n : d.nodes) {
            byId.put(n.id, n);
        }
        if (taskChanged || shapeChanged || layout == null) {
            layout = TreeLayout.compute(layoutItems(d.nodes), treeView);
        }
        if (taskChanged) {
            needFit = true;
            inspect = -1;
        }
        if (cancelButton != null) {
            cancelButton.active = selected != null;
        }
    }

    private static List<TreeLayout.Item> layoutItems(List<TreeNode> nodes) {
        List<TreeLayout.Item> items = new ArrayList<>(nodes.size());
        for (TreeNode n : nodes) {
            List<Integer> children = new ArrayList<>(n.inputs.size());
            List<Long> amounts = new ArrayList<>(n.inputs.size());
            for (TreeNode.Edge e : n.inputs) {
                children.add(e.childId());
                amounts.add(e.total());
            }
            boolean leaf = n.kind == TreeNode.Kind.STORAGE;
            int h = leaf ? TreeLayout.NODE_H : TreeLayout.NODE_H + TreeLayout.STRIP_H;
            items.add(new TreeLayout.Item(n.id, h, children, amounts, n.output.amount, leaf));
        }
        return items;
    }

    // Hooks for the dev-only scripted test (com.rstree.devtest).

    public List<TreeNode> devNodes() {
        return data != null ? data.nodes : List.of();
    }

    public void devInspect(int nodeId) {
        setInspect(nodeId);
    }

    public void devToggleView() {
        toggleView();
    }

    private Component viewLabel() {
        return Component.literal(treeView ? "View: Tree" : "View: Graph");
    }

    private void toggleView() {
        treeView = !treeView;
        viewButton.setMessage(viewLabel());
        if (data != null) {
            layout = TreeLayout.compute(layoutItems(data.nodes), treeView);
            needFit = true;
        }
    }

    private void selectTask(UUID id) {
        if (id.equals(selected)) {
            return;
        }
        pendingSelect = id;
        inspect = -1;
        Net.CHANNEL.sendToServer(new Net.SelectMsg(id, -1));
    }

    private void setInspect(int nodeId) {
        inspect = nodeId;
        Net.CHANNEL.sendToServer(new Net.SelectMsg(selected, nodeId));
    }

    private void onCancelPressed() {
        if (selected == null) {
            return;
        }
        if (cancelArmedUntil == 0) {
            cancelArmedUntil = System.currentTimeMillis() + 3000;
            cancelButton.setMessage(Component.literal("Confirm?").withStyle(ChatFormatting.RED));
            return;
        }
        cancelArmedUntil = 0;
        cancelButton.setMessage(Component.literal("Cancel task"));
        Net.CHANNEL.sendToServer(new Net.CancelMsg(selected));
    }

    private void fit() {
        if (layout == null || layout.placed.isEmpty()) {
            return;
        }
        int cw = canvasX1() - canvasX0();
        int ch = canvasY1() - canvasY0();
        float bw = layout.maxX - layout.minX;
        float bh = layout.maxY - layout.minY;
        zoom = Math.max(0.15f, Math.min(2f, Math.min((cw - 24) / bw, (ch - 24) / bh)));
        panX = (cw - bw * zoom) / 2f - layout.minX * zoom;
        panY = (ch - bh * zoom) / 2f - layout.minY * zoom;
        needFit = false;
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) {
            return true;
        }
        if (mx >= PAD && mx < PAD + LIST_W && my >= canvasY0() && my < height - PAD && data != null) {
            int index = (int) ((my - canvasY0()) / ENTRY_H) + listScroll;
            if (index >= 0 && index < data.tasks.size()) {
                selectTask(data.tasks.get(index).id());
            }
            return true;
        }
        if (inspect >= 0 && inPopup(mx, my)) {
            return true;
        }
        if (inCanvas(mx, my) && button == 0) {
            dragging = true;
            dragMoved = false;
            dragDistance = 0;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragging) {
            panX += (float) dx;
            panY += (float) dy;
            dragDistance += Math.abs(dx) + Math.abs(dy);
            if (dragDistance > 3) {
                dragMoved = true;
            }
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragging) {
            dragging = false;
            if (!dragMoved) {
                TreeLayout.Placed hit = nodeAt(mx, my);
                setInspect(hit != null && hit.nodeId() != inspect ? hit.nodeId() : -1);
            }
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        if (inCanvas(mx, my) && !(inspect >= 0 && inPopup(mx, my))) {
            float next = Math.max(0.15f, Math.min(3f, zoom * (delta > 0 ? 1.15f : 1 / 1.15f)));
            double lx = mx - canvasX0();
            double ly = my - canvasY0();
            panX = (float) (lx - (lx - panX) * next / zoom);
            panY = (float) (ly - (ly - panY) * next / zoom);
            zoom = next;
            return true;
        }
        if (mx >= PAD && mx < PAD + LIST_W && data != null) {
            int visible = (height - PAD - canvasY0()) / ENTRY_H;
            listScroll = Math.max(0, Math.min(Math.max(0, data.tasks.size() - visible), listScroll - (int) Math.signum(delta)));
            return true;
        }
        return super.mouseScrolled(mx, my, delta);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key == GLFW.GLFW_KEY_ESCAPE && inspect >= 0) {
            setInspect(-1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_F && getFocused() == null) {
            fit();
            return true;
        }
        return super.keyPressed(key, scan, mods);
    }

    private TreeLayout.Placed nodeAt(double mx, double my) {
        if (layout == null || !inCanvas(mx, my)) {
            return null;
        }
        double wx = toWorldX(mx);
        double wy = toWorldY(my);
        for (TreeLayout.Placed p : layout.placed) {
            if (p.box().contains(wx, wy)) {
                return p;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- render

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        if (needFit && layout != null && !layout.placed.isEmpty()) {
            fit();
        }

        renderTaskList(g, mx, my);
        renderHeader(g);

        int x0 = canvasX0();
        int y0 = canvasY0();
        int x1 = canvasX1();
        int y1 = canvasY1();
        g.fill(x0, y0, x1, y1, CANVAS_BG);

        Component empty = emptyMessage();
        Integer hovered = null;
        TreeLayout.Placed hoveredBox = null;
        if (empty != null) {
            g.drawCenteredString(font, empty, (x0 + x1) / 2, (y0 + y1) / 2 - 4, TEXT_DIM);
        } else {
            boolean overPopup = inspect >= 0 && inPopup(mx, my);
            hoveredBox = overPopup ? null : nodeAt(mx, my);
            hovered = hoveredBox != null ? hoveredBox.nodeId() : null;
            g.enableScissor(x0, y0, x1, y1);
            g.pose().pushPose();
            g.pose().translate(x0 + panX, y0 + panY, 0);
            g.pose().scale(zoom, zoom, 1f);
            renderEdges(g, hovered);
            for (TreeLayout.Placed p : layout.placed) {
                TreeNode n = byId.get(p.nodeId());
                if (n != null) {
                    renderNode(g, n, p, Objects.equals(hovered, n.id) || n.id == inspect);
                }
            }
            g.pose().popPose();
            g.disableScissor();
        }

        renderLegend(g);
        super.render(g, mx, my, partialTick);

        ItemStack popupHover = ItemStack.EMPTY;
        if (empty == null && inspect >= 0 && byId.containsKey(inspect)) {
            popupHover = renderPopup(g, byId.get(inspect), mx, my);
        }

        if (!popupHover.isEmpty()) {
            g.renderTooltip(font, popupHover, mx, my);
        } else if (hoveredBox != null && byId.containsKey(hoveredBox.nodeId())) {
            g.renderComponentTooltip(font, tooltipFor(byId.get(hoveredBox.nodeId()), hoveredBox), mx, my);
        }
    }

    private Component emptyMessage() {
        if (data == null) {
            return Component.literal("Waiting for the server...");
        }
        if (!data.open) {
            return Component.literal("The crafting monitor was closed.");
        }
        if (data.tasks.isEmpty() && data.nodes.isEmpty()) {
            return Component.literal("No crafting tasks are running.");
        }
        if (data.nodes.isEmpty() || layout == null || layout.placed.isEmpty()) {
            return Component.literal("This task can't be read.");
        }
        return null;
    }

    private void renderTaskList(GuiGraphics g, int mx, int my) {
        int x0 = PAD;
        int y0 = PAD;
        int x1 = PAD + LIST_W;
        int y1 = height - PAD;
        frame(g, x0, y0, x1, y1);
        g.drawString(font, "Tasks", x0 + 6, y0 + 7, TEXT, false);
        if (data == null) {
            return;
        }
        g.enableScissor(x0 + 1, canvasY0(), x1 - 1, y1 - 1);
        int y = canvasY0();
        for (int i = listScroll; i < data.tasks.size() && y < y1; i++) {
            SyncData.TaskSummary t = data.tasks.get(i);
            boolean isSelected = t.id().equals(pendingSelect != null ? pendingSelect : selected);
            boolean hover = mx >= x0 && mx < x1 && my >= y && my < y + ENTRY_H;
            int bg = isSelected ? SELECTED : hover ? 0xFFD8D8D8 : 0xFFBDBDBD;
            g.fill(x0 + 3, y + 1, x1 - 3, y + ENTRY_H - 1, bg);
            renderIngredient(g, t.requested(), x0 + 6, y + 4);
            String name = font.plainSubstrByWidth(t.requested().name().getString(), LIST_W - 34);
            g.drawString(font, name, x0 + 26, y + 4, TEXT, false);
            drawSmall(g, t.requested().formatAmount() + "  " + t.percent() + "%  " + Fmt.duration(t.elapsedMs()), x0 + 26, y + 14, TEXT_DIM);
            int barW = (LIST_W - 12) * Math.max(0, Math.min(100, t.percent())) / 100;
            g.fill(x0 + 6, y + ENTRY_H - 4, x0 + 6 + barW, y + ENTRY_H - 2, 0xFF4FA048);
            y += ENTRY_H;
        }
        g.disableScissor();
    }

    private void renderHeader(GuiGraphics g) {
        int x0 = canvasX0();
        frame(g, x0, PAD, canvasX1(), height - PAD);
        String title = "Crafting Tree";
        if (data != null && data.tasks.isEmpty() && finishedName != null) {
            title += " · " + finishedName + " · finished";
        }
        if (data != null && selected != null) {
            for (SyncData.TaskSummary t : data.tasks) {
                if (t.id().equals(selected)) {
                    title += " · " + t.requested().name().getString() + " · running " + Fmt.duration(t.elapsedMs());
                }
            }
        }
        if (treeView && layout != null && layout.expandFellBack) {
            title += " - too big for Tree view, showing Graph";
        }
        int maxW = viewButton != null ? viewButton.getX() - x0 - 12 : 200;
        g.drawString(font, font.plainSubstrByWidth(title, maxW), x0 + 6, PAD + 7, TEXT, false);
    }

    private void frame(GuiGraphics g, int x0, int y0, int x1, int y1) {
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, PANEL_EDGE);
        g.fill(x0, y0, x1, y1, PANEL_BG);
    }

    private void renderLegend(GuiGraphics g) {
        int x = canvasX0() + 4;
        int y = canvasY1() + 3;
        x = legendEntry(g, x, y, NodeStatus.IN_MACHINE, "In machine");
        x = legendEntry(g, x, y, NodeStatus.ACTIVE, "Crafting");
        x = legendEntry(g, x, y, NodeStatus.TODO, "To do");
        x = legendEntry(g, x, y, NodeStatus.LOCKED, "Locked");
        x = legendEntry(g, x, y, NodeStatus.PROBLEM, "Machine problem");
        x = legendEntry(g, x, y, NodeStatus.WAITING_STORAGE, "Short in storage");
        x = legendEntry(g, x, y, NodeStatus.DONE, "Done");
        String hint = "Drag · Scroll · Click node · F to fit";
        int hw = font.width(hint);
        if (canvasX1() - 4 - hw > x + 8) {
            g.drawString(font, hint, canvasX1() - 4 - hw, y + 1, TEXT_DIM, false);
        }
    }

    private int legendEntry(GuiGraphics g, int x, int y, NodeStatus status, String label) {
        Style s = Style.of(status);
        g.fill(x, y + 1, x + 8, y + 9, s.border);
        g.fill(x + 1, y + 2, x + 7, y + 8, s.fill);
        g.drawString(font, label, x + 11, y + 1, TEXT, false);
        return x + 11 + font.width(label) + 10;
    }

    private void renderEdges(GuiGraphics g, Integer hovered) {
        int t = zoom < 1f ? (int) Math.ceil(1f / zoom) : 1;
        // Two passes so highlighted paths are never painted over by plain ones.
        for (int pass = 0; pass < 2; pass++) {
            for (TreeLayout.Path path : layout.paths) {
                TreeNode child = byId.get(path.childId());
                if (child == null) {
                    continue;
                }
                boolean hot = hovered != null && (hovered == path.parentId() || hovered == path.childId())
                        || inspect == path.parentId() || inspect == path.childId();
                if (hot != (pass == 1)) {
                    continue;
                }
                int color = hot ? EDGE_HOT : child.status == NodeStatus.DONE ? EDGE_DONE : EDGE;
                int[] xs = path.xs();
                int[] ys = path.ys();
                for (int i = 0; i + 1 < xs.length; i++) {
                    int ax = Math.min(xs[i], xs[i + 1]);
                    int bx = Math.max(xs[i], xs[i + 1]);
                    int ay = Math.min(ys[i], ys[i + 1]);
                    int by = Math.max(ys[i], ys[i + 1]);
                    g.fill(ax, ay, bx + t, by + t, color);
                }
            }
        }
        for (TreeLayout.Placed p : layout.placed) {
            TreeNode child = byId.get(p.nodeId());
            if (child == null || p.needed() < 0) {
                continue;
            }
            TreeLayout.Box cb = p.box();
            String label = child.output.withAmount(p.needed()).formatAmount() + " needed";
            drawSmall(g, label, cb.right() + 3, cb.centerY() - 7, TEXT_DIM);
        }
    }

    private void renderNode(GuiGraphics g, TreeNode n, TreeLayout.Placed placed, boolean highlight) {
        TreeLayout.Box b = placed.box();
        Style s = Style.of(n.status);
        int border = highlight ? EDGE_HOT : s.border;
        g.fill(b.x(), b.y(), b.right(), b.y() + TreeLayout.NODE_H, border);
        g.fill(b.x() + 1, b.y() + 1, b.right() - 1, b.y() + TreeLayout.NODE_H - 1, s.fill);

        renderIngredient(g, n.output, b.x() + 4, b.y() + 4);
        String name = font.plainSubstrByWidth(n.output.name().getString(), b.w() - 26);
        g.drawString(font, name, b.x() + 23, b.y() + 3, s.text, false);
        drawSmall(g, statusLine(n, n.output.withAmount(placed.shown())), b.x() + 23, b.y() + 14, s.text == TEXT ? TEXT_DIM : s.text);

        if (n.kind == TreeNode.Kind.STORAGE) {
            return;
        }
        int sy = b.y() + TreeLayout.NODE_H;
        g.fill(b.x(), sy, b.right(), sy + TreeLayout.STRIP_H, highlight ? EDGE_HOT : STRIP);
        int textX = b.x() + 3;
        if (!n.machineIcon.isEmpty()) {
            g.pose().pushPose();
            g.pose().translate(b.x() + 2, sy + 1, 0);
            g.pose().scale(0.5f, 0.5f, 1f);
            g.renderItem(n.machineIcon, 0, 0);
            g.pose().popPose();
            textX = b.x() + 12;
        }
        String tag = machineTag(n);
        int tagW = (int) Math.ceil(font.width(tag) * 0.75f);
        String machine = n.machineName.getString();
        int room = (int) ((b.right() - 6 - tagW - textX) / 0.75f);
        drawSmall(g, font.plainSubstrByWidth(machine, Math.max(0, room)), textX, sy + 2, 0xFFE8E8E8);
        drawSmall(g, tag, b.right() - 3 - tagW, sy + 2, tagColor(n));
    }

    /** {@code shown} is the amount this box stands for: the whole job, or one consumer's share. */
    private String statusLine(TreeNode n, Ingredient shown) {
        return switch (n.status) {
            case DONE -> shown.formatAmount() + " · done";
            case STORAGE -> shown.formatAmount() + " from storage";
            case WAITING_STORAGE -> shown.formatAmount() + " · short in storage";
            default -> {
                int finished = n.totalCrafts - n.craftsRemaining - n.inMachine;
                yield shown.formatAmount() + " · " + Math.max(0, finished) + "/" + n.totalCrafts + " crafts";
            }
        };
    }

    private String machineTag(TreeNode n) {
        return switch (n.status) {
            case IN_MACHINE -> n.inMachine + " busy";
            case PROBLEM -> "problem";
            case LOCKED -> "locked";
            case DONE -> "done";
            default -> "idle";
        };
    }

    private int tagColor(TreeNode n) {
        return switch (n.status) {
            case IN_MACHINE -> 0xFF8FE07F;
            case PROBLEM -> 0xFFFF8080;
            case LOCKED -> 0xFFFFC060;
            default -> 0xFFA0A0A0;
        };
    }

    private List<Component> tooltipFor(TreeNode n, TreeLayout.Placed placed) {
        List<Component> lines = new ArrayList<>();
        lines.add(n.output.name().copy().withStyle(ChatFormatting.WHITE));
        lines.add(Component.literal(statusText(n)).withStyle(ChatFormatting.GRAY));
        if (placed.forParent() >= 0 && placed.shown() != n.output.amount) {
            String parentName = byId.containsKey(placed.forParent()) ? byId.get(placed.forParent()).output.name().getString() : "?";
            lines.add(Component.literal(n.output.withAmount(placed.shown()).formatAmount() + " of " + n.output.formatAmount() + " total goes to " + parentName)
                    .withStyle(ChatFormatting.GRAY));
        } else {
            lines.add(Component.literal("Total: " + n.output.formatAmount()).withStyle(ChatFormatting.GRAY));
        }
        if (n.kind != TreeNode.Kind.STORAGE) {
            int finished = Math.max(0, n.totalCrafts - n.craftsRemaining - n.inMachine);
            lines.add(Component.literal("Crafts: " + finished + " done, " + n.inMachine + " in machine, " + n.craftsRemaining + " left of " + n.totalCrafts)
                    .withStyle(ChatFormatting.GRAY));
            lines.add(Component.literal("Crafter: ").withStyle(ChatFormatting.DARK_GRAY).append(n.crafterName.copy().withStyle(ChatFormatting.GRAY)));
            if (n.kind == TreeNode.Kind.PROCESSING) {
                lines.add(Component.literal("Machine: ").withStyle(ChatFormatting.DARK_GRAY).append(n.machineName.copy().withStyle(ChatFormatting.GRAY)));
            }
        }
        lines.add(Component.literal("Click for details").withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.ITALIC));
        return lines;
    }

    private static String statusText(TreeNode n) {
        return switch (n.status) {
            case DONE -> "Done";
            case TODO -> "Waiting to start";
            case ACTIVE -> "Crafting";
            case IN_MACHINE -> "In machine";
            case LOCKED -> "Crafter locked, waiting";
            case PROBLEM -> "Machine missing or not accepting inputs";
            case STORAGE -> "Taken from storage";
            case WAITING_STORAGE -> "Not enough in storage yet";
        };
    }

    // ---------------------------------------------------------------- popup

    private boolean inPopup(double mx, double my) {
        if (inspect < 0 || !byId.containsKey(inspect)) {
            return false;
        }
        int px = popupX();
        int py = popupY();
        return mx >= px && mx < px + POPUP_W && my >= py && my < py + popupHeight(byId.get(inspect));
    }

    private SyncData.MachineInfo machineFor(TreeNode n) {
        return data != null && data.machine != null && data.machine.nodeId() == n.id ? data.machine : null;
    }

    private int recipeRows(int count) {
        return Math.max(1, (count + 6) / 7);
    }

    private int popupHeight(TreeNode n) {
        int h = 24; // header
        h += 12; // status
        if (n.kind != TreeNode.Kind.STORAGE) {
            h += 12; // crafts
            h += 12; // crafter
            if (n.kind == TreeNode.Kind.PROCESSING) {
                h += 20; // machine row
            }
            h += 12 + recipeRows(n.inputs.size()) * SLOT + 4 + SLOT + 4; // recipe label, inputs, arrow row of outputs
        }
        SyncData.MachineInfo m = machineFor(n);
        if (m != null) {
            h += 12;
            int slotRows = (m.slots().size() + 8) / 9;
            h += slotRows * SLOT;
            h += m.tanks().size() * 10;
            if (m.slots().isEmpty() && m.tanks().isEmpty()) {
                h += 10;
            }
            h += 4;
        } else if (n.kind == TreeNode.Kind.PROCESSING) {
            h += 12;
        }
        return h + 4;
    }

    /** Returns the stack under the mouse, for the tooltip. */
    private ItemStack renderPopup(GuiGraphics g, TreeNode n, int mx, int my) {
        int x = popupX();
        int y = popupY();
        int h = popupHeight(n);
        ItemStack hover = ItemStack.EMPTY;

        g.pose().pushPose();
        // Above the canvas items, which the item renderer lifts to z=150.
        g.pose().translate(0, 0, 300);
        g.fill(x - 1, y - 1, x + POPUP_W + 1, y + h + 1, 0xFF1B1B1B);
        g.fill(x, y, x + POPUP_W, y + h, 0xF02A2533);
        g.fill(x, y, x + POPUP_W, y + 22, 0xFF3A3346);
        renderIngredient(g, n.output, x + 4, y + 3);
        g.drawString(font, font.plainSubstrByWidth(n.output.name().getString(), POPUP_W - 28), x + 24, y + 7, 0xFF7FE0FF, false);
        int cy = y + 26;

        g.drawString(font, statusText(n), x + 6, cy, statusTextColor(n.status), false);
        cy += 12;
        if (n.kind != TreeNode.Kind.STORAGE) {
            int finished = Math.max(0, n.totalCrafts - n.craftsRemaining - n.inMachine);
            g.drawString(font, finished + "/" + n.totalCrafts + " crafts, " + n.inMachine + " in machine", x + 6, cy, 0xFFCFCFCF, false);
            cy += 12;
            String crafter = n.crafterName.getString() + " @ " + n.crafterPos.getX() + " " + n.crafterPos.getY() + " " + n.crafterPos.getZ();
            g.drawString(font, font.plainSubstrByWidth(crafter, POPUP_W - 12), x + 6, cy, 0xFF9F9F9F, false);
            cy += 12;
            if (n.kind == TreeNode.Kind.PROCESSING) {
                g.fill(x + 5, cy, x + 23, cy + 18, 0xFF8B8B8B);
                if (!n.machineIcon.isEmpty()) {
                    g.renderItem(n.machineIcon, x + 6, cy + 1);
                }
                g.drawString(font, font.plainSubstrByWidth(n.machineName.getString(), POPUP_W - 34), x + 28, cy + 5, 0xFFFFFFFF, false);
                cy += 20;
            }

            g.drawString(font, "Per craft", x + 6, cy, 0xFF9F9F9F, false);
            cy += 12;
            int col = 0;
            int rowY = cy;
            for (TreeNode.Edge e : n.inputs) {
                int sx = x + 6 + col * SLOT;
                if (slot(g, e.perCraft(), sx, rowY, mx, my)) {
                    hover = e.perCraft().isFluid() ? ItemStack.EMPTY : e.perCraft().item;
                }
                if (++col == 7) {
                    col = 0;
                    rowY += SLOT;
                }
            }
            cy += recipeRows(n.inputs.size()) * SLOT + 4;
            g.drawString(font, "→", x + 8, cy + 5, 0xFFFFFFFF, false);
            int ox = x + 20;
            for (Ingredient out : n.outputsPerCraft) {
                if (ox + SLOT > x + POPUP_W - 4) {
                    break;
                }
                if (slot(g, out, ox, cy, mx, my)) {
                    hover = out.isFluid() ? ItemStack.EMPTY : out.item;
                }
                ox += SLOT;
            }
            cy += SLOT + 4;
        }

        SyncData.MachineInfo m = machineFor(n);
        if (m != null) {
            g.drawString(font, "Machine contents", x + 6, cy, 0xFF9F9F9F, false);
            cy += 12;
            for (int i = 0; i < m.slots().size(); i++) {
                int sx = x + 6 + (i % 9) * SLOT;
                int sy = cy + (i / 9) * SLOT;
                g.fill(sx, sy, sx + SLOT - 1, sy + SLOT - 1, 0xFF8B8B8B);
                g.fill(sx + 1, sy + 1, sx + SLOT - 1, sy + SLOT - 1, 0xFF6F6F6F);
                ItemStack stack = m.slots().get(i);
                if (!stack.isEmpty()) {
                    g.renderItem(stack, sx, sy);
                    g.renderItemDecorations(font, stack, sx, sy);
                    if (mx >= sx && mx < sx + SLOT && my >= sy && my < sy + SLOT) {
                        hover = stack;
                    }
                }
            }
            cy += ((m.slots().size() + 8) / 9) * SLOT;
            for (Ingredient tank : m.tanks()) {
                String line = tank.name().getString() + ": " + tank.formatAmount();
                g.drawString(font, font.plainSubstrByWidth(line, POPUP_W - 12), x + 6, cy + 1, 0xFF8FC8FF, false);
                cy += 10;
            }
            if (m.slots().isEmpty() && m.tanks().isEmpty()) {
                g.drawString(font, "No inventory exposed", x + 6, cy, 0xFF707070, false);
            }
        } else if (n.kind == TreeNode.Kind.PROCESSING) {
            g.drawString(font, "Loading machine contents...", x + 6, cy, 0xFF707070, false);
        }
        g.pose().popPose();
        return hover;
    }

    /** Draws one ingredient slot and reports whether the mouse is over it. */
    private boolean slot(GuiGraphics g, Ingredient ing, int sx, int sy, int mx, int my) {
        g.fill(sx, sy, sx + SLOT - 1, sy + SLOT - 1, 0xFF8B8B8B);
        g.fill(sx + 1, sy + 1, sx + SLOT - 1, sy + SLOT - 1, 0xFF6F6F6F);
        renderIngredient(g, ing, sx, sy);
        String amount = ing.isFluid() ? Fmt.count(ing.amount) : ing.amount > 1 ? Fmt.count(ing.amount) : "";
        if (!amount.isEmpty()) {
            g.pose().pushPose();
            g.pose().translate(0, 0, 200);
            float scale = 0.75f;
            int w = (int) (font.width(amount) * scale);
            g.pose().translate(sx + 17 - w, sy + 11, 0);
            g.pose().scale(scale, scale, 1f);
            g.drawString(font, amount, 0, 0, 0xFFFFFFFF, true);
            g.pose().popPose();
        }
        return mx >= sx && mx < sx + SLOT && my >= sy && my < sy + SLOT;
    }

    private static int statusTextColor(NodeStatus s) {
        return switch (s) {
            case IN_MACHINE -> 0xFF8FE07F;
            case PROBLEM, WAITING_STORAGE -> 0xFFFF8080;
            case LOCKED -> 0xFFFFC060;
            case ACTIVE -> 0xFFFFF08F;
            default -> 0xFFCFCFCF;
        };
    }

    // ---------------------------------------------------------------- drawing helpers

    private void drawSmall(GuiGraphics g, String text, int x, int y, int color) {
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        g.pose().scale(0.75f, 0.75f, 1f);
        g.drawString(font, text, 0, 0, color, false);
        g.pose().popPose();
    }

    static void renderIngredient(GuiGraphics g, Ingredient ing, int x, int y) {
        if (!ing.isFluid()) {
            g.renderItem(ing.item, x, y);
            return;
        }
        IClientFluidTypeExtensions ext = IClientFluidTypeExtensions.of(ing.fluid.getFluid());
        ResourceLocation texture = ext.getStillTexture(ing.fluid);
        if (texture == null) {
            return;
        }
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(texture);
        int tint = ext.getTintColor(ing.fluid);
        float a = ((tint >>> 24) & 0xFF) / 255f;
        RenderSystem.setShaderColor(((tint >> 16) & 0xFF) / 255f, ((tint >> 8) & 0xFF) / 255f, (tint & 0xFF) / 255f, a == 0 ? 1f : a);
        RenderSystem.enableBlend();
        g.blit(x, y, 0, 16, 16, sprite);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
    }

    private record Style(int fill, int border, int text) {
        static Style of(NodeStatus s) {
            return switch (s) {
                case DONE -> new Style(0xFFDADADA, 0xFFB5B5B5, 0xFF8C8C8C);
                case TODO -> new Style(0xFFFFFFFF, 0xFF9A9A9A, TEXT);
                case ACTIVE -> new Style(0xFFF8F1B8, 0xFFC9B95A, TEXT);
                case IN_MACHINE -> new Style(0xFFB4E7A8, 0xFF5DA651, TEXT);
                case LOCKED -> new Style(0xFFF6D29C, 0xFFC9913F, TEXT);
                case PROBLEM -> new Style(0xFFF4B0B0, 0xFFC05050, TEXT);
                case STORAGE -> new Style(0xFFE2E2E2, 0xFFB0B0B0, 0xFF505050);
                case WAITING_STORAGE -> new Style(0xFFF9C9A8, 0xFFC77B48, TEXT);
            };
        }
    }
}
