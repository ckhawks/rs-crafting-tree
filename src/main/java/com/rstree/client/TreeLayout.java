package com.rstree.client;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layered (Sugiyama-style) left-to-right layout.
 *
 * <ol>
 *   <li>Layers: the requested item is the rightmost column. Every ingredient sits one column
 *       left of its furthest-left consumer, so all edges point rightwards.</li>
 *   <li>Edges that skip columns get invisible routing points in each skipped column. These
 *       reserve space, so a long edge runs in its own gap instead of behind other boxes.
 *       Edges leaving the same ingredient share their routing points and split late.</li>
 *   <li>Order within each column starts from a depth-first walk of the recipe, which keeps
 *       each sub-recipe together, then barycenter sweeps cut down crossings. The ordering
 *       with the fewest crossings wins.</li>
 *   <li>Vertical positions: alternating sweeps pull each box toward the average of its
 *       neighbours while keeping the order and spacing, via weighted isotonic regression.
 *       The last sweep runs leaves to root, so every step ends up centred on its inputs.</li>
 *   <li>Edge routing: orthogonal lines. All edges entering one box share a vertical bus in
 *       the gap before it, and each bus gets its own lane so buses do not overlap.</li>
 * </ol>
 */
final class TreeLayout {
    static final int NODE_W = 124;
    static final int NODE_H = 24;
    static final int STRIP_H = 10;
    static final int COL_GAP = 76;
    static final int ROW_GAP = 8;
    /** Space at the left of each gap kept free for the "N needed" labels. */
    static final int LABEL_ROOM = 42;

    private static final int DUMMY_H = 2;
    private static final int ORDER_SWEEPS = 12;
    private static final int PLACE_SWEEPS = 6;

    record Box(int x, int y, int w, int h) {
        int right() {
            return x + w;
        }

        int centerY() {
            return y + NODE_H / 2;
        }

