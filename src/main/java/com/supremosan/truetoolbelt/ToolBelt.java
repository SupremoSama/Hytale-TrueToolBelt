package com.supremosan.truetoolbelt;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.event.EventRegistration;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAttachment;
import com.hypixel.hytale.server.core.event.events.player.PlayerDisconnectEvent;
import com.hypixel.hytale.server.core.event.events.player.PlayerReadyEvent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.inventory.container.ItemContainer;
import com.hypixel.hytale.server.core.inventory.container.SimpleItemContainer;
import com.hypixel.hytale.server.core.inventory.container.filter.FilterActionType;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.supremosan.custominventory.api.EquipmentManager;
import com.supremosan.custominventory.api.ExtraEquipment;
import com.supremosan.custominventory.api.InventoryRegistry;
import com.supremosan.custominventory.api.PlayerModel;
import com.supremosan.custominventory.api.PlayerItems;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The tool belt: a gear item whose slots hold tools, each shown hanging from its place on the player's body.
 * <p>
 * The belt item stores its tools in its metadata ({@link BeltItems}). While it is equipped, a container built from
 * that metadata stands in for it: CustomInventory shows it on the tool belt page (the container provider below), and
 * every change to it is written straight back into the belt item. So the item always carries its tools, and when it
 * leaves the slot (moved, dropped, death drop) nothing more is needed than dropping the container.
 */
public final class ToolBelt {

    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final String KEY_PREFIX = "truebackpack:belt/";

    /** The equipped belt of each player who wears one. */
    private static final Map<UUID, State> STATES = new ConcurrentHashMap<>();

    /** An equipped belt: its id and slots, and the container standing in for its tools. */
    static final class State {
        final String beltId;
        final String itemId;
        final List<String> slots;
        final SimpleItemContainer container;
        /** How the wearer moved the tools on each slot, as stored in the belt item. */
        volatile Map<String, BeltLayout.Adjust> layout = Map.of();
        EventRegistration<Void, ItemContainer.ItemContainerChangeEvent> listener;
        /** Set when the belt left: the container may still be on screen, and must take nothing more. */
        volatile boolean closed;

        State(String beltId, String itemId, List<String> slots) {
            this.beltId = beltId;
            this.itemId = itemId;
            this.slots = slots;
            this.container = new SimpleItemContainer((short) slots.size());
        }
    }

    private static final EquipmentManager.Listener SLOT_LISTENER = new EquipmentManager.Listener() {
        @Override
        public void onEquipmentChanged(@Nonnull EquipmentManager.Change change) {
            sync(change.ref(), change.store());
        }

        @Override
        public void onVisibilityChanged(@Nonnull EquipmentManager.VisibilityChange change) {
            refreshModels(change.ref(), change.store());
        }

        /** The belt itself, around the waist and thighs; CustomInventory leaves it off while the slot is hidden. */
        @Override
        public ModelAttachment attachment(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store,
                                          @Nonnull ItemStack equipped) {
            BeltRegistry.BeltEntry entry = BeltRegistry.get(equipped.getItemId());
            return entry == null ? null : new ModelAttachment(entry.wornModel(), entry.wornTexture(), null, null, 1.0);
        }
    };

    private ToolBelt() {}

    /**
     * Registers the belt items, the slot listener and the belt page (register {@link ToolBeltCommand} in setup).
     * Close the registrations on shutdown.
     */
    public static List<InventoryRegistry.Registration> register(@Nonnull JavaPlugin plugin) {
        ExtraEquipment.registerItems(ExtraEquipment.BELT, item -> BeltRegistry.isBelt(item.getItemId()));
        List<InventoryRegistry.Registration> registrations = new ArrayList<>();
        registrations.add(EquipmentManager.addListener(ExtraEquipment.BELT, SLOT_LISTENER));
        registrations.add(EquipmentManager.setContainerProvider(ExtraEquipment.BELT, ToolBelt::container));
        // The gear on the belt page: the tool layout editor.
        registrations.add(EquipmentManager.setSettingsAction(ExtraEquipment.BELT, BeltLayoutPage::open));
        registrations.addAll(BeltHand.register(plugin));
        plugin.getEventRegistry().registerGlobal(PlayerReadyEvent.class, event -> {
            var ref = event.getPlayerRef();
            var store = ref.getStore();
            store.getExternalData().getWorld().execute(() -> {
                if (!ref.isValid() || ref.getStore() != store) return;
                var playerRef = store.getComponent(ref, PlayerRef.getComponentType());
                if (playerRef != null) BeltModels.sendAll(playerRef);
                sync(ref, store);
                BeltHand.onReady(ref, store);
                // The world's HUD was reset along with it.
                BeltHud.reshow(ref, store);
            });
        });
        plugin.getEventRegistry().registerGlobal(PlayerDisconnectEvent.class, event -> {
            UUID uuid = event.getPlayerRef().getUuid();
            BeltHand.onDisconnect(uuid);
            forget(uuid);
        });
        return registrations;
    }

