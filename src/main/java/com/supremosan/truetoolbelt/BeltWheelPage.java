package com.supremosan.truetoolbelt;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.builder.BuilderCodec;
import com.hypixel.hytale.codec.function.FunctionCodec;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.protocol.packets.interface_.CustomPageLifetime;
import com.hypixel.hytale.protocol.packets.interface_.CustomUIEventBindingType;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.entity.entities.player.pages.InteractiveCustomUIPage;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.ui.builder.EventData;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.ui.builder.UIEventBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The belt wheel, opened by holding the belt key: the belt's slots around the game's item wheel
 * (BeltWheel.ui, from tools/ui/build_belt_wheel.py). Pointing at a slice and letting the key go swaps that belt slot
 * with the hotbar slot in hand; so does clicking it. The bottom slice, the middle and Escape close it unchanged.
 * <p>
 * An open page reports no key presses, and the client reports the belt key as let go as soon as the page opens. So
 * the wheel watches the key itself: its focused hidden text field gets a KeyDown repeat every few dozen milliseconds
 * while a key is held, and the key counts as let go once they stop. The first key it sees is taken as the belt key.
 * <p>
 * The wheel never closes on a guess. Windows repeats only the last key pressed, so another key pressed while the belt
 * key is held (walking, say) ends the repeats without the belt key being let go: from then on, and whenever no
 * repeat comes at all, the wheel stays open until a slice is clicked, the belt key is pressed again, or Escape.
 * A gap in the repeats is measured both in time and in checks run between them on the world thread, so a world that
 * stalls (and then handles the queued repeats late) is not taken for a let-go key.
 * <p>
 * Each slot keeps the side of the body it hangs on: the left hip and thigh on the left, the right ones on the right.
 */
final class BeltWheelPage extends InteractiveCustomUIPage<BeltWheelPage.Event> {

    static final String DOCUMENT = "TrueBackpack/Belt/BeltWheel.ui";
    /** The bottom slice: closes the wheel. */
    static final int CANCEL = -1;
    private static final int NONE = -2;
    /** The middle of the wheel: points at nothing. */
    private static final int CENTRE = -3;

    // The game's wheel, as BeltWheel.ui lays it out.
    private static final int WIDTH = 717;
    private static final int HEIGHT = 764;
    private static final double CENTRE_X = WIDTH / 2.0;
    private static final double CENTRE_Y = HEIGHT / 2.0;
    private static final int INNER_RADIUS = 120;
    private static final int OUTER_RADIUS = 340;
    /** Height of the rows of invisible buttons that cover each slice. */
    private static final int STRIP = 12;

    /** How often the open wheel checks whether the belt key was let go. */
    static final long WATCH_MILLIS = 40;
    /** No repeat for three repeat intervals (within these bounds): the key was let go. */
    private static final long MIN_GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(200);
    private static final long MAX_GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(700);
    /** The gap used until two repeats tell the player's repeat rate. */
    private static final long FIRST_GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(450);
    /** Windows' longest key repeat delay is a second: no repeat by then, and none is coming. */
    private static final long FIRST_REPEAT_NANOS = TimeUnit.MILLISECONDS.toNanos(1050);
    /** The game's own reports of the belt key, this soon after the wheel opens, are about the press that opened it. */
    private static final long SETTLE_NANOS = TimeUnit.MILLISECONDS.toNanos(400);
    private static final int ESCAPE = 27;

    private static final String HOVER = "Hover";
    private static final String PICK = "Pick";
    private static final String KEY = "Key";

    private static final String KEY_EMPTY = "server.truebackpack.belt.tooltip.empty";
    private static final String KEY_CANCEL = "server.truebackpack.belt.wheel.cancel";

    /** The belt slot index in each of the four item slices, -1 where none. */
    private final int[] wedgeSlots;
    private final long pressNanos;
    private final long openedNanos = System.nanoTime();
    private int hovered = NONE;
    /** The belt key is still down, as far as the wheel knows; false once that can't be told (it then waits for a click). */
    private boolean keyHeld = true;
    /** The key code of the belt key, from the first key the wheel sees. */
    @Nullable private Integer beltKey;
    private long lastRepeatNanos;
    /** The time between the belt key's repeats, smoothed; 0 until two repeats came. */
    private long repeatIntervalNanos;
    /** Checks run since the last repeat. */
    private int checksSinceRepeat;
    private boolean closed;
    @Nullable private ScheduledFuture<?> watch;

