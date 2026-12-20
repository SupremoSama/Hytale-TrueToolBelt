package com.supremosan.truetoolbelt;

import com.supremosan.truetoolbelt.BeltModelBuilder.Placement;
import com.supremosan.truetoolbelt.BeltModelBuilder.Swing;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where each belt slot holds its tool, in bone space (+x is the player's left, +y up, +z forward).
 * <p>
 * A child node sits at its parent's pivot plus the parent's shape offset, so a slot hangs from the bone's pivot plus
 * the offset the game's clothes give that bone ({@link BeltModelBuilder#BONE_OFFSETS}): none for Pelvis, (0, -9, 0)
 * for the thighs. The tool belt's worn model (Items/Belts/Tool_Belt.blockymodel) uses the same frame: its belt sits
 * at y 1.5 to 6.5 on the pelvis with a loop at x +-15, and its thigh straps at y 7 and -2 on each thigh.
 * Set the slots by eye with {@code /toolbelt tune}.
 */
public final class BeltSlots {

    public static final String LEFT_HIP = "lefthip";
    public static final String RIGHT_HIP = "righthip";
    public static final String LEFT_THIGH = "leftthigh";
    public static final String RIGHT_THIGH = "rightthigh";
    public static final String BACK = "back";

    /** Every slot a belt can use. */
    public static final List<String> ALL = List.of(LEFT_HIP, RIGHT_HIP, LEFT_THIGH, RIGHT_THIGH, BACK);

    private static final Map<String, Placement> PLACEMENTS = new ConcurrentHashMap<>();

    static {
        reset();
    }

    private BeltSlots() {}

    /** Puts every slot back where the mod ships it. */
    public static void reset() {
        // The swing pivots and their node names are mirrored in tools/motion/build_belt_motion.py (SLOTS), which
        // writes how each one moves: change them together, then run it again.
        // Hips: through the belt's side loops, outside the pelvis (half width 13) and thigh, grip at the belt line,
        // head down. They hang from the loop, swing fore and aft and flare out as the player moves.
        PLACEMENTS.put(LEFT_HIP, new Placement("Pelvis", "TB-Belt-LeftHip", 15.5, 3, 0, 0, 0, 180, 0.5,
                new Swing("TB-Belt-Swing-LeftHip", 13.5, 4.3, 0)));
        PLACEMENTS.put(RIGHT_HIP, new Placement("Pelvis", "TB-Belt-RightHip", -15.5, 3, 0, 0, 0, 180, 0.5,
                new Swing("TB-Belt-Swing-RightHip", -13.5, 4.3, 0)));
        // Thighs: flat on the front of the thigh (pants front face 6.5), tucked under the belt's two thigh straps,
        // grip at the upper strap and head down towards the knee, clear of the hip slots on the outer side. They pivot
        // at the strap and flap away from the thigh as the leg swings back.
        PLACEMENTS.put(LEFT_THIGH, new Placement("L-Thigh", "TB-Belt-LeftThigh", 2, 7.5, 8, 0, 90, 180, 0.4,
                new Swing("TB-Belt-Swing-LeftThigh", 2, 7.5, 8)));
        PLACEMENTS.put(RIGHT_THIGH, new Placement("R-Thigh", "TB-Belt-RightThigh", -2, 7.5, 8, 0, 90, 180, 0.4,
                new Swing("TB-Belt-Swing-RightThigh", -2, 7.5, 8)));
        // Back: flat behind the pelvis box (half depth 9), diagonal, head low on the right, inside the body width.
        PLACEMENTS.put(BACK, new Placement("Pelvis", "TB-Belt-Back", 6, 4, -12, 0, 90, 150, 0.5, null));
    }

    @Nullable
    public static Placement get(@Nonnull String slot) {
        return PLACEMENTS.get(slot);
    }

    public static boolean exists(@Nullable String slot) {
        return slot != null && PLACEMENTS.containsKey(slot);
    }

    /** Moves a slot. Takes effect for each player the next time their belt models are refreshed. */
    public static void set(@Nonnull String slot, @Nonnull Placement placement) {
        if (!exists(slot)) throw new IllegalArgumentException("Unknown belt slot: " + slot);
        PLACEMENTS.put(slot, placement);
    }
}