    /** The equipped belt's tool container, or null without a belt. */
    @Nullable
    public static ItemContainer container(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        UUID uuid = uuid(ref, store);
        if (uuid == null) return null;
        State state = STATES.get(uuid);
        if (state == null && EquipmentManager.getEquipped(ref, store, ExtraEquipment.BELT) != null) {
            sync(ref, store);
            state = STATES.get(uuid);
        }
        return state == null ? null : state.container;
    }

    /** The equipped belt of a player who wears one, or null. */
    @Nullable
    static State state(@Nonnull UUID uuid) {
        State state = STATES.get(uuid);
        return state == null || state.closed ? null : state;
    }

    /** Like {@link #state(UUID)}, opening the belt first if it is worn but not open yet. */
    @Nullable
    static State state(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (!ref.isValid()) return null;
        UUID uuid = uuid(ref, store);
        if (uuid == null) return null;
        if (state(uuid) == null && EquipmentManager.getEquipped(ref, store, ExtraEquipment.BELT) != null) sync(ref, store);
        return state(uuid);
    }

    /**
     * Drops a player's open belt without touching the belt item or the body, for when the item changed behind the
     * container's back or the player left. It reopens from the item at the next {@link #sync}.
     */
    static void forget(@Nonnull UUID uuid) {
        State state = STATES.remove(uuid);
        if (state == null) return;
        BeltModels.release(uuid);
        state.closed = true;
        if (state.listener != null) state.listener.unregister();
        state.container.clear();
    }

    /** Which tools a belt item accepts: tools and weapons, never another belt or a backpack. */
    public static boolean accepts(@Nullable ItemStack item) {
        if (ItemStack.isEmpty(item)) return true;
        var config = item.getItem();
        // Nothing that goes in the backpack slot hangs on the belt, whichever mod supplies it.
        if (config == null || BeltRegistry.isBelt(item.getItemId())
                || ExtraEquipment.accepts(ExtraEquipment.BACKPACK, item)) return false;
        return config.getTool() != null || config.getWeapon() != null;
    }

    /** Matches the open container to the equipped belt: opens, swaps or closes it. */
    static void sync(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (!ref.isValid()) return;
        UUID uuid = uuid(ref, store);
        if (uuid == null) return;
        ItemStack belt = EquipmentManager.getEquipped(ref, store, ExtraEquipment.BELT);
        BeltRegistry.BeltEntry entry = belt == null ? null : BeltRegistry.get(belt.getItemId());
        State current = STATES.get(uuid);
        if (entry == null) {
            if (current != null) close(uuid, current, ref, store);
            return;
        }
        String id = BeltItems.instanceId(belt);
        boolean tagged = id == null;
        if (tagged) {
            id = UUID.randomUUID().toString();
            belt = BeltItems.withInstanceId(belt, id);
        }
        // A belt whose id is already open is the same belt, rewritten by save(): nothing to do.
        if (current != null && current.beltId.equals(id) && current.itemId.equals(belt.getItemId())) return;
        if (current != null) close(uuid, current, ref, store);
        // Equipment listeners hear of this write on the next tick, when the belt is already open under this id.
        if (tagged) writeBelt(ref, store, belt);
        open(uuid, ref, store, belt, entry, id);
    }