    BeltWheelPage(@Nonnull PlayerRef playerRef, @Nonnull List<String> slots, long pressNanos) {
        super(playerRef, CustomPageLifetime.CanDismiss, Event.CODEC);
        this.wedgeSlots = wedges(slots);
        this.pressNanos = pressNanos;
    }

    /** Places each slot in the slice on its own side of the body, and any slot without one in the first free slice. */
    static int[] wedges(@Nonnull List<String> slots) {
        int[] wedges = {-1, -1, -1, -1};
        List<Integer> unplaced = new ArrayList<>();
        for (int index = 0; index < slots.size(); index++) {
            int wedge = switch (slots.get(index)) {
                case BeltSlots.LEFT_THIGH -> 0;
                case BeltSlots.LEFT_HIP -> 1;
                case BeltSlots.RIGHT_HIP -> 2;
                case BeltSlots.RIGHT_THIGH -> 3;
                default -> -1;
            };
            if (wedge >= 0 && wedges[wedge] < 0) wedges[wedge] = index;
            else unplaced.add(index);
        }
        for (int index : unplaced) {
            for (int wedge = 0; wedge < wedges.length; wedge++) {
                if (wedges[wedge] < 0) {
                    wedges[wedge] = index;
                    break;
                }
            }
        }
        return wedges;
    }

    /** What lies under a point of the wheel: five slices of 72 degrees from the top, clockwise, around the middle. */
    static int wedgeAt(double x, double y) {
        double dx = x - CENTRE_X;
        double dy = y - CENTRE_Y;
        double radius = Math.hypot(dx, dy);
        if (radius < INNER_RADIUS) return CENTRE;
        if (radius >= OUTER_RADIUS) return NONE;
        int slice = (int) ((Math.toDegrees(Math.atan2(dx, -dy)) + 360) % 360 / 72);
        return switch (slice) {
            case 0 -> 2;
            case 1 -> 3;
            case 2 -> CANCEL;
            case 3 -> 0;
            default -> 1;
        };
    }

    /** Starts watching the belt key; the task runs {@link #watchKey} on the world thread. */
    void watch(@Nonnull ScheduledFuture<?> task) {
        if (closed) task.cancel(false);
        else watch = task;
    }

    @Override
    public void build(@Nonnull Ref<EntityStore> ref, @Nonnull UICommandBuilder commands,
                      @Nonnull UIEventBuilder events, @Nonnull Store<EntityStore> store) {
        commands.append(DOCUMENT);
        buildHitRegions(commands, events);
        // Only a text field may take KeyDown: the client drops the connection when another element binds it.
        events.addEventBinding(CustomUIEventBindingType.KeyDown, "#TBKeys", EventData.of("Action", KEY), false);
        write(commands);
    }

    /** Rows of invisible buttons that together cover each slice and the middle, so pointing anywhere counts. */
    private void buildHitRegions(UICommandBuilder commands, UIEventBuilder events) {
        StringBuilder markup = new StringBuilder();
        int id = 0;
        for (int top = 0; top < HEIGHT; top += STRIP) {
            int height = Math.min(STRIP, HEIGHT - top);
            double middle = top + height / 2.0;
            int left = 0;
            while (left < WIDTH) {
                int wedge = usable(wedgeAt(left + .5, middle));
                int right = left + 1;
                while (right < WIDTH && usable(wedgeAt(right + .5, middle)) == wedge) right++;
                if (wedge != NONE) {
                    String selector = "#TBHit" + id++;
                    markup.append("Button ").append(selector).append(" { Anchor: (Left: ").append(left)
                            .append(", Top: ").append(top).append(", Width: ").append(right - left)
                            .append(", Height: ").append(height)
                            .append("); Background: #000000(0); Style: (Default: (), Hovered: (), Pressed: ()); }\n");
                    String value = Integer.toString(wedge);
                    events.addEventBinding(CustomUIEventBindingType.MouseEntered, selector, data(HOVER, value), false);
                    events.addEventBinding(CustomUIEventBindingType.Activating, selector, data(PICK, value), false);
                }
                left = right;
            }
        }
        commands.appendInline("#TBWedgeHits", markup.toString());
    }

