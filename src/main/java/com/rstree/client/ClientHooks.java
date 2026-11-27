package com.rstree.client;

import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import com.rstree.RsTree;
import com.rstree.data.SyncData;
import com.rstree.net.Net;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Adds the Tree button to RS's crafting monitor.
 *
 * The button is drawn and clicked through Forge screen events rather than added as a widget:
 * RS's tab list calls {@code init()} directly whenever the task tabs change, which clears every
 * widget without firing Forge's init event, so a registered widget would vanish.
 */
@Mod.EventBusSubscriber(modid = RsTree.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ClientHooks {
    private static Button button;
    private static Screen buttonOwner;

    private ClientHooks() {
    }

    private static Button buttonFor(CraftingMonitorScreen monitor) {
        if (button == null || buttonOwner != monitor) {
            button = Button.builder(Component.literal("Tree"), b -> open(monitor)).bounds(0, 0, 36, 20).build();
            buttonOwner = monitor;
        }
        // Outside the right edge of the monitor: RS puts its task tabs along the top.
        button.setPosition(monitor.getGuiLeft() + monitor.getXSize() + 2, monitor.getGuiTop() + 4);
        return button;
    }

    @SubscribeEvent
    public static void onRender(ScreenEvent.Render.Post event) {
        if (event.getScreen() instanceof CraftingMonitorScreen monitor) {
            buttonFor(monitor).render(event.getGuiGraphics(), event.getMouseX(), event.getMouseY(), event.getPartialTick());
        }
    }

    @SubscribeEvent
    public static void onClick(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() == 0 && handleClick(event.getScreen(), event.getMouseX(), event.getMouseY())) {
            event.setCanceled(true);
        }
    }

    /** True when the click hit the Tree button. Public so the dev test can click it. */
    public static boolean handleClick(Screen screen, double mx, double my) {
        if (!(screen instanceof CraftingMonitorScreen monitor)) {
            return false;
        }
        Button b = buttonFor(monitor);
        if (!b.isMouseOver(mx, my)) {
            return false;
        }
        b.playDownSound(Minecraft.getInstance().getSoundManager());
        b.onPress();
        return true;
    }

    /** Centre of the Tree button, for the dev test. */
    public static double[] buttonCenter(CraftingMonitorScreen monitor) {
        Button b = buttonFor(monitor);
        return new double[]{b.getX() + b.getWidth() / 2.0, b.getY() + b.getHeight() / 2.0};
    }

    private static void open(CraftingMonitorScreen monitor) {
        Net.CHANNEL.sendToServer(new Net.OpenMsg());
        Minecraft.getInstance().setScreen(new TreeScreen(monitor));
    }

    public static void onSync(SyncData data) {
        if (Minecraft.getInstance().screen instanceof TreeScreen screen) {
            screen.onSync(data);
        }
    }
}
