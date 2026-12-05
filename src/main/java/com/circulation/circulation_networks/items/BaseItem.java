package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.tooltip.LocalizedComponent;
import com.circulation.circulation_networks.utils.CI18n;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import net.minecraft.client.util.ITooltipFlag;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.translation.I18n;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static com.circulation.circulation_networks.CirculationFlowNetworks.CREATIVE_TAB;

public abstract class BaseItem extends Item {

    private String[] cachedAutoTooltipKeys;

    protected BaseItem(String name) {
        this(CirculationFlowNetworks.MOD_ID, name);
    }

    protected BaseItem(String modid, String name) {
        this.setRegistryName(new ResourceLocation(modid, name));
        this.setTranslationKey(modid + "." + name);
        this.setCreativeTab(CREATIVE_TAB);
    }

    protected List<LocalizedComponent> buildTooltips(ItemStack stack) {
        if (cachedAutoTooltipKeys == null) {

            cachedAutoTooltipKeys = BaseItemTooltipModel.resolveTooltipKeys(getTranslationKey(stack), CI18n::hasKey);

        }
        List<LocalizedComponent> result = new ObjectArrayList<>();
        for (var key : cachedAutoTooltipKeys) {
            result.add(LocalizedComponent.of(key));
        }
        return result;
    }

    @Override
    @SideOnly(Side.CLIENT)
    public final void addInformation(@NotNull ItemStack stack, @Nullable World worldIn, @NotNull List<String> tooltip, @NotNull ITooltipFlag flagIn) {
        for (var lc : buildTooltips(stack)) {
            tooltip.add(lc.get());
        }
    }

    @Override
    public @NotNull String getItemStackDisplayName(@NotNull ItemStack stack) {
        return I18n.translateToLocal(this.getTranslationKey(stack) + ".name").trim();
    }

}