    /** A slice with no belt slot in it points at nothing, like the middle. */
    private int usable(int wedge) {
        return wedge >= 0 && wedgeSlots[wedge] < 0 ? CENTRE : wedge;
    }

    private static EventData data(String action, String wedge) {
        return EventData.of("Action", action).append("Wedge", wedge);
    }

    private void write(UICommandBuilder commands) {
        ToolBelt.State state = ToolBelt.state(playerRef.getUuid());
        int selected = state == null ? -1 : BeltHand.selectedIndex(playerRef.getUuid(), state);
        for (int wedge = 0; wedge < wedgeSlots.length; wedge++) {
            ItemStack tool = toolIn(state, wedgeSlots[wedge]);
            boolean shown = !ItemStack.isEmpty(tool);
            commands.set("#TBIcon" + wedge + " #Icon.Visible", shown);
            if (shown) commands.set("#TBIcon" + wedge + " #Icon.ItemId", tool.getItemId());
            commands.set("#TBSelected" + wedge + ".Visible", wedgeSlots[wedge] >= 0 && wedgeSlots[wedge] == selected);
            commands.set("#TBHovered" + wedge + ".Visible", hovered == wedge);
        }
        commands.set("#TBHoveredCancel.Visible", hovered == CANCEL);

        // The middle shows the pointed slice, else the selected one.
        int index = hovered >= 0 ? wedgeSlots[hovered] : hovered == CANCEL ? -1 : selected;
        ItemStack tool = toolIn(state, index);
        var item = ItemStack.isEmpty(tool) ? null : tool.getItem();
        boolean cancel = hovered == CANCEL;
        commands.set("#TBCenterIcon.Visible", item != null);
        if (item != null) commands.set("#TBCenterIcon.ItemId", tool.getItemId());
        commands.set("#TBCenterHand.Visible", item == null && !cancel && index >= 0);
        commands.set("#TBCenterCancel.Visible", cancel);
        Message name = cancel ? Message.translation(KEY_CANCEL)
                : item != null ? item.getTranslationMessage()
                : index >= 0 ? Message.translation(KEY_EMPTY) : Message.raw("");
        commands.set("#TBWheelName.TextSpans", name);
    }

    @Nullable
    private static ItemStack toolIn(@Nullable ToolBelt.State state, int index) {
        if (state == null || index < 0 || index >= state.container.getCapacity()) return null;
        return state.container.getItemStack((short) index);
    }

    @Override
    public void handleDataEvent(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store, @Nonnull Event event) {
        if (closed) return;
        if (KEY.equals(event.action)) {
            onKey(ref, store, event);
            return;
        }
        int wedge;
        try {
            wedge = event.wedge == null ? NONE : Integer.parseInt(event.wedge);
        } catch (NumberFormatException ignored) {
            return;
        }
        if (wedge != CANCEL && wedge != CENTRE && (wedge < 0 || wedge >= wedgeSlots.length)) return;
        if (PICK.equals(event.action)) {
            pick(ref, store, wedge);
        } else if (HOVER.equals(event.action)) {
            // The pointer stays on the last slice it entered, as in the game's wheel, until another (or the middle).
            int now = wedge == CENTRE ? NONE : wedge;
            if (now == hovered) return;
            hovered = now;
            UICommandBuilder commands = new UICommandBuilder();
            write(commands);
            sendUpdate(commands, null, false);
        }
    }

    /** A key on the hidden field: the belt key's repeats mean it is still held; pressing it again answers the wheel. */
    private void onKey(Ref<EntityStore> ref, Store<EntityStore> store, Event event) {
        if (event.keycode == null) return;
        int key = event.keycode;
        if (key == ESCAPE) {
            close();
            return;
        }
        boolean repeat = Boolean.TRUE.equals(event.repeat);
        if (beltKey == null) {
            // The first key seen is the belt key. While it counts as held, that is the press that opened the wheel,
            // whether or not the client calls it a repeat; once the wheel waits for a click, a new press answers it.
            beltKey = key;
            if (keyHeld) {
                repeated();
                return;
            }
        }
        if (key != beltKey) {
            // Another key: the belt key stops repeating (Windows repeats only the last key), so it can't be watched.
            if (!repeat) keyHeld = false;
            return;
        }
        if (repeat) {
            // Still held (repeats can come back after a long stall that looked like a let-go key).
            keyHeld = true;
            repeated();
            return;
        }
        // The belt key pressed again: take the pointed slice, or close.
        if (hovered == NONE) close();
        else pick(ref, store, hovered);
    }

