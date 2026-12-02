package de.z0rdak.yawp.mixin.flag.player;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import de.z0rdak.yawp.handler.flags.BlockInteractionGuard;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayerGameMode.class)
abstract class ServerPlayerGameModeMixin {

    @WrapMethod(method = "useItemOn")
    private InteractionResult yawp$scopeBlockInteraction(ServerPlayer player, Level level, ItemStack stack,
                                                         InteractionHand hand, BlockHitResult hit,
                                                         Operation<InteractionResult> original) {
        return BlockInteractionGuard.duringUseOn(player, hand, hit, () -> original.call(player, level, stack, hand, hit));
    }

    // Classify the state vanilla actually dispatches to, including changes made by
    // another Fabric listener after YAWP's callback.
    @Inject(method = "useItemOn", cancellable = true, require = 1, allow = 1,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/state/BlockState;useItemOn(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"))
    private void yawp$checkBlockItemHandler(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                           BlockHitResult hit, CallbackInfoReturnable<InteractionResult> callback,
                                           @Local BlockState state) {
        InteractionResult result = BlockInteractionGuard.checkReplacementBlock(state.getBlock(), player.getItemInHand(hand));
        if (result != InteractionResult.PASS) {
            callback.setReturnValue(result);
        }
    }

    // Both item-use branches share this point. Check before the cooldown exit so the
    // same clicked-position rules still apply to a cooldown PASS.
    @Inject(method = "useItemOn", cancellable = true, require = 1, allow = 1,
            slice = @Slice(from = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lnet/minecraft/world/level/block/state/BlockState;useWithoutItem(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;")),
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;isEmpty()Z"))
    private void yawp$checkDeferredItem(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                        BlockHitResult hit, CallbackInfoReturnable<InteractionResult> callback) {
        InteractionResult result = BlockInteractionGuard.checkDeferredItem(stack);
        if (result != InteractionResult.PASS) {
            callback.setReturnValue(result);
        }
    }
}
