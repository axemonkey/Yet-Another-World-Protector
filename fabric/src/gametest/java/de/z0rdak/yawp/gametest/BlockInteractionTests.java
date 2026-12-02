package de.z0rdak.yawp.gametest;

import de.z0rdak.yawp.api.FlagEvaluator;
import de.z0rdak.yawp.api.core.RegionManager;
import de.z0rdak.yawp.api.events.flag.FlagCheckRequest;
import de.z0rdak.yawp.core.area.CuboidArea;
import de.z0rdak.yawp.core.flag.BooleanFlag;
import de.z0rdak.yawp.core.flag.FlagState;
import de.z0rdak.yawp.core.flag.RegionFlag;
import de.z0rdak.yawp.core.region.CuboidRegion;
import de.z0rdak.yawp.platform.event.FabricFlagEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static de.z0rdak.yawp.core.flag.RegionFlag.CONTAINER_ACCESS;
import static de.z0rdak.yawp.core.flag.RegionFlag.ENDER_CHEST_ACCESS;
import static de.z0rdak.yawp.core.flag.RegionFlag.PLACE_BLOCKS;
import static de.z0rdak.yawp.core.flag.RegionFlag.USE_BLOCKS;
import static de.z0rdak.yawp.core.flag.RegionFlag.USE_ITEMS;

public final class BlockInteractionTests {

    private static final BlockPos SUPPORT = new BlockPos(1, 1, 1);
    private static final BlockPos TARGET = SUPPORT.above();
    private static final ScopedValue<Checks> ACTIVE_CHECKS = ScopedValue.newInstance();

