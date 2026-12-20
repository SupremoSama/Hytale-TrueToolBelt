package com.supremosan.truetoolbelt;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.supremosan.custominventory.api.I18nHelper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * A belt's tooltip: how many of its slots hold a tool, then each slot and its tool. For the belt the player wears, it
 * reads the open belt.
 */
public final class BeltTooltip {

    private static final String KEY_TOOLS = "server.truebackpack.belt.tooltip.tools";
    private static final String KEY_EMPTY = "server.truebackpack.belt.tooltip.empty";
    private static final String KEY_SLOT = "server.truebackpack.belt.slot.";

    private BeltTooltip() {}

    /** The tooltip of a belt item, or null for anything else. With a viewer, their worn belt shows live. */
    @Nullable
    public static String build(@Nonnull ItemStack belt, @Nullable String language,
                               @Nullable Ref<EntityStore> viewer, @Nullable Store<EntityStore> store) {
        BeltRegistry.BeltEntry entry = BeltRegistry.get(belt.getItemId());
        if (entry == null) return null;
        List<String> slots = entry.slots();
        List<ItemStack> tools = new ArrayList<>(BeltItems.loadTools(belt));
        while (tools.size() < slots.size()) tools.add(null);

        ToolBelt.State worn = worn(belt, viewer, store);
        if (worn != null) {
            for (int index = 0; index < slots.size() && index < worn.container.getCapacity(); index++) {
                tools.set(index, worn.container.getItemStack((short) index));
            }
        }

        int used = 0;
        StringBuilder lines = new StringBuilder();
        for (int index = 0; index < slots.size(); index++) {
            ItemStack tool = tools.get(index);
            String slotName = I18nHelper.getOrFallback(language, KEY_SLOT + slots.get(index));
            lines.append("\n  ").append(slotName).append(": ");
            if (ItemStack.isEmpty(tool)) {
                lines.append(I18nHelper.getOrFallback(language, KEY_EMPTY));
                continue;
            }
            used++;
            lines.append(I18nHelper.resolveItemName(tool.getItemId(), language));
        }
        return I18nHelper.getOrFallback(language, KEY_TOOLS, used, slots.size()) + lines;
    }

    /** The viewer's open belt, when it is this very belt item. */
    @Nullable
    private static ToolBelt.State worn(ItemStack belt, @Nullable Ref<EntityStore> viewer, @Nullable Store<EntityStore> store) {
        if (viewer == null || store == null || !viewer.isValid()) return null;
        PlayerRef playerRef = store.getComponent(viewer, PlayerRef.getComponentType());
        ToolBelt.State state = playerRef == null ? null : ToolBelt.state(playerRef.getUuid());
        String id = BeltItems.instanceId(belt);
        return state != null && id != null && id.equals(state.beltId) ? state : null;
    }
}
