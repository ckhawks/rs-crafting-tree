package com.rstree.data;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

/**
 * An item or a fluid plus an amount. Amount is items for items and mB for fluids.
 * The wrapped stack is always normalised to count 1 (items) or 1 mB (fluids) so it can be
 * compared and rendered without the amount leaking into it.
 */
public final class Ingredient {
    public final ItemStack item;
    public final FluidStack fluid;
    public final long amount;

    private Ingredient(ItemStack item, FluidStack fluid, long amount) {
        this.item = item;
        this.fluid = fluid;
        this.amount = amount;
    }

    public static Ingredient of(ItemStack stack, long amount) {
        ItemStack copy = stack.copy();
        copy.setCount(1);
        return new Ingredient(copy, FluidStack.EMPTY, amount);
    }

    public static Ingredient of(FluidStack stack, long amount) {
        FluidStack copy = stack.copy();
        copy.setAmount(1);
        return new Ingredient(ItemStack.EMPTY, copy, amount);
    }

    public boolean isFluid() {
        return !fluid.isEmpty();
    }

    public boolean isEmpty() {
        return item.isEmpty() && fluid.isEmpty();
    }

    public Ingredient withAmount(long newAmount) {
        return new Ingredient(item, fluid, newAmount);
    }

    public boolean sameKind(Ingredient other) {
        if (isFluid() != other.isFluid()) {
            return false;
        }
        if (isFluid()) {
            return fluid.isFluidEqual(other.fluid);
        }
        return ItemStack.isSameItemSameTags(item, other.item);
    }

    public Component name() {
        return isFluid() ? fluid.getDisplayName() : item.getHoverName();
    }

    public String formatAmount() {
        return isFluid() ? Fmt.fluid(amount) : Fmt.count(amount);
    }

    public void write(FriendlyByteBuf buf) {
        buf.writeBoolean(isFluid());
        if (isFluid()) {
            buf.writeFluidStack(fluid);
        } else {
            buf.writeItem(item);
        }
        buf.writeVarLong(amount);
    }

    public static Ingredient read(FriendlyByteBuf buf) {
        boolean isFluid = buf.readBoolean();
        if (isFluid) {
            FluidStack fluid = buf.readFluidStack();
            return new Ingredient(ItemStack.EMPTY, fluid, buf.readVarLong());
        }
        ItemStack item = buf.readItem();
        return new Ingredient(item, FluidStack.EMPTY, buf.readVarLong());
    }
}
