package com.supremosan.truetoolbelt;

import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.InventorySection;
import com.hypixel.hytale.protocol.ItemWithAllMetadata;
import com.hypixel.hytale.protocol.packets.inventory.UpdatePlayerInventory;
import com.hypixel.hytale.server.core.asset.type.item.config.metadata.ItemDisplayMetadata;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.io.adapter.PacketAdapters;
import com.hypixel.hytale.server.core.io.adapter.PacketFilter;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.supremosan.custominventory.CustomInventoryPlugin;
import com.supremosan.custominventory.api.InventoryItemTooltipContext;
import com.supremosan.custominventory.api.InventoryItemTooltipDefinition;
import com.supremosan.custominventory.api.InventoryRegistry;
import org.bson.BsonDocument;
import org.bson.BsonString;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.Map;

/**
 * Shows a belt's tools in its tooltip: in CustomInventory's pages through its tooltip registry, and in the game's own
 * inventory packets (hotbar, storage and the rest) by writing the list into the item's description.
 */
public final class BeltTooltipListener {

    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final ThreadLocal<Boolean> PROCESSING = ThreadLocal.withInitial(() -> false);

    private static PacketFilter registration;
    private static InventoryRegistry.Registration customInventoryRegistration;

    private BeltTooltipListener() {
    }

    public static synchronized void register() {
        if (registration == null) registration = PacketAdapters.registerOutbound(BeltTooltipListener::onOutbound);
        if (customInventoryRegistration == null) {
            customInventoryRegistration = CustomInventoryPlugin.get().getInventoryRegistry().registerItemTooltip(
                    new InventoryItemTooltipDefinition("truetoolbelt:tools", 0, BeltTooltipListener::customInventoryTooltip));
        }
    }

    public static synchronized void unregister() {
        if (customInventoryRegistration != null) {
            customInventoryRegistration.close();
            customInventoryRegistration = null;
        }
        if (registration != null) {
            PacketAdapters.deregisterOutbound(registration);
            registration = null;
        }
    }

    @Nullable
    private static String customInventoryTooltip(InventoryItemTooltipContext item) {
        ItemStack stack = item.stack();
        if (!BeltRegistry.isBelt(stack.getItemId())) return null;
        return BeltTooltip.build(stack, item.inventory().playerRef().getLanguage(), item.inventory().ref(), item.inventory().store());
    }

    private static void onOutbound(@Nonnull PlayerRef playerRef, @Nonnull com.hypixel.hytale.protocol.Packet packet) {
        if (PROCESSING.get()) return;
        if (!(packet instanceof UpdatePlayerInventory inventory)) return;
        PROCESSING.set(true);
        try {
            String language = playerRef.getLanguage();
            processSection(inventory.hotbar, language);
            processSection(inventory.storage, language);
            processSection(inventory.utility, language);
            processSection(inventory.tools, language);
            processSection(inventory.backpack, language);
            processSection(inventory.abilitySlots, language);
            processSection(inventory.runeBag, language);
        } catch (Exception e) {
            LOGGER.atWarning().log("[TrueToolBelt] Error processing tooltip metadata: " + e.getMessage());
        } finally {
            PROCESSING.set(false);
        }
    }

    private static void processSection(@Nullable InventorySection section, String language) {
        if (section == null || section.items == null) return;
        for (Map.Entry<Integer, ItemWithAllMetadata> entry : section.items.entrySet()) {
            ItemWithAllMetadata item = entry.getValue();
            if (item == null || item.itemId.isBlank() || !BeltRegistry.isBelt(item.itemId)) continue;
            ItemStack stack = buildFakeStack(item);
            if (stack == null) continue;
            String tooltip = BeltTooltip.build(stack, language, null, null);
            if (tooltip == null) continue;
            ItemWithAllMetadata clone = item.clone();
            attachTooltip(clone, tooltip);
            entry.setValue(clone);
        }
    }

    private static void attachTooltip(@Nonnull ItemWithAllMetadata item, @Nonnull String tooltip) {
        BsonDocument root;
        try {
            root = item.metadata != null && !item.metadata.isBlank() ? BsonDocument.parse(item.metadata) : new BsonDocument();
        } catch (Exception e) {
            root = new BsonDocument();
        }
        BsonDocument display = root.getDocument(ItemDisplayMetadata.KEY, new BsonDocument()).clone();
        display.put("Description", new BsonDocument("RawText", new BsonString(tooltip)));
        root.put(ItemDisplayMetadata.KEY, display);
        item.metadata = root.toJson();
    }

    @Nullable
    private static ItemStack buildFakeStack(ItemWithAllMetadata item) {
        try {
            return new ItemStack(item.itemId, item.quantity,
                    item.metadata != null && !item.metadata.isBlank() ? BsonDocument.parse(item.metadata) : new BsonDocument());
        } catch (Exception e) {
            return null;
        }
    }
}
