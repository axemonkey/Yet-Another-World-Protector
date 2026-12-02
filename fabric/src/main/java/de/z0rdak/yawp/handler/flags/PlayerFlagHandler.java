package de.z0rdak.yawp.handler.flags;

import de.z0rdak.yawp.api.FlagEvaluator;
import de.z0rdak.yawp.api.MessageSender;
import de.z0rdak.yawp.api.events.flag.FlagCheckRequest;
import de.z0rdak.yawp.core.flag.FlagState;
import de.z0rdak.yawp.core.flag.RegionFlag;
import de.z0rdak.yawp.platform.Services;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HasCustomInventoryScreen;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import org.jetbrains.annotations.Nullable;

import static de.z0rdak.yawp.core.flag.RegionFlag.*;
import static de.z0rdak.yawp.handler.HandlerUtil.getDimKey;
import static de.z0rdak.yawp.handler.HandlerUtil.isServerSide;

/**
 * Contains flag handler for events directly related/cause to/by players.
 */
public final class PlayerFlagHandler {

    public static final boolean ALLOW = true;

    private PlayerFlagHandler() {
    }

    public static void register() {
        EntitySleepEvents.ALLOW_SLEEPING.register(PlayerFlagHandler::onAllowSleeping);
        EntitySleepEvents.ALLOW_SETTING_SPAWN.register(PlayerFlagHandler::onSettingSpawn);
        // EntityElytraEvents.ALLOW.register(PlayerFlagHandler::onElytraFlight);

        UseItemCallback.EVENT.register(PlayerFlagHandler::onUseItem);
        UseBlockCallback.EVENT.register(PlayerFlagHandler::onUseBlock);
        UseEntityCallback.EVENT.register(PlayerFlagHandler::onUseEntity);

        PlayerBlockBreakEvents.BEFORE.register(PlayerFlagHandler::onAttemptBreakBlock);
        PlayerBlockBreakEvents.CANCELED.register(PlayerFlagHandler::onBreakBlockCanceled);
    }