    private static void open(UUID uuid, Ref<EntityStore> ref, Store<EntityStore> store, ItemStack belt,
                             BeltRegistry.BeltEntry entry, String id) {
        State state = new State(id, belt.getItemId(), entry.slots());
        state.layout = Map.copyOf(BeltLayout.load(belt));
        List<ItemStack> tools = BeltItems.loadTools(belt);
        List<ItemStack> overflow = new ArrayList<>();
        for (int index = 0; index < tools.size(); index++) {
            ItemStack tool = tools.get(index);
            if (ItemStack.isEmpty(tool)) continue;
            if (index < state.container.getCapacity() && accepts(tool)) state.container.setItemStackForSlot((short) index, tool);
            else overflow.add(tool);
        }
        // Equipment listeners run a tick after the belt leaves its slot. Until then the container is still open, and
        // a tool taken out of it would also stay in the departed belt item: so every change checks the belt first.
        for (short slot = 0; slot < state.container.getCapacity(); slot++) {
            state.container.setSlotFilter(FilterActionType.ADD, slot,
                    (action, container, index, item) -> accepts(item) && worn(uuid, state));
            state.container.setSlotFilter(FilterActionType.REMOVE, slot, (action, container, index, item) -> worn(uuid, state));
            state.container.setSlotFilter(FilterActionType.DROP, slot, (action, container, index, item) -> worn(uuid, state));
        }
        state.listener = state.container.registerChangeEvent(change -> onToolsChanged(uuid, state));
        STATES.put(uuid, state);
        BeltHud.refresh(ref, store);
        if (!overflow.isEmpty()) {
            // Only when the belt's slot count shrank since it was saved: the extra tools go back to the player.
            save(ref, store, state);
            for (ItemStack tool : overflow) PlayerItems.giveBack(ref, tool, store);
        }
        prepare(ref, store);
        refreshModels(ref, store);
    }

    /** Whether this state's belt is the one in the player's belt slot right now. */
    private static boolean worn(UUID uuid, State state) {
        if (state.closed) return false;
        PlayerRef playerRef = Universe.get().getPlayer(uuid);
        Ref<EntityStore> ref = playerRef == null ? null : playerRef.getReference();
        if (ref == null || !ref.isValid()) return false;
        var equipment = ref.getStore().getComponent(ref, ExtraEquipment.TYPE);
        ItemStack belt = equipment == null ? null : equipment.getInventory().getItemStack(ExtraEquipment.BELT);
        return !ItemStack.isEmpty(belt) && state.beltId.equals(BeltItems.instanceId(belt));
    }

    private static void close(UUID uuid, State state, Ref<EntityStore> ref, Store<EntityStore> store) {
        state.closed = true;
        if (state.listener != null) state.listener.unregister();
        // The belt item kept its tools: empty the container so that a page still showing it has nothing to give.
        state.container.clear();
        STATES.remove(uuid, state);
        for (String slot : BeltSlots.ALL) PlayerModel.removeAttachment(uuid, KEY_PREFIX + slot);
        BeltModels.release(uuid);
        BeltHud.refresh(ref, store);
    }

    private static void onToolsChanged(UUID uuid, State state) {
        if (state.closed || STATES.get(uuid) != state) return;
        PlayerRef playerRef = Universe.get().getPlayer(uuid);
        Ref<EntityStore> ref = playerRef == null ? null : playerRef.getReference();
        if (ref == null || !ref.isValid()) return;
        Store<EntityStore> store = ref.getStore();
        save(ref, store, state);
        refreshModels(ref, store);
        BeltHud.refresh(ref, store);
    }

    /** Writes the container's tools into the equipped belt, if it is still this belt. */
    private static void save(Ref<EntityStore> ref, Store<EntityStore> store, State state) {
        ItemStack belt = EquipmentManager.getEquipped(ref, store, ExtraEquipment.BELT);
        if (belt == null || !state.beltId.equals(BeltItems.instanceId(belt))) return;
        List<ItemStack> tools = new ArrayList<>(state.container.getCapacity());
        for (short slot = 0; slot < state.container.getCapacity(); slot++) tools.add(state.container.getItemStack(slot));
        if (!BeltItems.stores(belt, tools)) writeBelt(ref, store, BeltItems.saveTools(belt, tools));
    }

    private static void writeBelt(Ref<EntityStore> ref, Store<EntityStore> store, ItemStack belt) {
        var equipment = store.getComponent(ref, ExtraEquipment.TYPE);
        if (equipment != null) equipment.getInventory().setItemStackForSlot(ExtraEquipment.BELT, belt);
    }

