package com.supremosan.truetoolbelt;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.hypixel.hytale.common.util.ArrayUtil;
import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.protocol.ToClientPacket;
import com.hypixel.hytale.protocol.packets.setup.AssetFinalize;
import com.hypixel.hytale.protocol.packets.setup.AssetInitialize;
import com.hypixel.hytale.protocol.packets.setup.AssetPart;
import com.hypixel.hytale.protocol.packets.setup.RequestCommonAssetsRebuild;
import com.hypixel.hytale.server.core.asset.common.CommonAsset;
import com.hypixel.hytale.server.core.asset.common.CommonAssetModule;
import com.hypixel.hytale.server.core.asset.common.CommonAssetRegistry;
import com.hypixel.hytale.server.core.asset.type.model.config.ModelAttachment;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.supremosan.truetoolbelt.BeltModelBuilder.Placement;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes the worn model of a tool on a belt slot from the tool's own hand model, once per (model, placement).
 * <p>
 * Generated models are registered with {@link CommonAssetRegistry} and sent by {@link #flush}, without the "asset
 * added" notification that {@link CommonAssetModule#addCommonAsset} shows in every world. Players who join later get
 * them from {@link #sendAll}.
 * <p>
 * Each send ends with a request that every client rebuild its common assets, which stalls the game for a moment. So
 * models made together go out together, behind one request; the models a wearer may swap onto a slot next are made
 * when the belt opens ({@link #prepare}); and a model no one shows any more is kept a while ({@link #SPARE}), so that
 * swapping a tool back puts it on the belt without sending anything.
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
    /** The models each wearer may swap onto a slot next, made ahead of time. */
    private static final Map<UUID, Set<String>> PREPARED = new HashMap<>();
    /** How many generated models no one uses are kept; the layout editor leaves one behind at every click. */
    private static final int SPARE = 48;
    /** Generated models no one uses, oldest first. */
    private static final Set<String> UNUSED = new LinkedHashSet<>();
    /** Models made since the last {@link #flush}, not sent yet. */
    private static final List<CommonAsset> PENDING = new ArrayList<>();

    private BeltModels() {}

    /**
     * The attachment that shows the tool on the slot, moved by the wearer's {@code adjust}, or null when the tool has
     * no model that can be worn. A model made for it is sent at the next {@link #flush}.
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
        if (model != null) UNUSED.remove(model);
        if (old != null && !old.equals(model)) dropIfUnused(old);
    }

    /** Records the models a wearer may swap onto a slot next (see {@link ToolBelt#prepare}), in place of the last set. */
    public static synchronized void prepare(@Nonnull UUID player, @Nonnull Collection<String> models) {
        Set<String> kept = new HashSet<>(models);
        UNUSED.removeAll(kept);
        Set<String> old = kept.isEmpty() ? PREPARED.remove(player) : PREPARED.put(player, kept);
        if (old == null) return;
        for (String model : old) {
            if (!kept.contains(model)) dropIfUnused(model);
        }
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
        Set<String> prepared = PREPARED.remove(player);
        if (prepared != null) dropped.addAll(prepared);
        for (String model : dropped) dropIfUnused(model);
    }

    /** Keeps a model no one uses among the spares, and drops the oldest spares past {@link #SPARE}. */
    private static void dropIfUnused(String model) {
        if (!GENERATED.containsKey(model) || IN_USE.containsValue(model)) return;
        for (Set<String> prepared : PREPARED.values()) {
            if (prepared.contains(model)) return;
        }
        UNUSED.remove(model);
        UNUSED.add(model);
        Iterator<String> oldest = UNUSED.iterator();
        while (UNUSED.size() > SPARE) {
            String spare = oldest.next();
            oldest.remove();
            GENERATED.remove(spare);
            // Clients that have it keep their copy; one who needs it again gets it made and sent anew.
            CommonAssetRegistry.removeCommonAssetByName(PACK, spare);
        }
    }

    /**
     * Sends the models made since the last flush to every player, followed by a single request to rebuild their
     * common assets. Call it before showing them, in the same tick.
     */
    public static void flush() {
        List<CommonAsset> assets;
        synchronized (BeltModels.class) {
            if (PENDING.isEmpty()) return;
            assets = new ArrayList<>(PENDING);
            PENDING.clear();
        }
        List<ToClientPacket> packets = new ArrayList<>();
        for (CommonAsset asset : assets) {
            byte[] bytes = asset.getBlob().join();
            packets.add(new AssetInitialize(asset.toPacket(), bytes.length));
            for (byte[] part : ArrayUtil.split(bytes, CommonAssetModule.MAX_FRAME)) packets.add(new AssetPart(part));
            packets.add(new AssetFinalize());
        }
        // In the same batch as the assets, so that no client rebuilds before it has them all.
        packets.add(new RequestCommonAssetsRebuild());
        Universe.get().broadcastPacket(packets.toArray(ToClientPacket[]::new));
        LOGGER.atFine().log("[ToolBelt] Sent %d generated models", assets.size());
    }

    /** Sends every generated model to a player who joined after it was made. */
    public static void sendAll(@Nonnull PlayerRef player) {
        List<CommonAsset> assets;
        synchronized (BeltModels.class) {
            assets = new ArrayList<>(GENERATED.values());
        }
        if (assets.isEmpty()) return;
        CommonAssetModule.get().sendAssetsToPlayer(player.getPacketHandler(), assets, true);
    }

    @Nullable
    private static synchronized String model(@Nonnull String itemModel, @Nonnull String slot, @Nonnull Placement placement) {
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
            PENDING.add(asset);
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
