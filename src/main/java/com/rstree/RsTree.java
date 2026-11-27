package com.rstree;

import com.rstree.net.Net;
import com.rstree.server.Sessions;
import com.rstree.server.TaskSnapshots;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(RsTree.MOD_ID)
public final class RsTree {
    public static final String MOD_ID = "rstree";
    public static final Logger LOG = LoggerFactory.getLogger("RS Crafting Tree");

    /** Server ticks between snapshot scans and session syncs. */
    private static final int SYNC_INTERVAL = 10;

    private int tickCounter;

    public RsTree() {
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::commonSetup);
        MinecraftForge.EVENT_BUS.addListener(this::onServerTick);
        MinecraftForge.EVENT_BUS.addListener(this::onLogout);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopped);
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(Net::register);
    }

    private void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (++tickCounter % SYNC_INTERVAL != 0) {
            return;
        }
        TaskSnapshots.scan(event.getServer());
        Sessions.tick(event.getServer());
    }

    private void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        Sessions.forget(event.getEntity().getUUID());
    }

    private void onServerStopped(ServerStoppedEvent event) {
        Sessions.clear();
        TaskSnapshots.clear();
    }
}