    private void repeated() {
        long now = System.nanoTime();
        if (lastRepeatNanos != 0) {
            long interval = now - lastRepeatNanos;
            if (interval < FIRST_REPEAT_NANOS) {
                repeatIntervalNanos = repeatIntervalNanos == 0 ? interval : (repeatIntervalNanos * 3 + interval) / 4;
            }
        }
        lastRepeatNanos = now;
        checksSinceRepeat = 0;
    }

    /** How long without a repeat means the belt key was let go. */
    private long gapNanos() {
        if (repeatIntervalNanos == 0) return FIRST_GAP_NANOS;
        return Math.max(MIN_GAP_NANOS, Math.min(MAX_GAP_NANOS, repeatIntervalNanos * 3));
    }

    /** Every few dozen milliseconds, on the world thread: has the belt key been let go? */
    void watchKey(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (closed) return;
        checksSinceRepeat++;
        if (!keyHeld) return;
        long now = System.nanoTime();
        if (lastRepeatNanos == 0) {
            // No repeat reaches the wheel: it stays open, and a click picks.
            if (now - pressNanos >= FIRST_REPEAT_NANOS) keyHeld = false;
            return;
        }
        long gap = gapNanos();
        // Checks and repeats queue on the world thread in the order they came, so a stalled world can't fake a gap.
        if (now - lastRepeatNanos < gap || checksSinceRepeat * TimeUnit.MILLISECONDS.toNanos(WATCH_MILLIS) < gap) return;
        keyHeld = false;
        if (hovered != NONE) pick(ref, store, hovered);
    }

    /**
     * The game reported the belt key let go. It does that when the page opens, about the press that opened it, so
     * this counts only later, while the belt key is not repeating, and with a slice pointed at.
     */
    void actionReleased(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (closed || hovered == NONE || settling()) return;
        if (keyHeld && lastRepeatNanos != 0 && System.nanoTime() - lastRepeatNanos < gapNanos()) return;
        pick(ref, store, hovered);
    }

    /** The game reported the belt key pressed while the wheel is open: like pressing it again, once it can't be watched. */
    void actionPressed(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (closed || keyHeld || settling()) return;
        if (hovered == NONE) close();
        else pick(ref, store, hovered);
    }

    private boolean settling() {
        return System.nanoTime() - openedNanos < SETTLE_NANOS;
    }

    private void pick(Ref<EntityStore> ref, Store<EntityStore> store, int wedge) {
        close();
        if (wedge >= 0 && wedgeSlots[wedge] >= 0) BeltHand.pick(ref, store, wedgeSlots[wedge]);
    }

    private void stopWatching() {
        ScheduledFuture<?> task = watch;
        watch = null;
        if (task != null) task.cancel(false);
    }

    private void closed() {
        closed = true;
        stopWatching();
        BeltHand.wheelClosed(playerRef.getUuid(), this);
    }

    @Override
    protected void close() {
        if (closed) return;
        closed();
        super.close();
    }

    @Override
    public void onDismiss(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        closed();
    }

    public static final class Event {
        private static final Codec<Integer> OPTIONAL_INTEGER = new FunctionCodec<>(Codec.INTEGER, value -> value, value -> value);

        public static final BuilderCodec<Event> CODEC = BuilderCodec.builder(Event.class, Event::new)
                .append(new KeyedCodec<>("Action", Codec.STRING), (event, value) -> event.action = value, event -> event.action).add()
                .append(new KeyedCodec<>("Wedge", Codec.STRING), (event, value) -> event.wedge = value, event -> event.wedge).add()
                // Filled in by the client for KeyDown.
                .append(new KeyedCodec<>("Keycode", OPTIONAL_INTEGER), (event, value) -> event.keycode = value, event -> event.keycode).add()
                .append(new KeyedCodec<>("Repeat", Codec.BOOLEAN), (event, value) -> event.repeat = value, event -> event.repeat).add()
                .build();

        String action;
        String wedge;
        Integer keycode;
        Boolean repeat;
    }
}