    /**
     * Makes, ahead of time, the model of every tool the wearer carries (hotbar and belt) on every slot of their belt,
     * so that the belt key can swap one onto the belt without sending a model then. Sent at the next
     * {@link BeltModels#flush} (refreshModels flushes).
     */
    static void prepare(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        UUID uuid = uuid(ref, store);
        State state = uuid == null ? null : STATES.get(uuid);
        if (state == null) return;
        List<ItemStack> tools = new ArrayList<>();
        InventoryComponent.Hotbar hotbar = store.getComponent(ref, InventoryComponent.Hotbar.getComponentType());
        if (hotbar != null) {
            ItemContainer hand = hotbar.getInventory();
            for (short slot = 0; slot < hand.getCapacity(); slot++) tools.add(hand.getItemStack(slot));
        }
        for (short slot = 0; slot < state.container.getCapacity(); slot++) tools.add(state.container.getItemStack(slot));
        LinkedHashSet<String> models = new LinkedHashSet<>();
        for (ItemStack tool : tools) {
            if (ItemStack.isEmpty(tool) || !accepts(tool)) continue;
            for (String slot : state.slots) {
                try {
                    ModelAttachment attachment = BeltModels.attachment(tool, slot, state.layout.get(slot));
                    if (attachment != null) models.add(attachment.getModel());
                } catch (RuntimeException failure) {
                    LOGGER.atWarning().withCause(failure).log("[ToolBelt] Could not make %s for %s", tool.getItemId(), slot);
                }
            }
        }
        BeltModels.prepare(uuid, models);
    }

    /** Shows each slot's tool on the body, or nothing when the belt slot is hidden. */
    static void refreshModels(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        UUID uuid = uuid(ref, store);
        if (uuid == null) return;
        State state = STATES.get(uuid);
        boolean visible = EquipmentManager.isVisible(ref, store, ExtraEquipment.BELT);
        ModelAttachment[] attachments = new ModelAttachment[BeltSlots.ALL.size()];
        for (int i = 0; i < attachments.length; i++) {
            String slot = BeltSlots.ALL.get(i);
            int index = state == null ? -1 : state.slots.indexOf(slot);
            ItemStack tool = index < 0 ? null : state.container.getItemStack((short) index);
            if (visible && !ItemStack.isEmpty(tool)) {
                try {
                    attachments[i] = BeltModels.attachment(tool, slot, state.layout.get(slot));
                } catch (RuntimeException failure) {
                    LOGGER.atWarning().withCause(failure).log("[ToolBelt] Could not show %s on %s", tool.getItemId(), slot);
                }
            }
        }
        // Any model made just now reaches the clients before the body that shows it.
        BeltModels.flush();
        for (int i = 0; i < attachments.length; i++) {
            String slot = BeltSlots.ALL.get(i);
            ModelAttachment attachment = attachments[i];
            if (attachment == null) PlayerModel.removeAttachment(uuid, KEY_PREFIX + slot);
            else PlayerModel.putAttachment(uuid, KEY_PREFIX + slot, attachment);
            BeltModels.use(uuid, slot, attachment == null ? null : attachment.getModel());
        }
    }

    /** How the wearer moved the tools on their belt's slots: empty when they changed nothing or wear no belt. */
    @Nonnull
    static Map<String, BeltLayout.Adjust> layout(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        State state = state(ref, store);
        return state == null ? Map.of() : state.layout;
    }

    /**
     * Changes how the tools sit on the worn belt, stores that in the belt item and shows it. False when the player
     * wears no belt.
     */
    static boolean setLayout(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store,
                             @Nonnull Map<String, BeltLayout.Adjust> layout) {
        State state = state(ref, store);
        if (state == null) return false;
        Map<String, BeltLayout.Adjust> kept = new java.util.LinkedHashMap<>();
        layout.forEach((slot, adjust) -> {
            if (adjust != null && !adjust.isNone() && state.slots.contains(slot)) kept.put(slot, adjust);
        });
        state.layout = Map.copyOf(kept);
        ItemStack belt = EquipmentManager.getEquipped(ref, store, ExtraEquipment.BELT);
        // Written with the same id: sync() then takes it for the open belt and leaves the container alone.
        if (belt != null && state.beltId.equals(BeltItems.instanceId(belt))) writeBelt(ref, store, BeltLayout.save(belt, kept));
        refreshModels(ref, store);
        return true;
    }

    /** Re-shows the belt of every player wearing one, in their own world, after slots moved. */
    static int refreshAll() {
        int count = 0;
        for (UUID uuid : STATES.keySet()) {
            PlayerRef playerRef = Universe.get().getPlayer(uuid);
            Ref<EntityStore> ref = playerRef == null ? null : playerRef.getReference();
            if (ref == null || !ref.isValid()) continue;
            Store<EntityStore> store = ref.getStore();
            store.getExternalData().getWorld().execute(() -> {
                if (ref.isValid()) refreshModels(ref, store);
            });
            count++;
        }
        return count;
    }

    @Nullable
    private static UUID uuid(Ref<EntityStore> ref, Store<EntityStore> store) {
        var playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        return playerRef == null ? null : playerRef.getUuid();
    }
}
