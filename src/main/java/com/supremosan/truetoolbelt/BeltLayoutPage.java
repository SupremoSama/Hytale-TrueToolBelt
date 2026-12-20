package com.supremosan.truetoolbelt;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.ClientCameraView;
import com.hypixel.hytale.protocol.Direction;
import com.hypixel.hytale.protocol.Position;
import com.hypixel.hytale.protocol.PositionDistanceOffsetType;
import com.hypixel.hytale.protocol.RotationType;
import com.hypixel.hytale.protocol.ServerCameraSettings;
import com.hypixel.hytale.protocol.packets.camera.SetServerCamera;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.ui.Value;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.supremosan.truetoolbelt.BeltLayout.Adjust;
import com.supremosan.truetoolbelt.BeltLayout.Field;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The tool belt layout editor (BeltLayout.ui): moves, turns and sizes the tools on each slot of the worn belt, one
 * step per click, shown on the body at once and kept in the belt item ({@link BeltLayout}).
 * <p>
 * While it is open the camera looks at the player from the front, at waist height, and the arrows walk it around
 * them; it goes back to the player's own camera when the editor closes.
 */
final class BeltLayoutPage extends InteractiveCustomUIPage<BeltLayoutPage.Event> {

    static final String DOCUMENT = "TrueBackpack/Belt/BeltLayout.ui";

    private static final Map<String, String> SLOT_BUTTONS = Map.of(
            BeltSlots.LEFT_HIP, "#SlotLeftHip",
            BeltSlots.RIGHT_HIP, "#SlotRightHip",
            BeltSlots.LEFT_THIGH, "#SlotLeftThigh",
            BeltSlots.RIGHT_THIGH, "#SlotRightThigh",
            BeltSlots.BACK, "#SlotBack");
    private static final Value<String> SLOT_STYLE = Value.ref(DOCUMENT, "SlotStyle");
    private static final Value<String> SELECTED_SLOT_STYLE = Value.ref(DOCUMENT, "SelectedSlotStyle");

    /** Each click of the view arrows walks the camera this far around the player. */
    private static final float VIEW_STEP = (float) (Math.PI / 4);
    private static final float CAMERA_DISTANCE = 2.4f;
    /** From the eyes down to the belt, so that the camera turns about the waist. */
    private static final float WAIST_BELOW_EYES = 0.7f;
    private static final float CAMERA_PITCH = -0.12f;

    private final List<String> slots;
    /** Which way the player faced when the editor opened: the front view looks back along it. */
    private final float bodyYaw;
    private String selected;
    /** The camera's place around the player, in view steps from the front. */
    private int view;
    private boolean finished;

    private BeltLayoutPage(@Nonnull PlayerRef playerRef, @Nonnull List<String> slots, float bodyYaw) {
        super(playerRef, CustomPageLifetime.CanDismiss, Event.CODEC);
        this.slots = slots;
        this.bodyYaw = bodyYaw;
        this.selected = slots.getFirst();
    }

    /** Opens the editor for the belt the player wears, in place of any page open now (the inventory). */
    static void open(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (!ref.isValid()) return;
        Player player = store.getComponent(ref, Player.getComponentType());
        PlayerRef playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        if (player == null || playerRef == null) return;
        ToolBelt.State state = ToolBelt.state(ref, store);
        if (state == null || state.slots.isEmpty()) {
            playerRef.sendMessage(Message.translation("server.truebackpack.belt.layout.noBelt"));
            return;
        }
        TransformComponent transform = store.getComponent(ref, TransformComponent.getComponentType());
        float yaw = transform == null ? 0 : transform.getRotation().yaw();
        BeltLayoutPage page = new BeltLayoutPage(playerRef, List.copyOf(state.slots), yaw);
        player.getPageManager().openCustomPage(ref, store, page);
        page.sendCamera();
    }