    /**
     * Corrects the client's predicted block break after server-side protection
     * cancels it.
     *
     * <p>The block state is resent immediately to correct the client's predicted
     * removal. The block-entity update is delayed by one server tick because the
     * client may discard an immediate block-entity packet while its predicted
     * block removal is still being reconciled.
     *
     * <p>This delay is a workaround for vanilla client prediction behavior. The
     * server retains the authoritative block and block-entity state throughout;
     * the delayed update only helps restore the correct client-side display.
     */
    private static void onBreakBlockCanceled(Level level, Player player, BlockPos pos, BlockState oldState, @Nullable BlockEntity oldBlockEntity) {
        if (!(level instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
            return;
        }
        BlockPos immutablePos = pos.immutable();
        // Correct the block state immediately.
        serverPlayer.connection.send(new ClientboundBlockUpdatePacket(immutablePos, serverLevel.getBlockState(immutablePos)));
        // Send the current block-entity data two tick later.
        DelayedServerTasks.schedule(2, () -> {
            if (serverPlayer.isRemoved() || !serverPlayer.isAlive() || !serverLevel.hasChunkAt(immutablePos)) {
                return; // quite defensive but we leave it for now
            }
            BlockEntity currentBlockEntity = serverLevel.getBlockEntity(immutablePos);
            if (currentBlockEntity == null) {
                return;
            }
            Packet<ClientGamePacketListener> packet = currentBlockEntity.getUpdatePacket();
            if (packet != null) {
                serverPlayer.connection.send(packet);
            }
        });
    }

    /**
     * Enforces block-break protection on the server.
     *
     * <p>Returning false prevents the block from being broken. This server-side
     * decision is authoritative; client-side block updates are only visual
     * corrections and are not relied upon to enforce protection.
     */
    private static boolean onAttemptBreakBlock(Level level, Player player, BlockPos blockPos, BlockState blockState, @Nullable BlockEntity blockEntity) {
        if (isServerSide(level)) {
            FlagCheckRequest checkEvent = new FlagCheckRequest(blockPos, BREAK_BLOCKS, getDimKey(player), player);
            if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent)) {
                return true;
            }
            FlagState flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
            return flagState != FlagState.DENIED;
        }
        return true;
    }

    /**
     * This event is fired before the player triggers {@link Item#use(Level, Player, InteractionHand)}.
     * Handles a separate item-use request, including fallback from a targeted click.
     */
    private static InteractionResult onUseItem(Player player, Level world, InteractionHand hand) {
        /* Vanilla code - START
        This is in place to ensure same behaviour of flags across fabric and forge - check this on each update! */
        ItemStack stackInHand = player.getItemInHand(hand);
        if (player.isSpectator() || player.getCooldowns().isOnCooldown(stackInHand)) {
            return InteractionResult.PASS;
        }
        /* Vanilla code - END */
        if (isServerSide(world)) {
            //FLAG_LOGGER.info("[onUseItem] Player={} ({}), at=[{}], Hand={}, Item={}", player.getName().getString(), player.getUuidAsString(), player.getBlockPos().toShortString(), hand, player.getStackInHand(hand));
            FlagCheckRequest checkEvent = new FlagCheckRequest(player.blockPosition(), USE_ITEMS, getDimKey(player), player);
            if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent)) {
                return InteractionResult.PASS;
            }
            FlagState flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
            if (flagState == FlagState.DENIED) {
                return InteractionResult.FAIL;
            }
        }
        return InteractionResult.PASS;
    }


    /**
     * Block and container checks run before vanilla dispatches the click. Item checks
     * can wait when the block's item handler is known to leave the held item alone.
     */
    private static InteractionResult onUseBlock(Player player, Level world, InteractionHand hand, BlockHitResult hit) {
        if (isServerSide(world)) {
            BlockPos targetPos = hit.getBlockPos();
            boolean skipBlockUse = player.isSpectator()
                    ? player.isShiftKeyDown() && !hasEmptyHand(player, hand)
                    : player.isSecondaryUseActive() && !hasEmptyHands(player);

            if (!skipBlockUse) {
                BlockEntity targetEntity = world.getBlockEntity(targetPos);
                FlagCheckRequest checkEvent = new FlagCheckRequest(targetPos, USE_BLOCKS, getDimKey(player), player);
                if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent))
                    return InteractionResult.PASS;
                if (FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg) == FlagState.DENIED)
                    return InteractionResult.FAIL;

                RegionFlag accessFlag = null;
                if (targetEntity instanceof EnderChestBlockEntity) {
                    accessFlag = ENDER_CHEST_ACCESS;
                } else if (targetEntity instanceof LecternBlockEntity || targetEntity instanceof BaseContainerBlockEntity) {
                    accessFlag = CONTAINER_ACCESS;
                }
                if (accessFlag != null) {
                    checkEvent = new FlagCheckRequest(targetPos, accessFlag, getDimKey(player), player);
                    if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent))
                        return InteractionResult.PASS;
                    if (FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg) == FlagState.DENIED)
                        return InteractionResult.FAIL;
                }
            }

            if (!hasEmptyHand(player, hand) && !BlockInteractionGuard.deferIfSafe(player, world, hand, hit)) {
                InteractionResult result = BlockInteractionGuard.checkItem(player, player.getItemInHand(hand), hit);
                if (result != null)
                    return result;
            }
        }
        player.getInventory().setChanged();
        return InteractionResult.PASS;
    }

    /**
     * This event is fired on both sides when the player right-clicks an entity.
     * It is responsible for all general entity interactions.
     * This event's state affects whether {@link Entity#interact(Player, InteractionHand)} and
     * {@link Item#interactLivingEntity(ItemStack, Player, LivingEntity, InteractionHand)} are called.
     * Let result be {@link InteractionResult#SUCCESS} if {@link Entity#interact(Player, InteractionHand)} or
     * {@link Item#interactLivingEntity(ItemStack, Player, LivingEntity, InteractionHand)} return true,
     * or FAIL if the event is cancelled.
     */
    private static InteractionResult onUseEntity(Player player, Level world, InteractionHand hand, Entity entity, @Nullable EntityHitResult entityHitResult) {
        /* Vanilla code - START
        This is in place to ensure same behaviour of flags across fabric and forge - check this on each update! */
        if (player.isSpectator()) {
            if (entity instanceof MenuProvider) {
                player.openMenu((MenuProvider) entity);
            }
            return InteractionResult.PASS;
        }
        /* Vanilla code - END */

        if (entityHitResult != null) {
            // present entity hit result acts the same as EntityInteractSpecificEvent in Forge - only used for ArmorStands in Vanilla
            InteractionResult actionResult = onUseEntitySpecific(player, world, hand, entity, entityHitResult);
            if (actionResult == InteractionResult.SUCCESS) {
                return actionResult;
            }
        }

        if (isServerSide(world)) {
            //FLAG_LOGGER.info("[onUseEntity] Player={} ({}), Target={} ({}), at=[{}], Hand={}, Item={}", player.getName().getString(), player.getUuidAsString(), entity.getName().getString(), entity.getScoreboardName(), entity.getBlockPos().toShortString(), hand, player.getStackInHand(hand));

            FlagCheckRequest checkEvent = new FlagCheckRequest(entity.blockPosition(), USE_ENTITIES, getDimKey(player), player);
            if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent))
                return InteractionResult.PASS;
            FlagState flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
            if (flagState == FlagState.DENIED)
                return InteractionResult.FAIL;

            if (!hasEmptyHand(player, hand)) {
                checkEvent = new FlagCheckRequest(entity.blockPosition(), USE_ITEMS, getDimKey(player), player);
                if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent))
                    return InteractionResult.PASS;
                flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
                if (flagState == FlagState.DENIED)
                    return InteractionResult.FAIL;
            }
            if (entity instanceof ContainerEntity || entity instanceof HasCustomInventoryScreen) {
                checkEvent = new FlagCheckRequest(player.blockPosition(), CONTAINER_ACCESS, getDimKey(player), player);
                if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent))
                    return InteractionResult.PASS;
                flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
                if (flagState == FlagState.DENIED)
                    return InteractionResult.FAIL;
            }
        }
        return InteractionResult.PASS;
    }

    private static InteractionResult onUseEntitySpecific(Player player, Level world, InteractionHand hand, Entity entity, EntityHitResult entityHitResult) {
        return InteractionResult.PASS;
    }

    private static boolean onSettingSpawn(Player player, BlockPos blockPos) {
        if (isServerSide(player)) {
            FlagCheckRequest checkEvent = new FlagCheckRequest(blockPos, SET_SPAWN, getDimKey(player), player);
            if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent)) {
                return ALLOW;
            }
            FlagState flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
            return flagState != FlagState.DENIED;
        }
        return ALLOW;
    }

    private static Player.BedSleepingProblem onAllowSleeping(Player player, BlockPos blockPos) {
        if (isServerSide(player)) {
            FlagCheckRequest checkEvent = new FlagCheckRequest(blockPos, SLEEP, getDimKey(player), player);
            if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent)) {
                return null;
            }
            FlagState flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
            if (flagState == FlagState.DENIED) {
                return Player.BedSleepingProblem.OTHER_PROBLEM;
            }
        }
        return null;
    }

    private static boolean onElytraFlight(LivingEntity livingEntity) {
        if (isServerSide(livingEntity.level())) {
            if (livingEntity instanceof Player player) {
                FlagCheckRequest checkEvent = new FlagCheckRequest(player.blockPosition(), USE_ELYTRA, getDimKey(player), player);
                if (Services.FLAG_EVENT_DISPATCHER.post(checkEvent)) {
                    return ALLOW;
                }
                FlagState flagState = FlagEvaluator.processCheck(checkEvent, MessageSender::sendFlagMsg);
                return flagState != FlagState.DENIED;
            }
        }
        return ALLOW;
    }

    private static boolean hasEmptyHands(Player player) {
        return player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty();
    }

    private static boolean hasEmptyHand(Player player, InteractionHand hand) {
        return player.getItemInHand(hand).getItem().equals(Items.AIR);
    }
}
