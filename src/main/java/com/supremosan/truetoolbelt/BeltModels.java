package com.supremosan.truetoolbelt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.asset.common.CommonAsset;
import com.hypixel.hytale.server.core.asset.common.CommonAssetModule;
import com.hypixel.hytale.server.core.asset.common.CommonAssetRegistry;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAttachment;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.supremosan.truetoolbelt.BeltModelBuilder.Placement;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes the worn model of a tool on a belt slot from the tool's own hand model, once per (model, placement).
 * <p>
 * Generated models are registered with {@link CommonAssetRegistry} and sent with {@link CommonAssetModule#sendAsset},
 * which skips the "asset added" notification that {@link CommonAssetModule#addCommonAsset} shows in every world.
 * Players who join later get them from {@link #sendAll}.
 * <p>
 * A model is kept while some player shows it ({@link #use}): the belt layout editor makes a new one at every click,
 * and those left behind are dropped, so that players who join get only the models in use.
 */
public final class BeltModels {

    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final String PACK = "TrueToolBelt";
    private static final String FOLDER = "Items/TrueBackpack/Belt/";
    /** Changes the generated names whenever the builder's output changes, so no client keeps an old copy. */
    private static final String BUILDER_VERSION = "5";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** Generated model name to asset. */
    private static final Map<String, CommonAsset> GENERATED = new ConcurrentHashMap<>();
    /** Generated names whose source model can't be worn (no player-bone root, missing). Not tried again. */
    private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
    /** The generated model each player shows on each slot, by "uuid/slot". */
    private static final Map<String, String> IN_USE = new HashMap<>();

    private BeltModels() {}

    /**
     * The attachment that shows the tool on the slot, moved by the wearer's {@code adjust}, or null when the tool has
     * no model that can be worn.
     */
    @Nullable
    public static ModelAttachment attachment(@Nonnull ItemStack tool, @Nonnull String slot, @Nullable BeltLayout.Adjust adjust) {
        var item = tool.getItem();
        Placement placement = BeltSlots.get(slot);
        if (item == null || placement == null || item.getModel() == null || item.getTexture() == null) return null;
        String model = model(item.getModel(), slot, BeltLayout.apply(slot, placement, adjust));
        return model == null ? null : new ModelAttachment(model, item.getTexture(), null, null, 1.0);
    }

    /**
     * Records which generated model a player now shows on a slot (null for none), and drops the one it showed before
     * if no one else shows it.
     */
    public static synchronized void use(@Nonnull UUID player, @Nonnull String slot, @Nullable String model) {
        String key = player + "/" + slot;
        String old = model == null ? IN_USE.remove(key) : IN_USE.put(key, model);
        if (old != null && !old.equals(model)) dropIfUnused(old);
    }

    /** Forgets every model a player shows, for when they leave or take the belt off. */
    public static synchronized void release(@Nonnull UUID player) {
        String prefix = player + "/";
        List<String> dropped = new ArrayList<>();
        IN_USE.entrySet().removeIf(entry -> {
            if (!entry.getKey().startsWith(prefix)) return false;
            dropped.add(entry.getValue());
            return true;
        });
        for (String model : dropped) dropIfUnused(model);
    }

    private static void dropIfUnused(String model) {
        if (IN_USE.containsValue(model) || GENERATED.remove(model) == null) return;
        // Clients that have it keep their copy; one who needs it again gets it made and sent anew.
        CommonAssetRegistry.removeCommonAssetByName(PACK, model);
    }

    /** Sends every generated model to a player who joined after it was made. */
    public static void sendAll(@Nonnull PlayerRef player) {
        if (GENERATED.isEmpty()) return;
        CommonAssetModule.get().sendAssetsToPlayer(player.getPacketHandler(), new ArrayList<>(GENERATED.values()), true);
    }

    @Nullable
    private static String model(@Nonnull String itemModel, @Nonnull String slot, @Nonnull Placement placement) {
        String identity = BUILDER_VERSION + "\n" + itemModel + "\n" + placement;
        String hash = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString().substring(0, 8);
        String stem = itemModel.substring(itemModel.lastIndexOf('/') + 1).replace(".blockymodel", "");
        String name = FOLDER + stem + "_" + slot + "_" + hash + ".blockymodel";
        if (GENERATED.containsKey(name)) return name;
        if (FAILED.contains(name)) return null;
        try {
            CommonAsset source = CommonAssetRegistry.getByName(itemModel);
            if (source == null) throw new IllegalArgumentException("model not found");
            JsonObject json = JsonParser.parseString(new String(source.getBlob().join(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            byte[] bytes = GSON.toJson(BeltModelBuilder.build(json, placement)).getBytes(StandardCharsets.UTF_8);
            var asset = new GeneratedAsset(name, bytes);
            CommonAssetRegistry.addCommonAsset(PACK, asset);
            GENERATED.put(name, asset);
            CommonAssetModule.get().sendAsset(asset, true);
            LOGGER.atFine().log("[ToolBelt] Generated %s (%d bytes) from %s", name, bytes.length, itemModel);
            return name;
        } catch (RuntimeException failure) {
            FAILED.add(name);
            LOGGER.atInfo().log("[ToolBelt] %s can't be worn on a belt: %s", itemModel, failure.getMessage());
            return null;
        }
    }

    private static final class GeneratedAsset extends CommonAsset {
        private final byte[] bytes;

        private GeneratedAsset(String name, byte[] bytes) {
            super(name, bytes);
            this.bytes = bytes;
        }

        @Override
        protected CompletableFuture<byte[]> getBlob0() {
            return CompletableFuture.completedFuture(bytes);
        }

        @Override
        protected java.lang.foreign.MemorySegment readBlobPrefix(int length) {
            var segment = java.lang.foreign.MemorySegment.ofArray(bytes);
            return segment.byteSize() > length ? segment.asSlice(0, length) : segment;
        }
    }
}
