package com.rstree.devtest;

import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.rstree.RsTree;
import com.rstree.client.ClientHooks;
import com.rstree.client.TreeScreen;
import com.rstree.data.TreeNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.function.Consumer;

/** Drives {@link DevTest} from the dev client: a scripted run with screenshots, then quits. */
@Mod.EventBusSubscriber(modid = RsTree.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class DevTestClient {
    private static int ticks = -1;

    private DevTestClient() {
    }

    @SubscribeEvent
    public static void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !DevTest.enabled()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (mc.player == null || mc.level == null || server == null) {
            return;
        }
        ticks++;
        try {
            step(mc, server);
        } catch (RuntimeException e) {
            RsTree.LOG.error("[devtest] step failed at tick {}", ticks, e);
            mc.stop();
        }
    }

    private static void onServer(IntegratedServer server, Minecraft mc, Consumer<ServerPlayer> action) {
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(mc.player.getUUID());
            if (player != null) {
                try {
                    action.accept(player);
                } catch (RuntimeException e) {
                    RsTree.LOG.error("[devtest] server step failed", e);
                }
            }
        });
    }

    private static void step(Minecraft mc, IntegratedServer server) {
        switch (ticks) {
            case 40 -> onServer(server, mc, DevTest::build);
            case 80 -> onServer(server, mc, p -> DevTest.configure(p.serverLevel()));
            case 90 -> onServer(server, mc, p -> DevTest.stock(p.serverLevel()));
            case 100 -> onServer(server, mc, p -> DevTest.request(p.serverLevel(), 4));
            case 110 -> onServer(server, mc, DevTest::openMonitor);
            case 150 -> {
                shot(mc, "01-monitor");
                if (mc.screen instanceof CraftingMonitorScreen monitor) {
                    // Click where the button is drawn, through the same path a real click takes.
                    double[] c = ClientHooks.buttonCenter(monitor);
                    if (!ClientHooks.handleClick(monitor, c[0], c[1])) {
                        RsTree.LOG.error("[devtest] Tree button click missed");
                    }
                } else {
                    RsTree.LOG.error("[devtest] crafting monitor did not open, screen is {}", mc.screen);
                }
            }
            case 200 -> shot(mc, "02-tree-early");
            case 220 -> onServer(server, mc, p -> DevTest.logStatus(p.serverLevel()));
            case 240 -> {
                if (mc.screen instanceof TreeScreen tree) {
                    for (TreeNode n : tree.devNodes()) {
                        if (n.kind == TreeNode.Kind.PROCESSING) {
                            tree.devInspect(n.id);
                            break;
                        }
                    }
                } else {
                    RsTree.LOG.error("[devtest] tree screen not open, screen is {}", mc.screen);
                }
            }
            case 280 -> shot(mc, "03-inspect");
            case 290 -> {
                if (mc.screen instanceof TreeScreen tree) {
                    tree.devInspect(-1);
                    tree.devToggleView();
                }
            }
            case 320 -> shot(mc, "04-graph");
            case 330 -> {
                if (mc.screen instanceof TreeScreen tree) {
                    tree.devToggleView();
                }
            }
            case 700 -> {
                shot(mc, "05-mid");
                onServer(server, mc, p -> DevTest.logStatus(p.serverLevel()));
            }
            case 1300 -> {
                shot(mc, "06-late");
                onServer(server, mc, p -> DevTest.logStatus(p.serverLevel()));
            }
            case 1900 -> {
                shot(mc, "07-end");
                onServer(server, mc, p -> DevTest.logStatus(p.serverLevel()));
            }
            case 1960 -> {
                RsTree.LOG.info("[devtest] finished");
                mc.stop();
            }
            default -> {
            }
        }
    }

    private static void shot(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "rstree-" + name + ".png", mc.getMainRenderTarget(),
                msg -> RsTree.LOG.info("[devtest] screenshot {}: {}", name, msg.getString()));
    }
}
