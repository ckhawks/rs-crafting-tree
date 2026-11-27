package com.rstree.net;

import com.rstree.RsTree;
import com.rstree.data.SyncData;
import com.rstree.server.Sessions;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

public final class Net {
    private static final String PROTOCOL = "1";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(RsTree.MOD_ID, "main"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals);

    private Net() {
    }

    public static void register() {
        int id = 0;
        CHANNEL.registerMessage(id++, OpenMsg.class, (m, b) -> {
        }, b -> new OpenMsg(), OpenMsg::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(id++, CloseMsg.class, (m, b) -> {
        }, b -> new CloseMsg(), CloseMsg::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(id++, SelectMsg.class, SelectMsg::write, SelectMsg::read, SelectMsg::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(id++, CancelMsg.class, CancelMsg::write, CancelMsg::read, CancelMsg::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(id++, SyncMsg.class, SyncMsg::write, SyncMsg::read, SyncMsg::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static void sendTo(ServerPlayer player, SyncData data) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new SyncMsg(data));
    }

    /** Client asks to start a tree session for the crafting monitor it has open. */
    public record OpenMsg() {
        static void handle(OpenMsg msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player != null) {
                    Sessions.open(player);
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    public record CloseMsg() {
        static void handle(CloseMsg msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player != null) {
                    Sessions.close(player);
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    /** Which task to show and which node's machine to inspect (-1 for none). */
    public record SelectMsg(UUID task, int inspectNode) {
        static void write(SelectMsg m, FriendlyByteBuf buf) {
            buf.writeBoolean(m.task != null);
            if (m.task != null) {
                buf.writeUUID(m.task);
            }
            buf.writeVarInt(m.inspectNode + 1);
        }

        static SelectMsg read(FriendlyByteBuf buf) {
            UUID task = buf.readBoolean() ? buf.readUUID() : null;
            return new SelectMsg(task, buf.readVarInt() - 1);
        }

        static void handle(SelectMsg msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player != null) {
                    Sessions.select(player, msg.task, msg.inspectNode);
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    public record CancelMsg(UUID task) {
        static void write(CancelMsg m, FriendlyByteBuf buf) {
            buf.writeUUID(m.task);
        }

        static CancelMsg read(FriendlyByteBuf buf) {
            return new CancelMsg(buf.readUUID());
        }

        static void handle(CancelMsg msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player != null) {
                    Sessions.cancel(player, msg.task);
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    public record SyncMsg(SyncData data) {
        static void write(SyncMsg m, FriendlyByteBuf buf) {
            m.data.write(buf);
        }

        static SyncMsg read(FriendlyByteBuf buf) {
            return new SyncMsg(SyncData.read(buf));
        }

        static void handle(SyncMsg msg, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> com.rstree.client.ClientHooks.onSync(msg.data)));
            ctx.get().setPacketHandled(true);
        }
    }
}