    @Override
    public void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder commands,
                      @Nonnull UIEventBuilder events, @Nonnull Store<EntityStore> store) {
        commands.append(DOCUMENT);
        for (var entry : SLOT_BUTTONS.entrySet()) {
            boolean present = slots.contains(entry.getKey());
            commands.set(entry.getValue() + ".Visible", present);
            if (present) events.addEventBinding(CustomUIEventBindingType.Activating, entry.getValue(),
                    EventData.of("Action", "Slot").append("Slot", entry.getKey()));
        }
        commands.set("#HipRow.Visible", slots.contains(BeltSlots.LEFT_HIP) || slots.contains(BeltSlots.RIGHT_HIP));
        commands.set("#ThighRow.Visible", slots.contains(BeltSlots.LEFT_THIGH) || slots.contains(BeltSlots.RIGHT_THIGH));
        commands.set("#BackRow.Visible", slots.contains(BeltSlots.BACK));
        for (Field field : Field.values()) {
            String id = "#" + capitalized(field);
            events.addEventBinding(CustomUIEventBindingType.Activating, id + "Less",
                    EventData.of("Action", "Less").append("Field", field.name()));
            events.addEventBinding(CustomUIEventBindingType.Activating, id + "More",
                    EventData.of("Action", "More").append("Field", field.name()));
        }
        for (String action : List.of("Mirror", "ResetSlot", "ViewLeft", "ViewRight", "Done")) {
            events.addEventBinding(CustomUIEventBindingType.Activating, "#" + action, EventData.of("Action", action));
        }
        show(commands, ref, store);
    }

    /**
     * Every button locks the page until the server answers (the client shows "Loading..." meanwhile), so each event
     * gets an update back, even one that changes nothing, unless the editor closes.
     */
    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Event event) {
        if (finished) return;
        if (ToolBelt.state(ref, store) == null) {
            // The belt came off: nothing left to edit.
            close();
            return;
        }
        if (event.action != null) apply(ref, store, event);
        if (finished) return;
        UICommandBuilder commands = new UICommandBuilder();
        show(commands, ref, store);
        sendUpdate(commands, null, false);
    }

    private void apply(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Event event) {
        Map<String, Adjust> layout = new LinkedHashMap<>(ToolBelt.layout(ref, store));
        Adjust adjust = layout.getOrDefault(selected, Adjust.NONE);
        switch (event.action) {
            case "Slot" -> {
                if (event.slot != null && slots.contains(event.slot)) selected = event.slot;
            }
            case "Less", "More" -> {
                Field field = field(event.field);
                if (field == null) return;
                double step = "More".equals(event.action) ? field.step : -field.step;
                layout.put(selected, adjust.with(field, adjust.get(field) + step));
                ToolBelt.setLayout(ref, store, layout);
            }
            case "Mirror" -> {
                String other = BeltLayout.mirrorOf(selected);
                if (other == null || !slots.contains(other)) return;
                // The values are the same on both sides (BeltLayout mirrors them on the body).
                layout.put(other, adjust);
                ToolBelt.setLayout(ref, store, layout);
            }
            case "ResetSlot" -> {
                layout.remove(selected);
                ToolBelt.setLayout(ref, store, layout);
            }
            case "ViewLeft", "ViewRight" -> {
                view += "ViewRight".equals(event.action) ? 1 : -1;
                sendCamera();
            }
            case "Done" -> close();
            default -> {
            }
        }
    }

    /** Fills in the selected slot, its values and which buttons can be used. */
    private void show(@Nonnull UICommandBuilder commands, @Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        for (var entry : SLOT_BUTTONS.entrySet()) {
            if (!slots.contains(entry.getKey())) continue;
            commands.set(entry.getValue() + ".Style", entry.getKey().equals(selected) ? SELECTED_SLOT_STYLE : SLOT_STYLE);
        }
        Adjust adjust = ToolBelt.layout(ref, store).getOrDefault(selected, Adjust.NONE);
        for (Field field : Field.values()) {
            String id = "#" + capitalized(field);
            double value = adjust.get(field);
            commands.set(id + "Value.Text", format(field, value));
            commands.set(id + "Less.Disabled", value - field.step < field.min - 1e-6);
            commands.set(id + "More.Disabled", value + field.step > field.max + 1e-6);
        }
        String other = BeltLayout.mirrorOf(selected);
        commands.set("#Mirror.Disabled", other == null || !slots.contains(other));
        commands.set("#ResetSlot.Disabled", adjust.isNone());
        commands.set("#EmptyHint.Visible", isEmpty(ref, store, selected));
    }

    private boolean isEmpty(Ref<EntityStore> ref, Store<EntityStore> store, String slot) {
        ToolBelt.State state = ToolBelt.state(ref, store);
        int index = state == null ? -1 : state.slots.indexOf(slot);
        return index < 0 || ItemStack.isEmpty(state.container.getItemStack((short) index));
    }

    /** Looks at the player's waist from the current view, the cursor free for the editor. */
    private void sendCamera() {
        if (finished) return;
        ServerCameraSettings camera = new ServerCameraSettings();
        camera.isFirstPerson = false;
        camera.distance = CAMERA_DISTANCE;
        camera.eyeOffset = true;
        camera.positionOffset = new Position(0, -WAIST_BELOW_EYES, 0);
        camera.positionDistanceOffsetType = PositionDistanceOffsetType.DistanceOffsetRaycast;
        camera.rotationType = RotationType.Custom;
        // The player's own facing would look at their back: the front view looks back along it.
        camera.rotation = new Direction((float) (bodyYaw + Math.PI + view * VIEW_STEP), CAMERA_PITCH, 0);
        camera.displayCursor = true;
        camera.allowPitchControls = false;
        playerRef.getPacketHandler().writeNoCache(new SetServerCamera(ClientCameraView.Custom, true, camera));
    }

    /** Gives the player their own camera back, once, and makes the belt key's models for the new layout. */
    private void finish() {
        if (finished) return;
        finished = true;
        playerRef.getPacketHandler().writeNoCache(new SetServerCamera(ClientCameraView.Custom, false, null));
        Ref<EntityStore> ref = playerRef.getReference();
        if (ref != null && ref.isValid()) {
            ToolBelt.prepare(ref, ref.getStore());
            BeltModels.flush();
        }
    }

    @Override
    protected void close() {
        finish();
        super.close();
    }

    @Override
    public void onDismiss(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        finish();
    }

    private static String format(Field field, double value) {
        return switch (field) {
            case TILT, TURN, ROLL -> value == 0 ? "0°" : String.format(Locale.ROOT, "%+d°", Math.round(value));
            case SIZE -> Math.round(value * 100) + "%";
            default -> value == 0 ? "0" : String.format(Locale.ROOT, "%+.1f", value);
        };
    }

    private static String capitalized(Field field) {
        String key = field.key();
        return Character.toUpperCase(key.charAt(0)) + key.substring(1);
    }

    @Nullable
    private static Field field(@Nullable String name) {
        if (name == null) return null;
        try {
            return Field.valueOf(name);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    public static final class Event {
        public static final BuilderCodec<Event> CODEC = BuilderCodec.builder(Event.class, Event::new)
                .append(new KeyedCodec<>("Action", Codec.STRING), (event, value) -> event.action = value, event -> event.action).add()
                .append(new KeyedCodec<>("Slot", Codec.STRING), (event, value) -> event.slot = value, event -> event.slot).add()
                .append(new KeyedCodec<>("Field", Codec.STRING), (event, value) -> event.field = value, event -> event.field).add()
                .build();

        String action;
        String slot;
        String field;
    }
}
