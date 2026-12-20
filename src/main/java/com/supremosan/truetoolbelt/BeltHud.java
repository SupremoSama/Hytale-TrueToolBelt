package com.supremosan.truetoolbelt;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.entities.Player;
import com.hypixel.hytale.server.core.entity.entities.player.hud.CustomUIHud;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.ui.ItemGridSlot;
import com.hypixel.hytale.server.core.ui.builder.UICommandBuilder;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import org.bson.BsonDocument;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.Objects;

/**
 * The belt's slot beside the hotbar, on the right where the utility (Z) slot sits on the left: what the selected belt
 * slot holds, which a tap of the belt key swaps with the hand. Shown only while a belt is worn.
 */
final class BeltHud extends CustomUIHud {

    static final String KEY = "TrueBackpack_Belt";
    private static final String DOCUMENT = "TrueBackpack/Belt/BeltHud.ui";

    @Nullable private ItemStack shown;

    private BeltHud(@Nonnull PlayerRef playerRef) {
        super(playerRef, KEY);
    }

    @Override
    protected void build(@Nonnull UICommandBuilder commands) {
        commands.append(DOCUMENT);
        write(commands, shown);
    }

    /** Shows the belt slot with what it should show now, or takes it away without a belt. */
    static void refresh(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        if (!ref.isValid()) return;
        Player player = store.getComponent(ref, Player.getComponentType());
        PlayerRef playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        if (player == null || playerRef == null) return;
        var huds = player.getHudManager();
        ToolBelt.State state = ToolBelt.state(playerRef.getUuid());
        if (state == null) {
            if (huds.getCustomHud(KEY) != null) huds.removeCustomHud(playerRef, KEY);
            return;
        }
        ItemStack tool = BeltHand.selectedTool(playerRef.getUuid(), state);
        if (huds.getCustomHud(KEY) instanceof BeltHud hud) {
            if (Objects.equals(tool, hud.shown)) return;
            hud.shown = tool;
            UICommandBuilder commands = new UICommandBuilder();
            write(commands, tool);
            hud.update(false, commands);
            return;
        }
        BeltHud hud = new BeltHud(playerRef);
        hud.shown = tool;
        huds.addCustomHud(playerRef, hud);
    }

    /** Shows it again from scratch, for a client that may have dropped it (joining, changing worlds). */
    static void reshow(@Nonnull Ref<EntityStore> ref, @Nonnull Store<EntityStore> store) {
        Player player = store.getComponent(ref, Player.getComponentType());
        PlayerRef playerRef = store.getComponent(ref, PlayerRef.getComponentType());
        if (player == null || playerRef == null) return;
        if (player.getHudManager().getCustomHud(KEY) != null) player.getHudManager().removeCustomHud(playerRef, KEY);
        refresh(ref, store);
    }

    private static void write(UICommandBuilder commands, @Nullable ItemStack tool) {
        ItemGridSlot slot = new ItemGridSlot();
        if (!ItemStack.isEmpty(tool)) {
            ItemStack shown = tool.withMetadata((BsonDocument) null);
            shown.setOverrideDroppedItemAnimation(tool.getOverrideDroppedItemAnimation());
            slot.setItemStack(shown);
        }
        commands.set("#TBBeltGrid.Slots", new ItemGridSlot[]{slot});
    }
}
