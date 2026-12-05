package com.circulation.circulation_networks.items;

import com.circulation.circulation_networks.CirculationFlowNetworks;
import com.circulation.circulation_networks.api.API;
import com.circulation.circulation_networks.api.CFNBlockEntityEx;
import com.circulation.circulation_networks.api.EnergyAmount;
import com.circulation.circulation_networks.api.IGrid;
import com.circulation.circulation_networks.api.node.IChargingNode;
import com.circulation.circulation_networks.api.node.IEnergySupplyNode;
import com.circulation.circulation_networks.api.node.INode;
import com.circulation.circulation_networks.container.ContainerMachinePriority;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ConfigurationMode;
import com.circulation.circulation_networks.items.CirculationConfiguratorModeModel.ToolFunction;
import com.circulation.circulation_networks.manager.EnergyTypeOverrideManager;
import com.circulation.circulation_networks.manager.PocketNodeManager;
import com.circulation.circulation_networks.packets.ConfigOverrideRendering;
import com.circulation.circulation_networks.packets.ConfiguratorInteractionReport;
import com.circulation.circulation_networks.packets.NodeNetworkRendering;
import com.circulation.circulation_networks.packets.SpoceRendering;
import com.circulation.circulation_networks.packets.ToggleItemFunctionMessage;
import com.circulation.circulation_networks.registry.RegistryEnergyHandler;
import com.circulation.circulation_networks.tooltip.LocalizedComponent;
import com.circulation.circulation_networks.utils.FormatNumberUtils;

import com.circulation.circulation_networks.tiles.TileEntityMultiblockShell;
import net.minecraft.util.math.Vec3d;