        boolean contains(double px, double py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    /** Axis-aligned polyline for one parent/child edge, child end first. */
    record Path(int parentId, int childId, int[] xs, int[] ys) {
    }

    /**
     * One box on screen.
     *
     * @param nodeId    the real node this box shows
     * @param forParent -1 for a box that serves every consumer; otherwise the one consumer this copy feeds
     * @param shown     amount to print in the box: the node's total, or this copy's share
     * @param needed    amount the consumer(s) take, for the edge label; -1 for the root
     */
    record Placed(int nodeId, int forParent, long shown, long needed, Box box) {
    }

    final List<Placed> placed = new ArrayList<>();
    final List<Path> paths = new ArrayList<>();
    /** True when Tree view was asked for but the job was too big to expand, so Graph view was used. */
    boolean expandFellBack;
    int minX;
    int minY;
    int maxX;
    int maxY;

    /** Layout vertex: a real node, or a routing point on a long edge. */
    private static final class V {
        final int id;
        final boolean dummy;
        final int layer;
        final double h;
        final List<V> ups = new ArrayList<>();
        final List<V> downs = new ArrayList<>();
        double y;
        double order;

        V(int id, boolean dummy, int layer, double h) {
            this.id = id;
            this.dummy = dummy;
            this.layer = layer;
            this.h = h;
        }

        double center() {
            return dummy ? y + h / 2 : y + NODE_H / 2.0;
        }

        double weight() {
            // Routing points weigh more so long edges stay straight.
            return dummy ? 4 : 1;
        }
    }

    /**
     * Layout input. No Minecraft types, so the algorithm can be exercised outside the game.
     *
     * @param amounts amount taken from each child, parallel to {@code children}
     * @param total   total this node produces over the whole job
     * @param split   storage leaf: in Graph view, give each consumer its own copy
     */
    record Item(int id, int height, List<Integer> children, List<Long> amounts, long total, boolean split) {
        static Item plain(int id, int height, List<Integer> children) {
            return new Item(id, height, children, List.of(), 0, false);
        }
    }

    /** Above this many boxes Tree view gives up and shows the Graph view instead. */
    static final int MAX_EXPANDED = 600;

    private record Origin(int realId, int forParent, long shown, long needed) {
    }

    /**
     * @param expand Tree view: every consumer gets its own copy of each sub-recipe, with amounts
     *               scaled to its share, so no edge ever crosses another. Graph view (false) keeps one
     *               box per step, but still gives storage leaves one copy per consumer: a raw material
     *               used in five places would otherwise drag five long edges across the whole graph.
     */
    static TreeLayout compute(List<Item> input, boolean expand) {
        TreeLayout out = new TreeLayout();
        if (input.isEmpty()) {
            return out;
        }
        Map<Integer, Item> original = new LinkedHashMap<>();
        for (Item n : input) {
            original.put(n.id(), n);
        }
        Map<Integer, Origin> origin = new HashMap<>();
        List<Item> nodes = null;
        if (expand) {
            nodes = expandAll(input, original, origin);
            if (nodes == null) {
                out.expandFellBack = true;
                origin.clear();
            }
        }
        if (nodes == null) {
            nodes = splitLeaves(input, original, origin);
        }
        Map<Integer, Item> byId = new LinkedHashMap<>();
        for (Item n : nodes) {
            byId.put(n.id, n);
        }

        Map<Integer, Integer> layerOf = layers(nodes, byId);
        int maxLayer = 0;
        for (int l : layerOf.values()) {
            maxLayer = Math.max(maxLayer, l);
        }

        // Real vertices.
        Map<Integer, V> real = new HashMap<>();
        for (Item n : nodes) {
            real.put(n.id(), new V(n.id(), false, layerOf.get(n.id()), n.height()));
        }

        // Edges, with shared routing points per (child, layer).
        Map<Long, V> dummies = new HashMap<>();
        Map<Long, List<V>> chains = new LinkedHashMap<>();
        int dummyIds = -1;
        for (Item p : nodes) {
            V pv = real.get(p.id());
            for (int childId : p.children()) {
                V cv = real.get(childId);
                if (cv == null || cv.layer <= pv.layer) {
                    continue;
                }
                List<V> chain = new ArrayList<>();
                chain.add(cv);
                for (int l = cv.layer - 1; l > pv.layer; l--) {
                    long key = ((long) cv.id << 20) ^ l;
                    V d = dummies.get(key);
                    if (d == null) {
                        d = new V(dummyIds--, true, l, DUMMY_H);
                        dummies.put(key, d);
                    }
                    chain.add(d);
                }
                chain.add(pv);
                chains.put(((long) p.id() << 32) | (childId & 0xFFFFFFFFL), chain);
                // Link consecutive vertices, right (up) to left (down), without duplicates.
                for (int i = chain.size() - 1; i > 0; i--) {
                    V up = chain.get(i);
                    V down = chain.get(i - 1);
                    if (!up.downs.contains(down)) {
                        up.downs.add(down);
                        down.ups.add(up);
                    }
                }
            }
        }

        List<List<V>> columns = new ArrayList<>();
        for (int l = 0; l <= maxLayer; l++) {
            columns.add(new ArrayList<>());
        }
        initialOrder(nodes, real, columns);
        boolean tidy = expand && !out.expandFellBack;
        if (tidy) {
            // A real tree: give each sub-recipe its own vertical band. Bands never overlap, so
            // neither do edges.
            double cursor = 0;
            for (V root : columns.get(0)) {
                cursor = tidyPlace(root, cursor) + ROW_GAP * 3;
            }
        } else {
            reduceCrossings(columns);
            assignY(columns);
        }

        int colStride = NODE_W + COL_GAP;
        for (V v : real.values()) {
            int x = (maxLayer - v.layer) * colStride;
            Origin o = origin.get(v.id);
            out.placed.add(new Placed(o.realId(), o.forParent(), o.shown(), o.needed(), new Box(x, (int) Math.round(v.y), NODE_W, (int) v.h)));
        }

        // One bus lane per (target vertex) in each gap.
        Map<V, Integer> laneX = new HashMap<>();
        for (int l = 0; l < maxLayer; l++) {
            List<V> targets = new ArrayList<>();
            for (V b : columns.get(l)) {
                boolean bends = false;
                for (V a : b.downs) {
                    if (Math.round(a.center()) != Math.round(b.center())) {
                        bends = true;
                        break;
                    }
                }
                if (bends) {
                    targets.add(b);
                }
            }
            targets.sort(Comparator.comparingDouble(V::center));
            int gapRight = (maxLayer - l) * colStride;
            int usable = COL_GAP - LABEL_ROOM - 8;
            int spacing = targets.size() <= 1 ? 0 : Math.max(2, Math.min(6, usable / (targets.size() - 1)));
            for (int i = 0; i < targets.size(); i++) {
                laneX.put(targets.get(i), tidy ? gapRight - 12 : gapRight - 8 - i * spacing);
            }
        }

        for (Map.Entry<Long, List<V>> e : chains.entrySet()) {
            int parentId = origin.get((int) (e.getKey() >> 32)).realId();
            int childId = origin.get((int) (long) e.getKey()).realId();
            List<V> chain = e.getValue();
            List<Integer> xs = new ArrayList<>();
            List<Integer> ys = new ArrayList<>();
            V first = chain.get(0);
            int x = (maxLayer - first.layer) * colStride + NODE_W;
            int y = (int) Math.round(first.center());
            xs.add(x);
            ys.add(y);
            for (int i = 1; i < chain.size(); i++) {
                V b = chain.get(i);
                int bx = (maxLayer - b.layer) * colStride;
                int by = (int) Math.round(b.center());
                if (by != y) {
                    int lane = laneX.getOrDefault(b, bx - 8);
                    xs.add(lane);
                    ys.add(y);
                    xs.add(lane);
                    ys.add(by);
                }
                xs.add(bx);
                ys.add(by);
                if (b.dummy) {
                    // Run straight through the column the routing point reserved.
                    xs.add(bx + NODE_W);
                    ys.add(by);
                }
                y = by;
            }
            out.paths.add(new Path(parentId, childId, toArray(xs), toArray(ys)));
        }

        out.minX = Integer.MAX_VALUE;
        out.minY = Integer.MAX_VALUE;
        out.maxX = Integer.MIN_VALUE;
        out.maxY = Integer.MIN_VALUE;
        for (Placed pl : out.placed) {
            Box b = pl.box();
            out.minX = Math.min(out.minX, b.x);
            out.minY = Math.min(out.minY, b.y);
            out.maxX = Math.max(out.maxX, b.x + b.w);
            out.maxY = Math.max(out.maxY, b.y + b.h);
        }
        return out;
    }

    private static Map<Integer, Integer> parentCounts(List<Item> input) {
        Map<Integer, Integer> parentCount = new HashMap<>();
        for (Item n : input) {
            for (int c : new HashSet<>(n.children())) {
                parentCount.merge(c, 1, Integer::sum);
            }
        }
        return parentCount;
    }

    private static Map<Integer, Long> neededTotals(List<Item> input) {
        Map<Integer, Long> needed = new HashMap<>();
        for (Item n : input) {
            for (int i = 0; i < n.children().size(); i++) {
                long amount = i < n.amounts().size() ? n.amounts().get(i) : 0;
                needed.merge(n.children().get(i), amount, Long::sum);
            }
        }
        return needed;
    }

    private static List<Item> splitLeaves(List<Item> input, Map<Integer, Item> original, Map<Integer, Origin> origin) {
        int nextId = 0;
        for (Item n : input) {
            nextId = Math.max(nextId, n.id() + 1);
        }
        Map<Integer, Integer> parentCount = parentCounts(input);
        Map<Integer, Long> needed = neededTotals(input);
        Set<Integer> claimed = new HashSet<>();
        List<Item> nodes = new ArrayList<>();
        for (Item n : input) {
            boolean splitLeaf = n.split() && n.children().isEmpty();
            if (splitLeaf && parentCount.getOrDefault(n.id(), 0) == 0) {
                origin.put(n.id(), new Origin(n.id(), -1, n.total(), -1));
                nodes.add(Item.plain(n.id(), n.height(), List.of()));
            }
        }
        for (Item n : input) {
            if (n.split() && n.children().isEmpty()) {
                continue;
            }
            List<Integer> children = new ArrayList<>(n.children().size());
            for (int i = 0; i < n.children().size(); i++) {
                int c = n.children().get(i);
                Item child = original.get(c);
                if (child != null && child.split() && child.children().isEmpty()) {
                    int layoutId = claimed.add(c) ? c : nextId++;
                    long amount = i < n.amounts().size() ? n.amounts().get(i) : child.total();
                    origin.put(layoutId, new Origin(c, n.id(), amount, amount));
                    nodes.add(Item.plain(layoutId, child.height(), List.of()));
                    children.add(layoutId);
                } else {
                    children.add(c);
                }
            }
            long need = parentCount.getOrDefault(n.id(), 0) == 0 ? -1 : needed.getOrDefault(n.id(), 0L);
            origin.put(n.id(), new Origin(n.id(), -1, n.total(), need));
            nodes.add(Item.plain(n.id(), n.height(), children));
        }
        return nodes;
    }

    /** Null when the expansion would exceed {@link #MAX_EXPANDED} boxes. */
    private static List<Item> expandAll(List<Item> input, Map<Integer, Item> original, Map<Integer, Origin> origin) {
        Map<Integer, Integer> parentCount = parentCounts(input);
        List<Item> nodes = new ArrayList<>();
        int[] nextId = {0};
        for (Item n : input) {
            nextId[0] = Math.max(nextId[0], n.id() + 1);
        }
        for (Item root : input) {
            if (parentCount.getOrDefault(root.id(), 0) != 0) {
                continue;
            }
            origin.put(root.id(), new Origin(root.id(), -1, root.total(), -1));
            if (!expandInto(root, root.id(), 1.0, original, origin, nodes, nextId, new HashSet<>())) {
                return null;
            }
        }
        return nodes;
    }

    private static boolean expandInto(Item item, int layoutId, double scale, Map<Integer, Item> original,
                                      Map<Integer, Origin> origin, List<Item> nodes, int[] nextId, Set<Integer> path) {
        if (nodes.size() >= MAX_EXPANDED) {
            return false;
        }
        path.add(item.id());
        List<Integer> children = new ArrayList<>();
        for (int i = 0; i < item.children().size(); i++) {
            Item child = original.get(item.children().get(i));
            if (child == null || path.contains(child.id())) {
                continue;
            }
            long amount = Math.round((i < item.amounts().size() ? item.amounts().get(i) : 0) * scale);
            int childLayoutId = nextId[0]++;
            origin.put(childLayoutId, new Origin(child.id(), item.id(), amount, amount));
            children.add(childLayoutId);
            double childScale = child.total() > 0 ? (double) amount / child.total() : 0;
            if (!expandInto(child, childLayoutId, childScale, original, origin, nodes, nextId, path)) {
                return false;
            }
        }
        path.remove(item.id());
        nodes.add(Item.plain(layoutId, item.height(), children));
        return true;
    }

    private static int[] toArray(List<Integer> list) {
        int[] a = new int[list.size()];
        for (int i = 0; i < a.length; i++) {
            a[i] = list.get(i);
        }
        return a;
    }

    // ---------------------------------------------------------------- layering

    /** Longest path from the roots, in Kahn order. Layer 0 is the root column. */
    private static Map<Integer, Integer> layers(List<Item> nodes, Map<Integer, Item> byId) {
        Map<Integer, Integer> parentsLeft = new HashMap<>();
        for (Item n : nodes) {
            parentsLeft.putIfAbsent(n.id(), 0);
            Set<Integer> seen = new HashSet<>();
            for (int c : n.children()) {
                if (byId.containsKey(c) && seen.add(c)) {
                    parentsLeft.merge(c, 1, Integer::sum);
                }
            }
        }
        Map<Integer, Integer> layer = new HashMap<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (Item n : nodes) {
            if (parentsLeft.get(n.id()) == 0) {
                layer.put(n.id(), 0);
                queue.add(n.id());
            }
        }
        while (!queue.isEmpty()) {
            int id = queue.poll();
            Set<Integer> seen = new HashSet<>();
            for (int c : byId.get(id).children()) {
                if (!byId.containsKey(c) || !seen.add(c)) {
                    continue;
                }
                layer.merge(c, layer.get(id) + 1, Math::max);
                if (parentsLeft.merge(c, -1, Integer::sum) == 0) {
                    queue.add(c);
                }
            }
        }
        // Nodes on a cycle never reach zero; RS should not produce one, but keep them visible.
        int fallback = layer.values().stream().mapToInt(Integer::intValue).max().orElse(0) + 1;
        for (Item n : nodes) {
            layer.putIfAbsent(n.id(), fallback);
        }
        return layer;
    }

    // ---------------------------------------------------------------- ordering

    /** Depth-first walk from the root in recipe order, so each sub-recipe starts out contiguous. */
    private static void initialOrder(List<Item> nodes, Map<Integer, V> real, List<List<V>> columns) {
        Set<V> visited = new HashSet<>();
        for (Item n : nodes) {
            V v = real.get(n.id());
            if (v.ups.isEmpty()) {
                dfs(v, visited, columns);
            }
        }
        for (Item n : nodes) {
            dfs(real.get(n.id()), visited, columns);
        }
        for (List<V> column : columns) {
            for (int i = 0; i < column.size(); i++) {
                column.get(i).order = i;
            }
        }
    }

    private static void dfs(V start, Set<V> visited, List<List<V>> columns) {
        ArrayDeque<V> stack = new ArrayDeque<>();
        stack.push(start);
        while (!stack.isEmpty()) {
            V v = stack.pop();
            if (!visited.add(v)) {
                continue;
            }
            columns.get(v.layer).add(v);
            for (int i = v.downs.size() - 1; i >= 0; i--) {
                stack.push(v.downs.get(i));
            }
        }
    }

    private static void reduceCrossings(List<List<V>> columns) {
        List<List<V>> best = snapshot(columns);
        int bestCrossings = crossings(columns);
        for (int sweep = 0; sweep < ORDER_SWEEPS && bestCrossings > 0; sweep++) {
            if (sweep % 2 == 0) {
                for (int l = 1; l < columns.size(); l++) {
                    sortByBarycenter(columns.get(l), true);
                }
            } else {
                for (int l = columns.size() - 2; l >= 0; l--) {
                    sortByBarycenter(columns.get(l), false);
                }
            }
            transpose(columns);
            int c = crossings(columns);
            if (c < bestCrossings) {
                bestCrossings = c;
                best = snapshot(columns);
            }
        }
        for (int l = 0; l < columns.size(); l++) {
            columns.get(l).clear();
            columns.get(l).addAll(best.get(l));
            for (int i = 0; i < columns.get(l).size(); i++) {
                columns.get(l).get(i).order = i;
            }
        }
    }

    /** Swaps neighbours in a column whenever that removes crossings with both adjacent columns. */
    private static void transpose(List<List<V>> columns) {
        boolean improved = true;
        for (int round = 0; round < 8 && improved; round++) {
            improved = false;
            for (List<V> column : columns) {
                for (int i = 0; i + 1 < column.size(); i++) {
                    V u = column.get(i);
                    V v = column.get(i + 1);
                    if (pairCrossings(v, u) < pairCrossings(u, v)) {
                        column.set(i, v);
                        column.set(i + 1, u);
                        u.order = i + 1;
                        v.order = i;
                        improved = true;
                    }
                }
            }
        }
    }

    /** Crossings between the edges of u and v when u sits directly above v. */
    private static int pairCrossings(V u, V v) {
        return pairCrossings(u.ups, v.ups) + pairCrossings(u.downs, v.downs);
    }

    private static int pairCrossings(List<V> a, List<V> b) {
        int count = 0;
        for (V x : a) {
            for (V y : b) {
                if (x.order > y.order) {
                    count++;
                }
            }
        }
        return count;
    }

    private static void sortByBarycenter(List<V> column, boolean useUps) {
        Map<V, Double> key = new HashMap<>();
        for (V v : column) {
            List<V> neighbours = useUps ? v.ups : v.downs;
            if (neighbours.isEmpty()) {
                key.put(v, v.order);
                continue;
            }
            double sum = 0;
            for (V n : neighbours) {
                sum += n.order;
            }
            key.put(v, sum / neighbours.size());
        }
        // Stable sort, so ties keep the depth-first (recipe) order.
        column.sort(Comparator.comparingDouble(key::get));
        for (int i = 0; i < column.size(); i++) {
            column.get(i).order = i;
        }
    }

    private static List<List<V>> snapshot(List<List<V>> columns) {
        List<List<V>> copy = new ArrayList<>(columns.size());
        for (List<V> c : columns) {
            copy.add(new ArrayList<>(c));
        }
        return copy;
    }

    private static int crossings(List<List<V>> columns) {
        int total = 0;
        for (int l = 0; l + 1 < columns.size(); l++) {
            List<int[]> edges = new ArrayList<>();
            for (V up : columns.get(l)) {
                for (V down : up.downs) {
                    edges.add(new int[]{(int) up.order, (int) down.order});
                }
            }
            for (int i = 0; i < edges.size(); i++) {
                for (int j = i + 1; j < edges.size(); j++) {
                    int[] a = edges.get(i);
                    int[] b = edges.get(j);
                    if ((a[0] - b[0]) * (a[1] - b[1]) < 0) {
                        total++;
                    }
                }
            }
        }
        return total;
    }

    // ---------------------------------------------------------------- vertical placement

    /**
     * Classic tidy tree: children stacked in recipe order, parent centred between its first and
     * last child. Returns the bottom of the band the subtree occupies.
     */
    private static double tidyPlace(V v, double top) {
        if (v.downs.isEmpty()) {
            v.y = top;
            return top + v.h;
        }
        double cursor = top;
        double bottom = top;
        for (V child : v.downs) {
            bottom = tidyPlace(child, cursor);
            cursor = bottom + ROW_GAP;
        }
        double first = v.downs.get(0).center();
        double last = v.downs.get(v.downs.size() - 1).center();
        v.y = (first + last) / 2 - NODE_H / 2.0;
        return Math.max(bottom, v.y + v.h);
    }

    private static void assignY(List<List<V>> columns) {
        for (List<V> column : columns) {
            double y = 0;
            for (V v : column) {
                v.y = y;
                y += v.h + ROW_GAP;
            }
        }
        for (int sweep = 0; sweep < PLACE_SWEEPS; sweep++) {
            boolean towardRoot = sweep % 2 == 0;
            if (towardRoot) {
                for (int l = columns.size() - 2; l >= 0; l--) {
                    place(columns.get(l), false);
                }
            } else {
                for (int l = 1; l < columns.size(); l++) {
                    place(columns.get(l), true);
                }
            }
        }
        // Finish leaves-to-root so each step sits centred on its inputs.
        for (int l = columns.size() - 2; l >= 0; l--) {
            place(columns.get(l), false);
        }
    }

    /**
     * Moves each vertex toward the mean centre of its neighbours on one side while keeping
     * column order and minimum spacing. With offsets o_i (sum of the heights and gaps above
     * vertex i), the constraint top_{i+1} >= top_i + h_i + gap becomes z_i = top_i - o_i
     * non-decreasing, so the best fit is a weighted isotonic regression (pool adjacent violators).
     */
    private static void place(List<V> column, boolean useUps) {
        int n = column.size();
        if (n == 0) {
            return;
        }
        double[] target = new double[n];
        double[] weight = new double[n];
        double offset = 0;
        double[] offsets = new double[n];
        for (int i = 0; i < n; i++) {
            V v = column.get(i);
            List<V> neighbours = useUps ? v.ups : v.downs;
            double desiredCenter = v.center();
            if (!neighbours.isEmpty()) {
                double sum = 0;
                for (V nb : neighbours) {
                    sum += nb.center();
                }
                desiredCenter = sum / neighbours.size();
            }
            double desiredTop = desiredCenter - (v.dummy ? v.h / 2 : NODE_H / 2.0);
            offsets[i] = offset;
            target[i] = desiredTop - offset;
            weight[i] = neighbours.isEmpty() ? 0.25 : v.weight();
            offset += v.h + ROW_GAP;
        }
        double[] z = isotonic(target, weight);
        for (int i = 0; i < n; i++) {
            column.get(i).y = z[i] + offsets[i];
        }
    }

    private static double[] isotonic(double[] y, double[] w) {
        int n = y.length;
        double[] value = new double[n];
        double[] blockWeight = new double[n];
        int[] blockSize = new int[n];
        int blocks = 0;
        for (int i = 0; i < n; i++) {
            value[blocks] = y[i];
            blockWeight[blocks] = w[i];
            blockSize[blocks] = 1;
            blocks++;
            while (blocks > 1 && value[blocks - 2] > value[blocks - 1]) {
                double tw = blockWeight[blocks - 2] + blockWeight[blocks - 1];
                value[blocks - 2] = (value[blocks - 2] * blockWeight[blocks - 2] + value[blocks - 1] * blockWeight[blocks - 1]) / tw;
                blockWeight[blocks - 2] = tw;
                blockSize[blocks - 2] += blockSize[blocks - 1];
                blocks--;
            }
        }
        double[] out = new double[n];
        int idx = 0;
        for (int b = 0; b < blocks; b++) {
            for (int k = 0; k < blockSize[b]; k++) {
                out[idx++] = value[b];
            }
        }
        return out;
    }
}
