# Fabric 26.2 block interactions

## Item guard design

Fabric's block callback runs before Minecraft dispatches either the block action or the item action. In Minecraft 26.2, the base `BlockBehaviour.useItemOn` only returns `TRY_WITH_EMPTY_HAND`. If a block class comes from the Minecraft code source and inherits that implementation, the item and placement checks can wait until the item fallback. A button or chest can consume the click before the item checks run. Overrides and third-party block classes keep the early guard because they can use the item or change the world even when they return `PASS`. This also means a benign branch of a mixed handler can still be blocked. Support for such a branch requires auditing the handler and guarding its item-specific effect. A mod that injects item-dependent side effects into an otherwise passive vanilla handler invalidates the classification.

The guard caches method lookup with `ClassValue`. Reflection runs once per concrete block class in normal server use. Each server call also creates a small, scoped attempt so the Fabric callback and the vanilla fallback can share a decision without carrying state between clicks. The guard rechecks classification if a later Fabric callback swaps the target block. It preserves the existing placement target and delay before inventory reconciliation.

## Fabric callback compatibility

**Deferral extends the existing callback-ordering limitation to subsequent `UseBlockCallback` listeners on eligible interactions.** A listener that ran before YAWP could already handle the click before YAWP checked it. When YAWP defers the item and placement checks, a later listener can also apply an effect and consume the click before the deferred guard runs. A listener that mutates state and returns `PASS` can apply its effect before the guard as well. Fabric's lower-level `BlockEvents.USE_ITEM_ON` and `USE_WITHOUT_ITEM` callbacks can likewise handle an interaction before the fallback check.

If a later listener replaces the block and returns `PASS`, YAWP reclassifies the replacement before vanilla dispatches to it. That check covers the replacement's vanilla handler. Effects already applied by a listener are outside the guard.

## Manual matrix

Start a disposable **local** Fabric 26.2 server with Fabric API `0.161.0+26.2` and the built YAWP JAR, or use `./gradlew :fabric:runServer` with a local client. Create a protected region and a nested child region. Use a non-owner without OP bypass and a region owner. Run the cases in Survival and Creative. Start with `use-blocks` unrestricted and change one protection at a time unless the row calls for a combination.

| Case | Expected result |
| --- | --- |
| Press a button, pull a lever, open a door or open an allowed chest with an empty hand, inert item, flint and steel or block item. Deny `use-items`, then also deny `place-blocks`. | The normal block action succeeds. No placement, ignition, item cost or item-denial message occurs. |
| Deny `use-blocks`, `access-container` and `access-enderchest` in turn. | Each still prevents its respective action. Verify ordinary clicks and sneaking with both hands empty. |
| Sneak with both hands empty, only the main hand occupied, only the offhand occupied and both occupied. Use an item in the offhand with a target that passes the main hand. | Block use follows vanilla's secondary-use rules. Actual item use and placement remain subject to the flags. |
| Try flint and steel and fire charges on ordinary blocks, candles, candle cakes and campfires with `use-items` denied. | No ignition or item cost. With the flag allowed, verify a permitted control. |
| Try TNT ignition, charging an anchor, campfire food, cauldron use, pumpkin carving, honey harvesting, composting, sign applicators, statue scraping, and item insertion into pots, cake, bookshelves, lecterns, shelves, jukeboxes and vaults. | With `use-items` denied and other relevant flags permissive, there is no priming, charge, transformation, insertion or item cost. Check permitted controls. |
| Deny `place-blocks` with `use-items` allowed. Test ordinary blocks, replaceable targets, configured item IDs and tags, glow berries, potting a plant, adding a candle to cake and anchor charging. | The existing placement rules apply at the adjacent face position. Denied placement leaves world and server inventory unchanged and the client's inventory reconciles. |
| Put the player, clicked block and adjacent face position on opposite sides of a region edge in turn. Include an item whose block interaction can fall through to separate air use. | Block and item-on-block checks use the clicked position. Placement uses the adjacent position. The separate air-use check uses the player position. |
| Repeat with owner bypass, a denial inherited by an unset child, an explicit child override and a parent set to override children. | The existing effective flag decision applies independently to block action, item use and placement. |

## Independent TNT issue

The release's Fabric `TntBlockMixin` targets the call to `super.useItemOn`, which the flint-and-steel and fire-charge branch skips. Test direct priming with `use-items` allowed and only `ignite-explosives` denied to isolate that issue. Verify priming separately from the later explosion, which has its own guard. The interaction regression patch preserves the `use-items` guard on TNT and leaves the TNT mixin's injection point as-is.
