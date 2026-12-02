package de.z0rdak.yawp.handler.flags;

import de.z0rdak.yawp.api.FlagEvaluator;
import de.z0rdak.yawp.api.MessageSender;
import de.z0rdak.yawp.api.events.flag.FlagCheckRequest;
import de.z0rdak.yawp.config.server.FlagConfig;
import de.z0rdak.yawp.core.flag.FlagState;
import de.z0rdak.yawp.platform.Services;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

import java.security.CodeSource;
import java.util.function.Supplier;

import static de.z0rdak.yawp.core.flag.RegionFlag.PLACE_BLOCKS;
import static de.z0rdak.yawp.core.flag.RegionFlag.USE_ITEMS;
import static de.z0rdak.yawp.handler.HandlerUtil.getDimKey;

public final class BlockInteractionGuard {

    // Bound to the server call so Fabric dispatch order, request cancellation and nested clicks
    // retain their own decisions. There is no pending state shared between packets or players.
    private static final ScopedValue<Attempt> CURRENT_ATTEMPT = ScopedValue.newInstance();

    // The 26.2 default only returns TRY_WITH_EMPTY_HAND. An override can act on the
    // stack or world even when it returns PASS. A third-party block could also read
    // the held stack through the player in useWithoutItem, so only classify vanilla classes.
    // Cache discovery per concrete class, including inherited overrides.
    private static final ClassValue<Boolean> DEFAULT_ITEM_HANDLER = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                CodeSource minecraft = Block.class.getProtectionDomain().getCodeSource();
                if (minecraft == null || !minecraft.equals(type.getProtectionDomain().getCodeSource())) {
                    return false;
                }
                for (Class<?> candidate = type; candidate != null; candidate = candidate.getSuperclass()) {
                    try {
                        candidate.getDeclaredMethod("useItemOn", ItemStack.class, BlockState.class, Level.class,
                                BlockPos.class, Player.class, InteractionHand.class, BlockHitResult.class);
                        return candidate == BlockBehaviour.class;
                    } catch (NoSuchMethodException ignored) {
                        // Continue to the implementation inherited from the superclass.
                    }
                }
            } catch (LinkageError | SecurityException ignored) {
                // Unknown implementations retain the early guard.
            }
            return false;
        }
    };

    private BlockInteractionGuard() {
    }

    public static InteractionResult duringUseOn(ServerPlayer player, InteractionHand hand, BlockHitResult hit,
                                                Supplier<InteractionResult> action) {
        return ScopedValue.where(CURRENT_ATTEMPT, new Attempt(player, hand, hit)).call(action::get);
    }

    private static @Nullable Attempt currentAttempt() {
        return CURRENT_ATTEMPT.isBound() ? CURRENT_ATTEMPT.get() : null;
    }

    private static boolean usesDefaultItemHandler(Block block) {
        return DEFAULT_ITEM_HANDLER.get(block.getClass());
    }

    static boolean deferIfSafe(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        Attempt attempt = currentAttempt();
        if (attempt == null || attempt.player != player || attempt.hand != hand || attempt.hit != hit
                || player.isSpectator()) {
            return false;
        }
        Block block = level.getBlockState(hit.getBlockPos()).getBlock();
        if (!usesDefaultItemHandler(block)) {
            return false;
        }
        attempt.deferredBlock = block;
        return true;
    }

    public static InteractionResult checkReplacementBlock(Block block, ItemStack stack) {
        Attempt attempt = currentAttempt();
        if (attempt == null || attempt.deferredBlock == null || attempt.deferredBlock == block
                || usesDefaultItemHandler(block)) {
            return InteractionResult.PASS;
        }
        return checkDeferredItem(stack);
    }

    public static InteractionResult checkDeferredItem(ItemStack stack) {
        Attempt attempt = currentAttempt();
        if (attempt == null || attempt.deferredBlock == null) {
            return InteractionResult.PASS;
        }
        attempt.deferredBlock = null;
        InteractionResult result = checkItem(attempt.player, stack, attempt.hit);
        return result == null ? InteractionResult.PASS : result;
    }

    // Null permits the interaction. PASS also waives the rest of YAWP's checks.
    static @Nullable InteractionResult checkItem(Player player, ItemStack stack, BlockHitResult hit) {
        BlockPos target = hit.getBlockPos();
        BlockPos placementTarget = target.relative(hit.getDirection());

        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        boolean coveredById = FlagConfig.getCoveredBlockEntities().stream()
                .anyMatch(entry -> itemId.equals(Identifier.parse(entry)));
        boolean coveredByTag = FlagConfig.getCoveredBlockEntityTags().stream().anyMatch(entry -> {
            Identifier tagId = Identifier.parse(entry);
            return stack.tags().anyMatch(tag -> tag.location().equals(tagId));
        });
        boolean blockOrBerry = stack.getItem() instanceof BlockItem
                || (stack.is(Items.GLOW_BERRIES) && stack.getUseAnimation() == ItemUseAnimation.EAT);

        // Keep both legacy placement checks when the item qualifies via both paths.
        // A cancelled request ends the entire check sequence, including USE_ITEMS.
        if (coveredById || coveredByTag) {
            InteractionResult result = checkPlacement(player, placementTarget);
            if (result != null) {
                return result;
            }
        }
        if (blockOrBerry) {
            InteractionResult result = checkPlacement(player, placementTarget);
            if (result != null) {
                return result;
            }
        }

        FlagCheckRequest request = new FlagCheckRequest(target, USE_ITEMS, getDimKey(player), player);
        if (Services.FLAG_EVENT_DISPATCHER.post(request)) {
            return InteractionResult.PASS;
        }
        return FlagEvaluator.processCheck(request, MessageSender::sendFlagMsg) == FlagState.DENIED
                ? InteractionResult.FAIL : null;
    }

    // Null means continue checking flags. PASS means the request listener waived further checks.
    private static @Nullable InteractionResult checkPlacement(Player player, BlockPos target) {
        FlagCheckRequest request = new FlagCheckRequest(target, PLACE_BLOCKS, getDimKey(player), player);
        if (Services.FLAG_EVENT_DISPATCHER.post(request)) {
            return InteractionResult.PASS;
        }
        if (FlagEvaluator.processCheck(request, MessageSender::sendFlagMsg) == FlagState.DENIED) {
            ServerPlayer serverPlayer = (ServerPlayer) player;
            DelayedServerTasks.schedule(1, serverPlayer.containerMenu::sendAllDataToRemote);
            return InteractionResult.CONSUME;
        }
        return null;
    }

    private static final class Attempt {
        private final ServerPlayer player;
        private final InteractionHand hand;
        private final BlockHitResult hit;
        private Block deferredBlock;

        private Attempt(ServerPlayer player, InteractionHand hand, BlockHitResult hit) {
            this.player = player;
            this.hand = hand;
            this.hit = hit;
        }
    }
}
