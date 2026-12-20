package com.supremosan.truetoolbelt;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.ExtraInfo;
import com.hypixel.hytale.codec.KeyedCodec;
import com.hypixel.hytale.codec.schema.SchemaContext;
import com.hypixel.hytale.codec.schema.config.Schema;
import com.hypixel.hytale.codec.schema.config.StringSchema;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import org.bson.BsonArray;
import org.bson.BsonNull;
import org.bson.BsonValue;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What a belt item keeps in its metadata: an id that tells it apart from other belts, and its tools, one entry per
 * slot. The tools live in the item, so the belt carries them wherever it goes (chest, drop, death).
 */
public final class BeltItems {

    private static final KeyedCodec<String> ID = new KeyedCodec<>("ToolBelt_id", Codec.STRING);
    private static final String TOOLS = "ToolBelt_tools";

    private static final Codec<BsonArray> BSON_ARRAY = new Codec<>() {
        @Override
        public BsonArray decode(BsonValue value, ExtraInfo extraInfo) {
            return value != null && value.isArray() ? value.asArray() : new BsonArray();
        }

        @Override
        public BsonValue encode(BsonArray value, ExtraInfo extraInfo) {
            return value != null ? value : BsonNull.VALUE;
        }

        @Override
        public @Nonnull Schema toSchema(@Nonnull SchemaContext context) {
            return new StringSchema();
        }
    };

    private BeltItems() {}

    @Nullable
    public static String instanceId(@Nonnull ItemStack belt) {
        return belt.getFromMetadataOrNull(ID);
    }

    @Nonnull
    public static ItemStack withInstanceId(@Nonnull ItemStack belt, @Nonnull String id) {
        return belt.withMetadata(ID, id);
    }

    /** One entry per stored slot, null where it is empty. */
    @Nonnull
    public static List<ItemStack> loadTools(@Nonnull ItemStack belt) {
        BsonArray array = belt.getFromMetadataOrNull(TOOLS, BSON_ARRAY);
        List<ItemStack> tools = new ArrayList<>();
        if (array == null) return tools;
        for (BsonValue value : array) {
            tools.add(value == null || value.isNull() ? null : ItemStack.CODEC.decode(value, ExtraInfo.THREAD_LOCAL.get()));
        }
        return tools;
    }

    @Nonnull
    public static ItemStack saveTools(@Nonnull ItemStack belt, @Nonnull List<ItemStack> tools) {
        BsonArray array = new BsonArray();
        for (ItemStack tool : tools) {
            array.add(ItemStack.isEmpty(tool) ? BsonNull.VALUE : ItemStack.CODEC.encode(tool, ExtraInfo.THREAD_LOCAL.get()));
        }
        return belt.withMetadata(TOOLS, array);
    }

    /** Whether the belt already stores exactly these tools. */
    public static boolean stores(@Nonnull ItemStack belt, @Nonnull List<ItemStack> tools) {
        List<ItemStack> saved = loadTools(belt);
        int size = Math.max(saved.size(), tools.size());
        for (int i = 0; i < size; i++) {
            ItemStack a = i < saved.size() ? saved.get(i) : null;
            ItemStack b = i < tools.size() ? tools.get(i) : null;
            if (ItemStack.isEmpty(a) && ItemStack.isEmpty(b)) continue;
            if (!Objects.equals(a, b)) return false;
        }
        return true;
    }
}
