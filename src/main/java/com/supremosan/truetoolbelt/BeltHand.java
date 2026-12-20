package com.supremosan.truetoolbelt;

import com.hypixel.hytale.builtin.buildertools.BuilderToolsSystems;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.component.AddReason;
import com.hypixel.hytale.component.ComponentType;
import com.hypixel.hytale.component.Holder;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.RemoveReason;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.dependency.Dependency;
import com.hypixel.hytale.component.dependency.Order;
import com.hypixel.hytale.component.dependency.SystemDependency;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.component.system.HolderSystem;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.event.events.player.PlayerInputActionEvent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.modules.entity.player.PlayerSavingSystems;
import com.hypixel.hytale.server.core.modules.entity.player.PlayerSystems;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.supremosan.custominventory.api.ExtraEquipment;
import com.supremosan.custominventory.api.InventoryRegistry;
import com.supremosan.custominventory.api.PlayerItems;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The belt key (X by default, rebindable in the game's controls). A tap swaps the selected belt slot with the hotbar
 * slot in hand: the belt's tool goes into the hand's slot, and what was there hangs on the belt in its place. Tapping
 * again swaps them back. Holding the key opens the belt wheel ({@link BeltWheelPage}) to swap another slot, which
 * becomes the selected one.
 * <p>
 * The tool is a real hotbar item while in hand, so it is used, shown and animated like any other. An item in hand
 * that can't hang on the belt (not a tool or weapon) goes to the inventory instead.
 * <p>
 * Builds before this one held a drawn tool in the player's tools section, tagged with its belt and slot. The game
 * clears that section whenever the player entity is added, so {@link Guard} still moves any such tool back into its
 * belt first.
 */
public final class BeltHand {

    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();

    /** The input action asset, {@code Server/InputActions/TrueBackpack_ToolBelt.json}. */
    static final String ACTION = "TrueBackpack_ToolBelt";
    /** A press held this long opens the wheel; a shorter one is a tap. */
    private static final long HOLD_MILLIS = 220;
    /**
     * A press this soon after a wheel closed is the key that was held through it: the game reports a held key as
     * pressed again when a page closes. It neither opens the wheel again nor swaps.
     */
    private static final long REOPEN_GUARD_NANOS = TimeUnit.MILLISECONDS.toNanos(450);
    /** Tag of a tool drawn into the tools section by an earlier build. */
    private static final KeyedCodec<String> HELD_TAG = new KeyedCodec<>("ToolBelt_held", Codec.STRING);

    private static final String KEY_CANT_HANG = "server.truebackpack.belt.cantHang";
    private static final String KEY_NO_ROOM = "server.truebackpack.belt.noRoom";

    private static final class Press {
        final long nanos = System.nanoTime();
        volatile ScheduledFuture<?> timer;
    }

    /** The belt slot each player's belt key swaps. */
    private static final Map<UUID, String> SELECTED = new ConcurrentHashMap<>();
    private static final Map<UUID, Press> PRESSES = new ConcurrentHashMap<>();
    private static final Map<UUID, BeltWheelPage> WHEELS = new ConcurrentHashMap<>();
    /** When each player's last wheel closed. */
    private static final Map<UUID, Long> CLOSED_AT = new ConcurrentHashMap<>();

    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "TrueToolBelt-BeltHand");
        thread.setDaemon(true);
        return thread;
    });

    private BeltHand() {}

    /** Registers the belt key and the guard. */
    static List<InventoryRegistry.Registration> register(@Nonnull JavaPlugin plugin) {
        plugin.registerInputAction(PlayerInputActionEvent.Started.class, ACTION, BeltHand::onPress);
        plugin.registerInputAction(PlayerInputActionEvent.Completed.class, ACTION, event -> onRelease(event, false));
        plugin.registerInputAction(PlayerInputActionEvent.Canceled.class, ACTION, event -> onRelease(event, true));
        plugin.getEntityStoreRegistry().registerSystem(new Guard());
        return List.of();
    }

    // ---- What the belt shows ------------------------------------------------------------------------------------

    /** The belt slot index the belt key swaps: the chosen one, else the first slot holding a tool, else the first slot. */
    static int selectedIndex(@Nonnull UUID uuid, @Nonnull ToolBelt.State state) {
        int chosen = state.slots.indexOf(SELECTED.getOrDefault(uuid, ""));
        if (chosen >= 0) return chosen;
        for (int index = 0; index < state.container.getCapacity(); index++) {
            if (!ItemStack.isEmpty(state.container.getItemStack((short) index))) return index;
        }
        return state.slots.isEmpty() ? -1 : 0;
    }

    @Nullable
    static ItemStack selectedTool(@Nonnull UUID uuid, @Nonnull ToolBelt.State state) {
        int index = selectedIndex(uuid, state);
        return index < 0 ? null : state.container.getItemStack((short) index);
    }

    // ---- The key --------------------------------------------------------------------------------------------------

    private static void onPress(PlayerInputActionEvent.Started event) {
        Ref<EntityStore> ref = event.getPlayerRef();
        if (ref == null || !ref.isValid()) return;
        Store<EntityStore> store = ref.getStore();
        UUID uuid = event.getPlayerRefComponent().getUuid();
        BeltWheelPage wheel = WHEELS.get(uuid);
        if (wheel != null) {
            wheel.actionPressed(ref, store);
            return;
        }
        Long closedAt = CLOSED_AT.get(uuid);
        if (closedAt != null && System.nanoTime() - closedAt < REOPEN_GUARD_NANOS) return;
        if (ToolBelt.state(ref, store) == null) return;
        Press previous = PRESSES.remove(uuid);
        if (previous != null && previous.timer != null) previous.timer.cancel(false);
        Press press = new Press();
        PRESSES.put(uuid, press);
        var world = store.getExternalData().getWorld();
        press.timer = TIMER.schedule(() -> world.execute(() -> {
            if (PRESSES.remove(uuid, press) && ref.isValid()) openWheel(ref, store, event.getPlayerRefComponent(), press.nanos);
        }), HOLD_MILLIS, TimeUnit.MILLISECONDS);
    }

    private static void onRelease(PlayerInputActionEvent event, boolean canceled) {
        UUID uuid = event.getPlayerRefComponent().getUuid();
        Ref<EntityStore> ref = event.getPlayerRef();
        Press press = PRESSES.remove(uuid);
        if (press != null && press.timer != null) press.timer.cancel(false);
        if (ref == null || !ref.isValid()) return;
        Store<EntityStore> store = ref.getStore();
        BeltWheelPage wheel = WHEELS.get(uuid);
        if (wheel != null) {
            if (!canceled) wheel.actionReleased(ref, store);
            return;
        }
        if (press != null && !canceled) tap(ref, store);
    }

    private static void openWheel(Ref<EntityStore> ref, Store<EntityStore> store, PlayerRef playerRef, long pressNanos) {
        ToolBelt.State state = ToolBelt.state(ref, store);
        Player player = store.getComponent(ref, Player.getComponentType());
        if (state == null || player == null || player.getPageManager().getCustomPage() != null) return;
        BeltWheelPage wheel = new BeltWheelPage(playerRef, state.slots, pressNanos);
        WHEELS.put(playerRef.getUuid(), wheel);
        player.getPageManager().openCustomPage(ref, store, wheel);
        var world = store.getExternalData().getWorld();
        wheel.watch(TIMER.scheduleAtFixedRate(() -> world.execute(() -> {
            if (ref.isValid()) wheel.watchKey(ref, store);
        }), BeltWheelPage.WATCH_MILLIS, BeltWheelPage.WATCH_MILLIS, TimeUnit.MILLISECONDS));
    }

    static void wheelClosed(@Nonnull UUID uuid, @Nonnull BeltWheelPage wheel) {
        if (WHEELS.remove(uuid, wheel)) CLOSED_AT.put(uuid, System.nanoTime());
    }

    /** A tap: swaps the selected belt slot with the hand. */
    private static void tap(Ref<EntityStore> ref, Store<EntityStore> store) {
        UUID uuid = uuid(ref, store);
        ToolBelt.State state = uuid == null ? null : ToolBelt.state(ref, store);
        if (state == null) return;
        int index = selectedIndex(uuid, state);
        if (index >= 0) swap(ref, store, index);
    }

    /** A slice of the wheel: selects that belt slot and swaps it with the hand. */
    static void pick(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, int index) {
        if (ref.isValid() && index >= 0) swap(ref, store, index);
    }

    // ---- Swapping -------------------------------------------------------------------------------------------------

    /**
     * Swaps a belt slot with the active hotbar slot: the belt's tool into the hand, the hand's item onto the belt.
     * An item in hand that can't hang on the belt goes to the inventory instead (with no room there, nothing moves).
     */
    private static void swap(Ref<EntityStore> ref, Store<EntityStore> store, int index) {
        ToolBelt.State state = ToolBelt.state(ref, store);
        InventoryComponent.Hotbar hotbar = store.getComponent(ref, InventoryComponent.Hotbar.getComponentType());
        PlayerRef playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        if (state == null || hotbar == null || playerRef == null || index < 0 || index >= state.container.getCapacity()) return;
        ItemContainer hand = hotbar.getInventory();
        short active = hotbar.getActiveSlot();
        if (active < 0 || active >= hand.getCapacity()) return;
        SELECTED.put(playerRef.getUuid(), state.slots.get(index));

        ItemStack tool = state.container.getItemStack((short) index);
        ItemStack held = hand.getItemStack(active);
        boolean hasTool = !ItemStack.isEmpty(tool);
        boolean hasHeld = !ItemStack.isEmpty(held);
        if (hasHeld && !ToolBelt.accepts(held)) {
            if (!hasTool) {
                playerRef.sendMessage(Message.translation(KEY_CANT_HANG));
                BeltHud.refresh(ref, store);
                return;
            }
            if (!stash(ref, store, held)) {
                playerRef.sendMessage(Message.translation(KEY_NO_ROOM));
                BeltHud.refresh(ref, store);
                return;
            }
            hand.removeItemStackFromSlot(active);
            hasHeld = false;
        }
        if (hasTool && !state.container.removeItemStackFromSlot((short) index).succeeded()) {
            BeltHud.refresh(ref, store);
            return;
        }
        if (hasHeld) hand.removeItemStackFromSlot(active);
        if (hasTool && !hand.setItemStackForSlot(active, tool).succeeded()) PlayerItems.giveBack(ref, tool, store);
        if (hasHeld && !state.container.setItemStackForSlot((short) index, held).succeeded()) {
            PlayerItems.giveBack(ref, held, store);
        }
        BeltHud.refresh(ref, store);
    }

    /** Puts an item in the inventory (then the backpack), whole or not at all. */
    private static boolean stash(Ref<EntityStore> ref, Store<EntityStore> store, ItemStack item) {
        List<ComponentType<EntityStore, ? extends InventoryComponent>> sections = List.of(
                InventoryComponent.Storage.getComponentType(),
                InventoryComponent.Backpack.getComponentType());
        for (var section : sections) {
            InventoryComponent component = store.getComponent(ref, section);
            if (component != null && component.getInventory().addItemStack(item, true, false, true).succeeded()) return true;
        }
        return false;
    }

    // ---- Lifecycle ------------------------------------------------------------------------------------------------

    static void onReady(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        UUID uuid = uuid(ref, store);
        if (uuid == null) return;
        // The world's pages were reset with the world: no wheel is open any more.
        WHEELS.remove(uuid);
        Press press = PRESSES.remove(uuid);
        if (press != null && press.timer != null) press.timer.cancel(false);
    }

    static void onDisconnect(@Nonnull UUID uuid) {
        WHEELS.remove(uuid);
        CLOSED_AT.remove(uuid);
        Press press = PRESSES.remove(uuid);
        if (press != null && press.timer != null) press.timer.cancel(false);
        SELECTED.remove(uuid);
    }

    // ---- The guard (tools drawn by earlier builds) ----------------------------------------------------------------

    /**
     * Before the player is saved on leaving a world, and before the builder tools refill clears the tools section
     * on entering one, moves any tool an earlier build drew into the tools section back into the worn belt item
     * (else the inventory).
     */
    static final class Guard extends HolderSystem<EntityStore> {
        private final Set<Dependency<EntityStore>> dependencies = new HashSet<>();

        Guard() {
            after(PlayerSystems.PlayerInitSystem.class);
            before(BuilderToolsSystems.EnsureBuilderTools.class);
            before(PlayerSavingSystems.EntityRemovedSystem.class);
        }

        private void after(Class<? extends com.hypixel.hytale.component.system.ISystem<EntityStore>> system) {
            if (EntityStore.REGISTRY.hasSystemClass(system)) dependencies.add(new SystemDependency<>(Order.AFTER, system));
        }

        private void before(Class<? extends com.hypixel.hytale.component.system.ISystem<EntityStore>> system) {
            if (EntityStore.REGISTRY.hasSystemClass(system)) dependencies.add(new SystemDependency<>(Order.BEFORE, system));
            else LOGGER.atWarning().log("[ToolBelt] %s is not registered: drawn tools are not guarded against it", system.getSimpleName());
        }

        @Override
        public void onEntityAdd(@Nonnull Holder<EntityStore> holder, @Nonnull AddReason reason, @Nonnull Store<EntityStore> store) {
            safely(holder, store);
        }

        @Override
        public void onEntityRemoved(@Nonnull Holder<EntityStore> holder, @Nonnull RemoveReason reason, @Nonnull Store<EntityStore> store) {
            safely(holder, store);
        }

        /** Never lets a failure here stop the player from being saved or set up. */
        private static void safely(Holder<EntityStore> holder, Store<EntityStore> store) {
            try {
                rescue(holder, store);
            } catch (RuntimeException failure) {
                LOGGER.atWarning().withCause(failure).log("[ToolBelt] Could not put back a drawn tool");
            }
        }

        @Nonnull
        @Override
        public Query<EntityStore> getQuery() {
            return Query.and(Player.getComponentType(), InventoryComponent.Tool.getComponentType());
        }

        @Nonnull
        @Override
        public Set<Dependency<EntityStore>> getDependencies() {
            return dependencies;
        }
    }

    private static void rescue(Holder<EntityStore> holder, Store<EntityStore> store) {
        InventoryComponent.Tool tools = holder.getComponent(InventoryComponent.Tool.getComponentType());
        if (tools == null) return;
        ItemContainer inventory = tools.getInventory();
        boolean found = false;
        for (short slot = 0; slot < inventory.getCapacity(); slot++) {
            ItemStack stack = inventory.getItemStack(slot);
            String tag = ItemStack.isEmpty(stack) ? null : stack.getFromMetadataOrNull(HELD_TAG);
            if (tag == null) continue;
            found = true;
            inventory.removeItemStackFromSlot(slot, false);
            if (tools.getActiveSlot() == slot) {
                try {
                    // Else the client would be told to hold this (now empty) tools slot when it next joins.
                    tools.setActiveSlot(InventoryComponent.INACTIVE_SLOT_INDEX, holder, store);
                } catch (RuntimeException ignored) {
                    // The store is shutting down: the next join puts it right.
                }
            }
            ItemStack tool = stack.withMetadata(HELD_TAG, null);
            if (!rescueInto(holder, tool, tag)) {
                // Nowhere to go: leave it where it was, still tagged, for the next chance.
                inventory.setItemStackForSlot(slot, stack, false);
                LOGGER.atWarning().log("[ToolBelt] No room to put back drawn %s", tool.getItemId());
            }
        }
        if (!found) return;
        tools.setUsingToolsItem(false);
        PlayerRef playerRef = holder.getComponent(PlayerRef.getComponentType());
        // Its belt container no longer matches the belt item: it reopens from the item when the player is ready.
        if (playerRef != null) ToolBelt.forget(playerRef.getUuid());
    }

    private static boolean rescueInto(Holder<EntityStore> holder, ItemStack tool, String tag) {
        int split = tag.lastIndexOf('/');
        String beltId = split < 0 ? "" : tag.substring(0, split);
        String slot = split < 0 ? tag : tag.substring(split + 1);
        ExtraEquipment equipment = holder.getComponent(ExtraEquipment.TYPE);
        ItemStack belt = equipment == null ? null : equipment.getInventory().getItemStack(ExtraEquipment.BELT);
        BeltRegistry.BeltEntry entry = ItemStack.isEmpty(belt) ? null : BeltRegistry.get(belt.getItemId());
        if (entry != null && ToolBelt.accepts(tool)) {
            List<ItemStack> stored = new ArrayList<>(BeltItems.loadTools(belt));
            int size = entry.slots().size();
            while (stored.size() < size) stored.add(null);
            int index = beltId.equals(BeltItems.instanceId(belt)) ? entry.slots().indexOf(slot) : -1;
            if (index < 0 || !ItemStack.isEmpty(stored.get(index))) {
                index = -1;
                for (int i = 0; i < size; i++) {
                    if (ItemStack.isEmpty(stored.get(i))) {
                        index = i;
                        break;
                    }
                }
            }
            if (index >= 0) {
                stored.set(index, tool);
                equipment.getInventory().setItemStackForSlot(ExtraEquipment.BELT, BeltItems.saveTools(belt, stored), false);
                return true;
            }
        }
        List<ComponentType<EntityStore, ? extends InventoryComponent>> sections = List.of(
                InventoryComponent.Hotbar.getComponentType(),
                InventoryComponent.Storage.getComponentType(),
                InventoryComponent.Backpack.getComponentType());
        for (var section : sections) {
            InventoryComponent component = holder.getComponent(section);
            if (component != null && component.getInventory().addItemStack(tool).succeeded()) return true;
        }
        return false;
    }

    @Nullable
    private static UUID uuid(Ref<EntityStore> ref, Store<EntityStore> store) {
        PlayerRef playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        return playerRef == null ? null : playerRef.getUuid();
    }
}