    public BlockInteractionTests() {
        // The GameTest entrypoint is constructed after YAWP's main entrypoint.
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (ACTIVE_CHECKS.isBound()) {
                Checks checks = ACTIVE_CHECKS.get();
                if (checks.player() == player && checks.afterYawp() != null) {
                    checks.afterYawp().run();
                }
            }
            return InteractionResult.PASS;
        });
        FabricFlagEvents.CHECK_FLAG.register(request -> {
            Checks checks = ACTIVE_CHECKS.isBound() ? ACTIVE_CHECKS.get() : null;
            return checks == null || request.getPlayer() != checks.player()
                    || !checks.waived().contains(request.getRegionFlag());
        });
        FabricFlagEvents.FLAG_RESULT.register(result -> {
            Checks checks = ACTIVE_CHECKS.isBound() ? ACTIVE_CHECKS.get() : null;
            FlagCheckRequest request = result.getFlagCheck();
            if (checks != null && request.getPlayer() == checks.player()) {
                checks.requests().add(request);
                if (checks.denied().contains(request.getRegionFlag())) {
                    result.setFlagState(FlagState.DENIED);
                }
            }
            return result;
        });
    }

    @GameTest
    public void buttonWithPlaceableItem(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        for (GameType mode : List.of(GameType.SURVIVAL, GameType.CREATIVE)) {
            player.setGameMode(mode);
            helper.setBlock(SUPPORT, Blocks.STONE);
            helper.setBlock(TARGET, Blocks.STONE_BUTTON.defaultBlockState()
                    .setValue(ButtonBlock.FACE, AttachFace.FLOOR));

            Checks checks = new Checks(player, Set.of(PLACE_BLOCKS, USE_ITEMS));
            InteractionResult result = click(helper, checks, TARGET, InteractionHand.MAIN_HAND, Items.DIRT);

            helper.assertTrue(result.consumesAction(), "Button should consume the click in " + mode);
            helper.assertBlockProperty(TARGET, ButtonBlock.POWERED, true);
            helper.assertValueEqual(checks.flags(), List.of(USE_BLOCKS), "Only the block flag should be checked");
            helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "Button must not use the held block");
        }
        helper.succeed();
    }

    @GameTest
    public void deniedButtonUse(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(SUPPORT, Blocks.STONE);
        helper.setBlock(TARGET, Blocks.STONE_BUTTON.defaultBlockState()
                .setValue(ButtonBlock.FACE, AttachFace.FLOOR));
        for (Item held : List.of(Items.AIR, Items.DIRT)) {
            Checks checks = new Checks(player, Set.of(USE_BLOCKS));
            InteractionResult result = click(helper, checks, TARGET, InteractionHand.MAIN_HAND, held);
            helper.assertValueEqual(result, InteractionResult.FAIL, "Block denial must stop the button");
            helper.assertBlockProperty(TARGET, ButtonBlock.POWERED, false);
            helper.assertValueEqual(checks.flags(), List.of(USE_BLOCKS), "Block denial must stop subsequent checks");
        }
        helper.succeed();
    }

    @GameTest
    public void deniedContainerAccess(GameTestHelper helper) {
        assertContainerAccess(helper, Blocks.CHEST, CONTAINER_ACCESS);
        helper.succeed();
    }

    @GameTest
    public void deniedEnderChestAccess(GameTestHelper helper) {
        assertContainerAccess(helper, Blocks.ENDER_CHEST, ENDER_CHEST_ACCESS);
        helper.succeed();
    }

    private static void assertContainerAccess(GameTestHelper helper, Block block, RegionFlag accessFlag) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(TARGET, block);

        Checks denied = new Checks(player, Set.of(accessFlag));
        InteractionResult result = click(helper, denied, TARGET, InteractionHand.MAIN_HAND, Items.DIRT);
        helper.assertValueEqual(result, InteractionResult.FAIL, "Access denial must stop the interaction");
        helper.assertTrue(player.containerMenu == player.inventoryMenu, "The container menu must stay closed");
        helper.assertValueEqual(denied.flags(), List.of(USE_BLOCKS, accessFlag), "Only block and access flags should be checked");

        Checks allowed = new Checks(player, Set.of(PLACE_BLOCKS, USE_ITEMS));
        result = click(helper, allowed, TARGET, InteractionHand.MAIN_HAND, Items.DIRT);
        helper.assertTrue(result.consumesAction(), "Permitted opening should consume the click");
        helper.assertTrue(player.containerMenu != player.inventoryMenu, "The container menu should open");
        helper.assertValueEqual(allowed.flags(), List.of(USE_BLOCKS, accessFlag), "Opening should skip deferred item checks");
    }

    @GameTest
    public void deniedTntPriming(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(TARGET, Blocks.TNT);
        for (Item igniter : List.of(Items.FLINT_AND_STEEL, Items.FIRE_CHARGE)) {
            Checks checks = new Checks(player, Set.of(USE_ITEMS));
            InteractionResult result = click(helper, checks, TARGET, InteractionHand.MAIN_HAND, igniter);
            helper.assertValueEqual(result, InteractionResult.FAIL, "Item denial must stop direct TNT priming");
            helper.assertValueEqual(checks.flags(), List.of(USE_BLOCKS, USE_ITEMS), "Item denial must precede the priming handler");
            helper.assertBlockPresent(Blocks.TNT, TARGET);
            helper.assertEntityNotPresent(EntityTypes.TNT);
            helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "The igniter must stay in hand");
            helper.assertValueEqual(player.getMainHandItem().getDamageValue(), 0, "The igniter must remain undamaged");
        }
        helper.succeed();
    }

    @GameTest
    public void replacementBlockRechecksDeferredItem(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(TARGET, Blocks.STONE);
        List<FlagCheckRequest> requests = new ArrayList<>();
        Checks checks = new Checks(player, Set.of(USE_ITEMS), Set.of(), requests, () -> {
            helper.assertValueEqual(requests.stream().map(FlagCheckRequest::getRegionFlag).toList(),
                    List.of(USE_BLOCKS), "YAWP should have deferred the item check before replacement");
            helper.setBlock(TARGET, Blocks.RESPAWN_ANCHOR);
        });

        InteractionResult result = click(helper, checks, TARGET, InteractionHand.MAIN_HAND, Items.GLOWSTONE);

        helper.assertValueEqual(result, InteractionResult.FAIL, "Replacement handler must be guarded before it charges");
        helper.assertValueEqual(checks.flags(), List.of(USE_BLOCKS, PLACE_BLOCKS, USE_ITEMS),
                "Replacement should run the deferred checks once");
        helper.assertBlockPresent(Blocks.RESPAWN_ANCHOR, TARGET);
        helper.assertBlockProperty(TARGET, RespawnAnchorBlock.CHARGE, 0);
        helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "Denied charge must preserve glowstone");
        helper.succeed();
    }

    @GameTest
    public void itemFallbackInSurvivalAndCreative(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(SUPPORT, Blocks.STONE);
        for (GameType mode : List.of(GameType.SURVIVAL, GameType.CREATIVE)) {
            player.setGameMode(mode);
            Checks useDenied = new Checks(player, Set.of(USE_ITEMS));
            InteractionResult ignition = click(helper, useDenied, SUPPORT, InteractionHand.MAIN_HAND, Items.FLINT_AND_STEEL);
            helper.assertValueEqual(ignition, InteractionResult.FAIL, "Ignition should be denied in " + mode);
            helper.assertValueEqual(useDenied.flags(), List.of(USE_BLOCKS, USE_ITEMS), "Item must be checked once");
            helper.assertValueEqual(useDenied.requests().getLast().getTarget(), helper.absolutePos(SUPPORT),
                    "Item permission should use the clicked position");
            helper.assertValueEqual(player.getMainHandItem().getDamageValue(), 0, "Denied ignition must not damage item");

            Checks placementDenied = new Checks(player, Set.of(PLACE_BLOCKS));
            InteractionResult placement = click(helper, placementDenied, SUPPORT, InteractionHand.MAIN_HAND, Items.DIRT);
            helper.assertValueEqual(placement, InteractionResult.CONSUME, "Placement denial should consume the click");
            helper.assertValueEqual(placementDenied.flags(), List.of(USE_BLOCKS, PLACE_BLOCKS), "Placement must precede item use");
            helper.assertValueEqual(placementDenied.requests().getLast().getTarget(), helper.absolutePos(TARGET),
                    "Placement permission should use the adjacent position");
            helper.assertBlockPresent(Blocks.AIR, TARGET);
            helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "Denied placement must preserve the stack");
        }
        helper.succeed();
    }

    @GameTest
    public void blockHandledItemAndOffhand(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(TARGET, Blocks.RESPAWN_ANCHOR);
        for (InteractionHand hand : InteractionHand.values()) {
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            Checks checks = new Checks(player, Set.of(USE_ITEMS));
            InteractionResult result = click(helper, checks, TARGET, hand, Items.GLOWSTONE);
            helper.assertValueEqual(result, InteractionResult.FAIL, "Block-handled item should be denied in " + hand);
            helper.assertValueEqual(checks.flags(), List.of(USE_BLOCKS, PLACE_BLOCKS, USE_ITEMS),
                    "Block-handled placement and item checks should run once");
            helper.assertBlockProperty(TARGET, RespawnAnchorBlock.CHARGE, 0);
            helper.assertValueEqual(player.getItemInHand(hand).getCount(), 1, "Denied charge must preserve glowstone");
        }
        Checks placementDenied = new Checks(player, Set.of(PLACE_BLOCKS));
        InteractionResult result = click(helper, placementDenied, TARGET, InteractionHand.MAIN_HAND, Items.GLOWSTONE);
        helper.assertValueEqual(result, InteractionResult.CONSUME, "The legacy placement guard must also cover charging");
        helper.assertValueEqual(placementDenied.flags(), List.of(USE_BLOCKS, PLACE_BLOCKS),
                "A denied placement should stop the checks before item use");
        helper.assertBlockProperty(TARGET, RespawnAnchorBlock.CHARGE, 0);
        helper.succeed();
    }

    @GameTest
    public void cancelledPlacementRequestWaivesItemCheck(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(SUPPORT, Blocks.STONE);
        Checks checks = new Checks(player, Set.of(USE_ITEMS), Set.of(PLACE_BLOCKS), new ArrayList<>(), null);

        InteractionResult result = click(helper, checks, SUPPORT, InteractionHand.MAIN_HAND, Items.DIRT);

        helper.assertTrue(result.consumesAction(), "Cancelling the placement check should permit the interaction");
        helper.assertBlockPresent(Blocks.DIRT, TARGET);
        helper.assertValueEqual(checks.flags(), List.of(USE_BLOCKS), "The waived placement check should skip item evaluation");
        helper.succeed();
    }

    @GameTest
    public void sneakingWithOnlyOffhandOccupied(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        helper.setBlock(SUPPORT, Blocks.STONE);
        player.setShiftKeyDown(true);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.DIRT));

        Checks emptyMainHand = new Checks(player, Set.of(USE_BLOCKS));
        InteractionResult mainHand = click(helper, emptyMainHand, SUPPORT, InteractionHand.MAIN_HAND, Items.AIR);
        helper.assertValueEqual(mainHand, InteractionResult.PASS, "An occupied offhand bypasses the block action");
        helper.assertTrue(emptyMainHand.flags().isEmpty(), "Empty main hand should reach neither guard");

        Checks checks = new Checks(player, Set.of(USE_BLOCKS, PLACE_BLOCKS));
        InteractionResult result = click(helper, checks, SUPPORT, InteractionHand.OFF_HAND, Items.DIRT);
        helper.assertValueEqual(result, InteractionResult.CONSUME, "Sneaking should reach the placement guard");
        helper.assertValueEqual(checks.flags(), List.of(PLACE_BLOCKS), "No block action should be checked");
        helper.assertBlockPresent(Blocks.AIR, TARGET);
        helper.succeed();
    }

    @GameTest
    public void inheritedItemDenialAndOwnerBypass(GameTestHelper helper) {
        ServerPlayer owner = helper.makeMockServerPlayerInLevel();
        ServerPlayer visitor = helper.makeMockServerPlayerInLevel();
        helper.setBlock(SUPPORT, Blocks.STONE);
        BlockPos clicked = helper.absolutePos(SUPPORT);
        var dimension = helper.getLevel().dimension();
        var manager = RegionManager.get();
        var levelRegions = manager.trackLevel(dimension);
        var parent = new CuboidRegion("gametest-interaction-parent", new CuboidArea(clicked, clicked), owner, dimension);
        var child = new CuboidRegion("gametest-interaction-child", new CuboidArea(clicked, clicked), dimension);
        child.setPriority(parent.getPriority() + 1);
        parent.addFlag(new BooleanFlag(USE_ITEMS));
        levelRegions.addLocal(parent);
        levelRegions.addLocal(parent, child);
        try {
            helper.assertValueEqual(FlagEvaluator.findResponsibleRegion(clicked, dimension), child,
                    "The child should own the clicked position");
            InteractionResult denied = click(helper, new Checks(visitor, Set.of()), SUPPORT,
                    InteractionHand.MAIN_HAND, Items.FLINT_AND_STEEL);
            helper.assertValueEqual(denied, InteractionResult.FAIL, "A visitor should inherit the parent denial");
            helper.assertBlockPresent(Blocks.AIR, TARGET);

            InteractionResult allowed = click(helper, new Checks(owner, Set.of()), SUPPORT,
                    InteractionHand.MAIN_HAND, Items.FLINT_AND_STEEL);
            helper.assertTrue(allowed.consumesAction(), "The parent owner should bypass the inherited denial");
            helper.assertBlockPresent(Blocks.FIRE, TARGET);
        } finally {
            parent.removeChild(child);
            levelRegions.removeLocal(child);
            levelRegions.removeLocal(parent);
        }
        helper.succeed();
    }

    private static InteractionResult click(GameTestHelper helper, Checks checks, BlockPos target,
                                           InteractionHand hand, Item item) {
        ServerPlayer player = checks.player();
        ItemStack stack = new ItemStack(item);
        player.setItemInHand(hand, stack);
        BlockPos absoluteTarget = helper.absolutePos(target);
        BlockHitResult hit = new BlockHitResult(Vec3.upFromBottomCenterOf(absoluteTarget, 1.0), Direction.UP, absoluteTarget, false);
        return ScopedValue.where(ACTIVE_CHECKS, checks)
                .call(() -> player.gameMode.useItemOn(player, helper.getLevel(), stack, hand, hit));
    }

    private record Checks(ServerPlayer player, Set<RegionFlag> denied, Set<RegionFlag> waived,
                          List<FlagCheckRequest> requests, Runnable afterYawp) {
        private Checks(ServerPlayer player, Set<RegionFlag> denied) {
            this(player, denied, Set.of(), new ArrayList<>(), null);
        }

        private List<RegionFlag> flags() {
            return requests.stream().map(FlagCheckRequest::getRegionFlag).toList();
        }
    }
}
