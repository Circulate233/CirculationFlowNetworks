package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.tooltip.LocalizedComponent;
import com.circulation.circulation_networks.utils.CI18n;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.TooltipFlag;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.util.List;

public abstract class BaseItem extends Item {

    private String[] cachedAutoTooltipKeys;

    protected BaseItem(Properties properties) {
        super(properties);
    }

    protected List<LocalizedComponent> buildTooltips(ItemStack stack) {
        if (cachedAutoTooltipKeys == null) {

            cachedAutoTooltipKeys = BaseItemTooltipModel.resolveTooltipKeys(getDescriptionId(stack), CI18n::hasKey);

        }
        List<LocalizedComponent> result = new ObjectArrayList<>();
        for (var key : cachedAutoTooltipKeys) {
            result.add(LocalizedComponent.of(key));
        }
        return result;
    }

    @Override
    public final void appendHoverText(@NotNull ItemStack stack, @Nullable Level level, @NotNull List<Component> tooltip, @NotNull TooltipFlag flag) {
        for (var lc : buildTooltips(stack)) {
            tooltip.add(Component.literal(lc.get()));
        }
    }

}
