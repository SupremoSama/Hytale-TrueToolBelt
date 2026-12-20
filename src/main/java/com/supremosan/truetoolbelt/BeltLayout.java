package com.supremosan.truetoolbelt;

import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.ExtraInfo;
import com.hypixel.hytale.codec.schema.SchemaContext;
import com.hypixel.hytale.codec.schema.config.Schema;
import com.hypixel.hytale.codec.schema.config.StringSchema;
import com.hypixel.hytale.server.core.inventory.ItemStack;
import com.supremosan.truetoolbelt.BeltModelBuilder.Placement;
import org.bson.BsonDocument;
import org.bson.BsonDouble;
import org.bson.BsonNull;
import org.bson.BsonValue;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How the wearer moved and sized the tools on each slot of their belt, kept in the belt item (so it goes where the
 * belt goes, and everyone sees the tools where the wearer put them). Edited with {@link BeltLayoutPage}.
 * <p>
 * The values are in the wearer's terms, the same on both sides: "outward" moves a tool away from the body on whichever
 * side it hangs, and turn and roll mirror the same way, so the left and right slots can be copied onto each other.
 */
public final class BeltLayout {

    /** What a slot can change, its step on the editor's buttons and its range. */
    public enum Field {
        HEIGHT(0.5, -24, 24),
        FORWARD(0.5, -24, 24),
        OUTWARD(0.5, -24, 24),
        TILT(5, -180, 180),
        TURN(5, -180, 180),
        ROLL(5, -180, 180),
        SIZE(0.05, 0.25, 2.5);

        public final double step;
        public final double min;
        public final double max;

        Field(double step, double min, double max) {
            this.step = step;
            this.min = min;
            this.max = max;
        }

        public String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** One slot's changes. SIZE multiplies the slot's own scale; the others add to its pose. */
    public record Adjust(double height, double forward, double outward, double tilt, double turn, double roll, double size) {
        public static final Adjust NONE = new Adjust(0, 0, 0, 0, 0, 0, 1);

        public double get(@Nonnull Field field) {
            return switch (field) {
                case HEIGHT -> height;
                case FORWARD -> forward;
                case OUTWARD -> outward;
                case TILT -> tilt;
                case TURN -> turn;
                case ROLL -> roll;
                case SIZE -> size;
            };
        }

        /** This with one field set, kept in its range and rounded to its step. */
        @Nonnull
        public Adjust with(@Nonnull Field field, double value) {
            double v = Math.round(Math.max(field.min, Math.min(field.max, value)) / field.step) * field.step;
            v = Math.round(v * 1000) / 1000.0;
            return new Adjust(
                    field == Field.HEIGHT ? v : height,
                    field == Field.FORWARD ? v : forward,
                    field == Field.OUTWARD ? v : outward,
                    field == Field.TILT ? v : tilt,
                    field == Field.TURN ? v : turn,
                    field == Field.ROLL ? v : roll,
                    field == Field.SIZE ? v : size);
        }

        public boolean isNone() {
            return equals(NONE);
        }
    }

    private static final String KEY = "ToolBelt_layout";

    private static final Codec<BsonDocument> BSON_DOCUMENT = new Codec<>() {
        @Override
        public BsonDocument decode(BsonValue value, ExtraInfo extraInfo) {
            return value != null && value.isDocument() ? value.asDocument() : new BsonDocument();
        }

        @Override
        public BsonValue encode(BsonDocument value, ExtraInfo extraInfo) {
            return value != null ? value : BsonNull.VALUE;
        }

        @Override
        public @Nonnull Schema toSchema(@Nonnull SchemaContext context) {
            return new StringSchema();
        }
    };

    private BeltLayout() {}

    /** The changes stored in a belt item, by slot; slots left as the mod ships them are absent. */
    @Nonnull
    public static Map<String, Adjust> load(@Nullable ItemStack belt) {
        Map<String, Adjust> layout = new LinkedHashMap<>();
        BsonDocument document = belt == null ? null : belt.getFromMetadataOrNull(KEY, BSON_DOCUMENT);
        if (document == null) return layout;
        for (var entry : document.entrySet()) {
            if (!BeltSlots.exists(entry.getKey()) || !entry.getValue().isDocument()) continue;
            BsonDocument slot = entry.getValue().asDocument();
            Adjust adjust = Adjust.NONE;
            for (Field field : Field.values()) {
                BsonValue value = slot.get(field.key());
                if (value != null && value.isNumber()) adjust = adjust.with(field, value.asNumber().doubleValue());
            }
            if (!adjust.isNone()) layout.put(entry.getKey(), adjust);
        }
        return layout;
    }

    /** The belt item with these changes stored in it. */
    @Nonnull
    public static ItemStack save(@Nonnull ItemStack belt, @Nonnull Map<String, Adjust> layout) {
        BsonDocument document = new BsonDocument();
        for (var entry : layout.entrySet()) {
            if (entry.getValue().isNone()) continue;
            BsonDocument slot = new BsonDocument();
            for (Field field : Field.values()) {
                double value = entry.getValue().get(field);
                if (value != Adjust.NONE.get(field)) slot.put(field.key(), new BsonDouble(value));
            }
            document.put(entry.getKey(), slot);
        }
        return belt.withMetadata(KEY, document);
    }

    /** A slot's placement with the wearer's changes applied. */
    @Nonnull
    public static Placement apply(@Nonnull String slot, @Nonnull Placement base, @Nullable Adjust adjust) {
        if (adjust == null || adjust.isNone()) return base;
        // +x is the player's left: outward is +x on the left and -x on the right, and turn and roll mirror with it.
        double side = isRight(slot) ? -1 : 1;
        return base.withPose(base.x() + side * adjust.outward(), base.y() + adjust.height(), base.z() + adjust.forward(),
                        base.rotX(), base.rotY(), base.rotZ(), base.scale() * adjust.size())
                .withTurn(adjust.tilt(), side * adjust.turn(), side * adjust.roll());
    }

    /** The slot on the other side of the body, or null for one in the middle. */
    @Nullable
    public static String mirrorOf(@Nonnull String slot) {
        return switch (slot) {
            case BeltSlots.LEFT_HIP -> BeltSlots.RIGHT_HIP;
            case BeltSlots.RIGHT_HIP -> BeltSlots.LEFT_HIP;
            case BeltSlots.LEFT_THIGH -> BeltSlots.RIGHT_THIGH;
            case BeltSlots.RIGHT_THIGH -> BeltSlots.LEFT_THIGH;
            default -> null;
        };
    }

    private static boolean isRight(String slot) {
        return BeltSlots.RIGHT_HIP.equals(slot) || BeltSlots.RIGHT_THIGH.equals(slot);
    }
}