import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.ActionResult;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraft.util.text.TextFormatting;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public class ItemCirculationConfigurator extends BaseItem {

    public ItemCirculationConfigurator() {
        super("circulation_configurator");
    }

    public static void sendModeMessage(EntityPlayerMP player, CirculationConfiguratorSelection selection) {

        TextComponentTranslation modeComponent = new TextComponentTranslation(selection.modeLangKey());
        modeComponent.getStyle().setColor(TextFormatting.GOLD);
        if (!selection.function().hasSubModes()) {
            player.sendStatusMessage(modeComponent, true);
            return;
        }
        TextComponentTranslation submodeComponent = new TextComponentTranslation(selection.subModeLangKey());
        submodeComponent.getStyle().setColor(TextFormatting.BLUE);

        TextComponentTranslation message = new TextComponentTranslation(
            selection.modeDisplayKey(),
            modeComponent,
            submodeComponent
        );
        player.sendStatusMessage(message, true);

    }

    private static void sendInteractionMessage(EntityPlayerMP player, String messageKey, Object... args) {

        player.sendMessage(new TextComponentTranslation(messageKey, args));

    }

    private static void sendFeedbackMessage(EntityPlayerMP player, String messageKey, String detailKey) {

        if (detailKey != null) {
            player.sendMessage(new TextComponentTranslation(messageKey, new TextComponentTranslation(detailKey)));
        } else {
            player.sendMessage(new TextComponentTranslation(messageKey));
        }

    }

    public static CirculationConfiguratorSelection toggleFunction(ItemStack stack, EntityPlayerMP player) {
        var toggleResult = CirculationConfiguratorState.toggleFunction(stack);
        var selection = CirculationConfiguratorSelection.fromStack(stack);
        if (toggleResult.currentFunction() == ToolFunction.CONFIGURATION) {
            ConfigOverrideRendering.sendFullSync(player);
        } else if (toggleResult.previousFunction() == ToolFunction.CONFIGURATION) {
            ConfigOverrideRendering.sendClear(player);
        }
        return selection;
    }


    private static String formatEnergy(EnergyAmount amount) {
        RegistryEnergyHandler.Pair unit = RegistryEnergyHandler.getPair(0);
        if (!amount.isZero() && unit.multiplying() != 0.0D) {
            amount.divide(unit.multiplying());
        }
        return FormatNumberUtils.formatNumber(amount) + " " + unit.unit();
    }

    private static boolean isChunkResident(World world, BlockPos pos) {

        return world.getChunkProvider().getLoadedChunk(pos.getX() >> 4, pos.getZ() >> 4) != null;

    }

    private static @Nullable BlockPos resolveResidentOriginPos(World world, BlockPos pos) {
        if (!isChunkResident(world, pos)) {
            return null;
        }
        var te = world.getTileEntity(pos);
        if (te instanceof TileEntityMultiblockShell shell && shell.canRedirect()) {
            BlockPos origin = shell.getOriginPos();
            return isChunkResident(world, origin) ? origin : null;
        }
        return pos;
    }

    @Override
    public @NotNull EnumActionResult onItemUseFirst(@NotNull EntityPlayer player, @NotNull World world, @NotNull BlockPos pos,
                                                    @NotNull EnumFacing side, float hitX, float hitY, float hitZ, @NotNull EnumHand hand) {
        if (player.isSneaking()) {
            return EnumActionResult.PASS;
        }
        if (world.isRemote) {
            return isChunkResident(world, pos) && API.getNodeAt(world, pos) != null
                ? EnumActionResult.SUCCESS
                : EnumActionResult.PASS;
        }
        BlockPos resolved = resolveResidentOriginPos(world, pos);
        if (resolved == null) {
            return EnumActionResult.PASS;
        }
        if (!resolved.equals(pos)) {
            return EnumActionResult.PASS;
        }
        return PocketNodeManager.INSTANCE.removePocketNode(world, pos, true)
            ? EnumActionResult.SUCCESS
            : EnumActionResult.PASS;
    }

    @Override
    public @NotNull EnumActionResult onItemUse(@NotNull EntityPlayer player, @NotNull World worldIn, @NotNull BlockPos pos, @NotNull EnumHand hand, @NotNull EnumFacing facing, float hitX, float hitY, float hitZ) {
        if (worldIn.isRemote) {
            CirculationConfiguratorSelection selection = CirculationConfiguratorSelection.fromStack(player.getHeldItem(hand));
            if (player.isSneaking() && !selection.function().hasSubModes()) {
                BlockPos target = resolveResidentOriginPos(worldIn, pos);
                if (target == null) {
                    return EnumActionResult.PASS;
                }
                return API.getNodeAt(worldIn, target) != null || worldIn.getTileEntity(target) != null
                    ? EnumActionResult.SUCCESS
                    : EnumActionResult.PASS;
            }
            return !player.isSneaking() && isChunkResident(worldIn, pos) && API.getNodeAt(worldIn, pos) != null
                ? EnumActionResult.SUCCESS : EnumActionResult.PASS;
        }
        if (!(player instanceof EntityPlayerMP p)) {
            return EnumActionResult.PASS;
        }
        if (!isChunkResident(worldIn, pos)) {
            return EnumActionResult.PASS;
        }
        if (!p.isSneaking() && PocketNodeManager.INSTANCE.removePocketNode(worldIn, pos, true)) {
            return EnumActionResult.SUCCESS;
        }

        BlockPos target = resolveResidentOriginPos(worldIn, pos);
        if (target == null) {
            return EnumActionResult.PASS;
        }
        ItemStack stack = p.getHeldItem(hand);
        CirculationConfiguratorSelection selection = CirculationConfiguratorSelection.fromStack(stack);
        return switch (selection.function()) {
            case INSPECTION -> executeInspection(p, worldIn, target);
            case CONFIGURATION -> executeConfiguration(p, worldIn, target, selection.subMode());
            case PRIORITY -> executePriority(p, worldIn, target, hand);
            case INTERACTION -> executeInteraction(p, worldIn, target);
        };
    }

    private EnumActionResult executePriority(EntityPlayerMP player, World world, BlockPos pos, EnumHand hand) {
        if (!player.isSneaking()) {
            return EnumActionResult.PASS;
        }
        ContainerMachinePriority.open(player, world, pos, hand);
        return EnumActionResult.SUCCESS;
    }

    private EnumActionResult executeInteraction(EntityPlayerMP player, World world, BlockPos pos) {
        if (!player.isSneaking()) {
            return EnumActionResult.PASS;
        }
        return queueInteractionReport(player, world, pos)
            ? EnumActionResult.SUCCESS : EnumActionResult.FAIL;
    }

    private boolean queueInteractionReport(EntityPlayerMP player, World world, BlockPos pos) {
        if (!isChunkResident(world, pos)) {
            return false;
        }
        INode node = API.getNodeAt(world, pos);
        var nativeBlockEntity = world.getTileEntity(pos);
        boolean registeredMachine = nativeBlockEntity != null
            && API.getMachineInteraction(CFNBlockEntityEx.cfn_cast(nativeBlockEntity)) != null;
        if (!registeredMachine && node == null) {
            sendInteractionMessage(player,
                "item.circulation_networks.circulation_configurator.interaction.error.invalid_target");
            return false;
        }
        API.submitMachineInteractionQuery(() -> sendInteractionReport(player, world, pos));
        return true;
    }

    private boolean sendInteractionReport(EntityPlayerMP player, World world, BlockPos pos) {
        if (!isChunkResident(world, pos)) {
            return false;
        }
        INode node = API.getNodeAt(world, pos);
        var nativeBlockEntity = world.getTileEntity(pos);
        var interaction = nativeBlockEntity != null
            ? API.getMachineInteraction(CFNBlockEntityEx.cfn_cast(nativeBlockEntity)) : null;
        boolean hasMachine = interaction != null;
        String machineInput = "";
        String machineOutput = "";
        if (hasMachine) {
            try (ConfiguratorInteractionQuery.MachineSnapshot snapshot =
                     ConfiguratorInteractionQuery.snapshotMachine(interaction)) {
                machineInput = formatEnergy(snapshot.input());
                machineOutput = formatEnergy(snapshot.output());
            }
        }
        boolean hasNetwork = false;
        long[] inputPositions = new long[0];
        String[] inputValues = new String[0];
        long[] outputPositions = new long[0];
        String[] outputValues = new String[0];
        if (node != null) {
            IGrid grid = node.getGrid();
            if (grid == null) {
                sendInteractionMessage(player,
                    "item.circulation_networks.circulation_configurator.interaction.error.no_grid");
            } else {
                hasNetwork = true;
                try (ConfiguratorInteractionQuery.GridSnapshot snapshot = ConfiguratorInteractionQuery.snapshotGrid(
                    grid, packedPosition -> isChunkResident(world,
                        ConfiguratorInteractionQuery.unpack(packedPosition)))) {
                    inputPositions = rankingPositions(snapshot.inputs());
                    inputValues = rankingValues(snapshot.inputs());
                    outputPositions = rankingPositions(snapshot.outputs());
                    outputValues = rankingValues(snapshot.outputs());
                }
            }
        }
        if (!hasMachine && !hasNetwork) {
            sendInteractionMessage(player,
                "item.circulation_networks.circulation_configurator.interaction.error.invalid_target");
            return false;
        }
        CirculationFlowNetworks.sendToPlayer(new ConfiguratorInteractionReport(
            hasMachine, pos.toLong(), machineInput, machineOutput, hasNetwork,
            inputPositions, inputValues, outputPositions, outputValues
        ), player);
        return true;
    }

    private static long[] rankingPositions(List<ConfiguratorInteractionQuery.RankedInteraction> ranking) {
        long[] positions = new long[ranking.size()];
        for (int index = 0; index < ranking.size(); index++) {
            positions[index] = ranking.get(index).packedPosition();
        }
        return positions;
    }

    private static String[] rankingValues(List<ConfiguratorInteractionQuery.RankedInteraction> ranking) {
        String[] values = new String[ranking.size()];
        for (int index = 0; index < ranking.size(); index++) {
            values[index] = formatEnergy(ranking.get(index).amount());
        }
        return values;
    }

    @Override
    protected List<LocalizedComponent> buildTooltips(ItemStack stack) {
        List<LocalizedComponent> tips = CirculationConfiguratorSelection.fromStack(stack).tooltipLines();
        tips.addAll(super.buildTooltips(stack));
        return tips;
    }

    @Override
    public @NotNull ActionResult<ItemStack> onItemRightClick(@NotNull World worldIn, @NotNull EntityPlayer player, @NotNull EnumHand hand) {
        if (player.isSneaking()) {
            double blockReachDistance = player.getEntityAttribute(EntityPlayer.REACH_DISTANCE).getAttributeValue();
            Vec3d vec3d = player.getPositionEyes(1.0F);
            Vec3d vec3d1 = player.getLook(1.0F);
            Vec3d vec3d2 = vec3d.add(vec3d1.x * blockReachDistance, vec3d1.y * blockReachDistance, vec3d1.z * blockReachDistance);
            RayTraceResult ray = player.world.rayTraceBlocks(vec3d, vec3d2, false, false, true);
            if (ray == null || ray.typeOfHit == RayTraceResult.Type.MISS) {
                ItemStack stack = player.getHeldItem(hand);
                if (worldIn.isRemote) {
                    CirculationFlowNetworks.sendToServer(new ToggleItemFunctionMessage());
                }
                return new ActionResult<>(EnumActionResult.SUCCESS, stack);
            }
        }
        return super.onItemRightClick(worldIn, player, hand);
    }

    private EnumActionResult executeInspection(EntityPlayerMP player, World world, BlockPos pos) {
        INode node = API.getNodeAt(world, pos);
        if (node == null) {
            return EnumActionResult.PASS;
        }

        double energyScope = 0;
        double chargingScope = 0;
        if (node instanceof IEnergySupplyNode energySupplyNode) {
            energyScope = energySupplyNode.getEnergyScope();
        }
        if (node instanceof IChargingNode chargingNode) {
            chargingScope = chargingNode.getChargingScope();
        }

        CirculationFlowNetworks.sendToPlayer(
            new SpoceRendering(node.getPos(), node.getLinkScope(), energyScope, chargingScope),
            player
        );
        CirculationFlowNetworks.sendToPlayer(new NodeNetworkRendering(player, node.getGrid()), player);
        NodeNetworkRendering.addPlayer(node.getGrid(), player);
        return EnumActionResult.SUCCESS;
    }

    private EnumActionResult executeConfiguration(EntityPlayerMP player, World world, BlockPos pos, int subMode) {
        var manager = EnergyTypeOverrideManager.get();
        if (manager == null) {
            return EnumActionResult.FAIL;
        }
        if (!isChunkResident(world, pos)) {
            return EnumActionResult.PASS;
        }

        INode node = API.getNodeAt(world, pos);

        var blockEntity = world.getTileEntity(pos);

        if (node != null) {
            sendFeedbackMessage(player, "item.circulation_networks.circulation_configurator.config.node_blocked", null);
            return EnumActionResult.FAIL;
        }
        if (blockEntity == null) {
            return EnumActionResult.PASS;
        }
        if (RegistryEnergyHandler.isBlack(blockEntity) || !RegistryEnergyHandler.isEnergyTileEntity(blockEntity)) {
            sendFeedbackMessage(player, "item.circulation_networks.circulation_configurator.config.invalid_target", null);
            return EnumActionResult.FAIL;
        }

        ConfigurationMode mode = ConfigurationMode.fromID(subMode);
        int dim = (world.provider.getDimension());
        if (mode == ConfigurationMode.CLEAR) {
            manager.clearOverride(dim, pos);
            ConfigOverrideRendering.sendRemove(player, pos.toLong());
            sendFeedbackMessage(player, "item.circulation_networks.circulation_configurator.config.cleared", null);
            return EnumActionResult.SUCCESS;
        }

        var energyType = mode.getEnergyType();
        manager.setOverride(dim, pos, energyType);
        ConfigOverrideRendering.sendAdd(player, pos.toLong(), energyType);
        sendFeedbackMessage(player, "item.circulation_networks.circulation_configurator.config.set", mode.getLangKey());
        return EnumActionResult.SUCCESS;
    }

}
