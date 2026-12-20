package com.supremosan.truetoolbelt;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;

/** The belt items: the slots each one has, in grid order, and the model worn around the waist. */
public final class BeltRegistry {

    public record BeltEntry(String itemId, List<String> slots, String wornModel, String wornTexture) {
        public BeltEntry {
            slots = List.copyOf(slots);
            for (String slot : slots) {
                if (!BeltSlots.exists(slot)) throw new IllegalArgumentException("Unknown belt slot: " + slot);
            }
        }

        public int capacity() { return slots.size(); }
    }

    public static final String TOOL_BELT = "Utility_Tool_Belt";

    private static final Map<String, BeltEntry> BELTS = Map.of(
            TOOL_BELT, new BeltEntry(TOOL_BELT, List.of(
                    BeltSlots.LEFT_HIP, BeltSlots.RIGHT_HIP, BeltSlots.LEFT_THIGH, BeltSlots.RIGHT_THIGH),
                    "Items/Belts/Tool_Belt.blockymodel", "Items/Belts/Tool_Belt_Texture.png"));

    private BeltRegistry() {}

    public static boolean isBelt(@Nullable String itemId) {
        return itemId != null && BELTS.containsKey(itemId);
    }

    @Nullable
    public static BeltEntry get(@Nullable String itemId) {
        return itemId == null ? null : BELTS.get(itemId);
    }
}
