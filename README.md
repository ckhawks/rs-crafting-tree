# RS Crafting Tree

Forge 1.20.1 addon for Refined Storage 1.12.x. It shows a running autocrafting job as a live
recipe tree.

![Crafting tree mid-job](docs/tree.png)

Open any Crafting Monitor (block or wireless) and press **Tree** to the right of the GUI.

- Left: every task on the network, with progress and how long it has run.
- Right: the selected task. The requested item is on the far right and raw materials are on the left.
- Box colour is live state: in machine, crafting, to do, crafter locked, machine problem,
  short in storage, done. Finished steps stay on screen as Done.
- The dark strip under a processing step names the machine its crafter pushes into.
- Click a box for details: recipe per craft, crafter position, and the live contents of the
  machine's inventory and tanks.
- **View: Tree** gives every consumer its own copy of a sub-recipe, with amounts split per
  consumer, so lines never cross. **View: Graph** shows one box per pattern instead. Jobs that
  would expand past 600 boxes fall back to Graph.
- Drag to pan, scroll to zoom, press F to fit. Esc closes the detail panel, then goes back to the monitor.
- **Cancel task** asks for a second click before it cancels.

Both server and client need the mod. The server builds the tree; the client only draws it.

## How it works

RS stores a task as a flat map from pattern to node, with no parent links, and drops each node
once its crafts finish. The server reads those nodes by reflection (`server/TreeBuilder`),
rebuilds the links by matching each node's inputs to the other nodes' outputs, and freezes the
structure the first time it sees a task (`server/TaskSnapshots`), so finished steps can still
be drawn. Sessions are tied to the player's open crafting monitor menu (`server/Sessions`), and
the server syncs twice a second.

The layout lives in `client/TreeLayout` and has no Minecraft dependencies:
- **Tree view:** tidy tree. Each sub-recipe gets its own vertical band, and each parent is
  centred on its inputs.
- **Graph view:** layered (Sugiyama) layout. Long edges get routing points, crossings are
  reduced with barycenter sweeps plus neighbour swaps, and boxes are placed by isotonic
  regression. Edges into one box share a bus.

## Limits

- Built against RS 1.12.4. Other 1.12.x versions should work. If RS renames the private fields
  this mod reads, the tree turns off and logs one error instead of crashing.
- A task loaded from a save after a restart has already lost the nodes that finished before
  the restart, so those steps don't show.
- When RS takes part of an ingredient from storage and crafts the rest, the edge goes to the
  crafting step and shows the full amount.

## End-to-end test

```
./gradlew runClient -Pdevtest
```

Opens the dev client into the `run/saves/rstree-test` world. The test builds an RS network next to
the player (creative controller, storage block, crafter on a furnace, importer), requests 4
sticky pistons, opens the Crafting Monitor, clicks Tree, inspects the furnace step, toggles
views, and logs the server's tree. Screenshots go to `run/screenshots/rstree-*.png`, then the
client quits. The test code is in `com.rstree.devtest` and is left out of the release jar.

## Build

```
./gradlew build
```

Needs JDK 17. Refined Storage 1.12.4 is pulled from Modrinth's maven at build time and is not
bundled. The output is `build/libs/rstree-1.20.1-<version>.jar`.
