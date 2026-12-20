package com.supremosan.truetoolbelt;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Turns an item's hand model into a model worn on another player bone, for the tool belt slots.
 * <p>
 * Item models are character attachments already: their root node is named after the hand bone
 * ("R-Attachment"), and the client puts that root on the bone of the same name, its children in bone space.
 * This keeps the children, swaps the root for {@code bone}, and puts a slot node between them that holds
 * the slot's position and rotation. The scale goes into the children (positions, shape offsets and
 * shape stretch), so the texture layout is untouched.
 * <p>
 * A child node is placed at its parent's pivot plus the parent's shape offset. The slot node has no offset, so the
 * slot position is measured from wherever the client puts the bone's children.
 * The item root's own transform and offset are dropped: the bone replaces them, as for a held item.
 * <p>
 * The client links an attachment's nodes to the player's node tree by name, and a name already there (from
 * another attachment) takes that node's place. Two belt models with the same tool's node names would then
 * both draw at the first one's nodes, so every copied node is renamed after the slot and made unique.
 * <p>
 * The same linking makes a tool swing: a slot with a {@link Swing} hangs its tool from a pivot node of its own,
 * and the mod's player animations (belt_motion.json, merged in by CustomInventory's PlayerMotion) move that node as the player
 * walks, runs, jumps and falls. tools/motion/build_belt_motion.py simulates those tracks.
 * <p>
 * Only the root is a "piece" ({@code shape.settings.isPiece}): the client sits a piece on the node of the same name
 * that the player already has (the bone), and leaves a piece with no such node out of the animations, logging
 * "Couldn't find attachment target". So every other node, the swing and slot nodes and the tool's own locators
 * (its {@code Origin_Projectile} is a piece in the hand), is made a plain node, as the backpacks' moving parts are.
 * <p>
 * The root takes the bone's offset as the game's own clothes give it ({@link #BONE_OFFSETS}), so the belt's worn
 * model and the tools share one frame on each bone.
 */
public final class BeltModelBuilder {

    /** Bones of Common/Characters/Player.blockymodel. A root with any other name is not a character attachment. */
    public static final Set<String> PLAYER_BONES = Set.of(
            "Origin", "Mount-Attachment", "Pelvis", "Belly", "Chest", "Head", "Neck",
            "R-Shoulder", "R-Arm", "R-Forearm", "R-Hand", "R-Attachment", "R-Shoulder2",
            "L-Shoulder", "L-Arm", "L-Forearm", "L-Hand", "L-Attachment", "L-Shoulder2",
            "Back-Attachment", "R-Thigh", "R-Calf", "R-Foot", "L-Thigh", "L-Calf", "L-Foot");

    /** Shape offsets that the game's clothes give these bones (Common/Cosmetics/Pants). Other bones have none. */
    public static final Map<String, double[]> BONE_OFFSETS = Map.of(
            "L-Thigh", new double[]{0, -9, 0},
            "R-Thigh", new double[]{0, -9, 0});

    private BeltModelBuilder() {}

    /**
     * Where a slot holds its tool: position and rotation in bone space, from the bone's pivot plus its
     * {@link #BONE_OFFSETS offset}, and the tool's scale. {@code swing} is null for a slot that does not swing.
     * {@code turnX/Y/Z} turn the tool further, about the bone's own axes and its grip, after its rotation: the
     * player's own adjustments, which then tilt, turn and roll the tool the same way on every slot.
     */
    public record Placement(String bone, String slotNode, double x, double y, double z,
                            double rotX, double rotY, double rotZ, double scale, @Nullable Swing swing,
                            double turnX, double turnY, double turnZ) {

        public Placement(String bone, String slotNode, double x, double y, double z,
                         double rotX, double rotY, double rotZ, double scale, @Nullable Swing swing) {
            this(bone, slotNode, x, y, z, rotX, rotY, rotZ, scale, swing, 0, 0, 0);
        }

        /** The same slot moved, keeping its bone, node, swing and turn. */
        public Placement withPose(double x, double y, double z, double rotX, double rotY, double rotZ, double scale) {
            return new Placement(bone, slotNode, x, y, z, rotX, rotY, rotZ, scale, swing, turnX, turnY, turnZ);
        }

        /** The same slot, its tool turned about the bone's axes (degrees: X, then Y, then Z). */
        public Placement withTurn(double turnX, double turnY, double turnZ) {
            return new Placement(bone, slotNode, x, y, z, rotX, rotY, rotZ, scale, swing, turnX, turnY, turnZ);
        }
    }

    /**
     * A pivot node that the player's animations move, and where it sits, in bone space from the bone's pivot plus
     * its {@link #BONE_OFFSETS offset}. It is oriented like the bone. Its tracks come from
     * tools/motion/build_belt_motion.py, whose SLOTS must name the same node at the same place.
     */
    public record Swing(String node, double x, double y, double z) {}

    /**
     * @throws IllegalArgumentException when the model has no nodes or a root that is not a player bone
     */
    @Nonnull
    public static JsonObject build(@Nonnull JsonObject itemModel, @Nonnull Placement placement) {
        JsonArray roots = itemModel.getAsJsonArray("nodes");
        if (roots == null || roots.isEmpty()) throw new IllegalArgumentException("model has no nodes");

        JsonArray children = new JsonArray();
        JsonObject shapeTemplate = null;
        for (JsonElement element : roots) {
            JsonObject root = element.getAsJsonObject();
            String name = root.has("name") ? root.get("name").getAsString() : "";
            if (!PLAYER_BONES.contains(name)) {
                throw new IllegalArgumentException("root node '" + name + "' is not a player bone");
            }
            if (shapeTemplate == null && root.has("shape")) shapeTemplate = root.getAsJsonObject("shape");
            JsonArray rootChildren = root.getAsJsonArray("children");
            if (rootChildren == null) continue;
            for (JsonElement child : rootChildren) {
                JsonObject copy = child.getAsJsonObject().deepCopy();
                scale(copy, placement.scale());
                notPieces(copy);
                children.add(copy);
            }
        }
        if (children.isEmpty()) throw new IllegalArgumentException("model has no geometry under its root");
        Swing swing = placement.swing();
        Set<String> used = new HashSet<>(PLAYER_BONES);
        used.add(placement.slotNode());
        if (swing != null) used.add(swing.node());
        for (JsonElement child : children) rename(child.getAsJsonObject(), placement.slotNode() + "_", used);

        long[] maxId = {-1};
        boolean numericIds = collectIds(roots, maxId);
        String rootId = numericIds ? Long.toString(maxId[0] + 1) : "tb_belt_root";
        String slotId = numericIds ? Long.toString(maxId[0] + 2) : "tb_belt_slot";
        String swingId = numericIds ? Long.toString(maxId[0] + 3) : "tb_belt_swing";

        // With a swing node, the slot is placed from the swing node's pivot, so the tool stays where the placement
        // says while the animations turn it about that pivot.
        double[] from = swing == null ? new double[]{0, 0, 0} : new double[]{swing.x(), swing.y(), swing.z()};
        JsonObject slot = node(slotId, placement.slotNode(), shapeTemplate);
        slot.add("position", vector(placement.x() - from[0], placement.y() - from[1], placement.z() - from[2]));
        double[] turned = multiply(euler(placement.turnX(), placement.turnY(), placement.turnZ()),
                euler(placement.rotX(), placement.rotY(), placement.rotZ()));
        slot.add("orientation", quaternion(round(turned[0]), round(turned[1]), round(turned[2]), round(turned[3])));
        slot.add("children", children);

        JsonObject top = slot;
        if (swing != null) {
            top = node(swingId, swing.node(), shapeTemplate);
            top.add("position", vector(swing.x(), swing.y(), swing.z()));
            top.add("orientation", quaternion(0, 0, 0, 1));
            JsonArray swingChildren = new JsonArray();
            swingChildren.add(slot);
            top.add("children", swingChildren);
        }

        JsonObject root = node(rootId, placement.bone(), shapeTemplate);
        // The root alone sits on the player's bone of its name.
        root.getAsJsonObject("shape").getAsJsonObject("settings").addProperty("isPiece", true);
        root.add("position", vector(0, 0, 0));
        root.add("orientation", quaternion(0, 0, 0, 1));
        double[] offset = BONE_OFFSETS.getOrDefault(placement.bone(), new double[]{0, 0, 0});
        root.getAsJsonObject("shape").add("offset", vector(offset[0], offset[1], offset[2]));
        JsonArray rootChildren = new JsonArray();
        rootChildren.add(top);
        root.add("children", rootChildren);

        JsonObject model = new JsonObject();
        JsonArray nodes = new JsonArray();
        nodes.add(root);
        model.add("nodes", nodes);
        model.add("lod", itemModel.has("lod") ? itemModel.get("lod").deepCopy() : new com.google.gson.JsonPrimitive("auto"));
        return model;
    }

    private static JsonObject node(String id, String name, JsonObject shapeTemplate) {
        JsonObject node = new JsonObject();
        node.addProperty("id", id);
        node.addProperty("name", name);
        JsonObject shape = shapeTemplate == null ? new JsonObject() : shapeTemplate.deepCopy();
        shape.addProperty("type", "none");
        shape.add("offset", vector(0, 0, 0));
        shape.add("stretch", vector(1, 1, 1));
        if (!shape.has("textureLayout")) shape.add("textureLayout", new JsonObject());
        setPiece(shape, false);
        node.add("shape", shape);
        return node;
    }

    /** Makes a node and everything under it plain nodes, which the client animates by name (see the class notes). */
    private static void notPieces(JsonObject node) {
        if (node.has("shape") && node.get("shape").isJsonObject()) setPiece(node.getAsJsonObject("shape"), false);
        JsonArray children = node.getAsJsonArray("children");
        if (children != null) for (JsonElement child : children) notPieces(child.getAsJsonObject());
    }

    private static void setPiece(JsonObject shape, boolean piece) {
        JsonObject settings = shape.has("settings") && shape.get("settings").isJsonObject()
                ? shape.getAsJsonObject("settings") : new JsonObject();
        settings.addProperty("isPiece", piece);
        shape.add("settings", settings);
    }

    /** Prefixes the names of a node and everything under it, adding a number where a name repeats. */
    private static void rename(JsonObject node, String prefix, Set<String> used) {
        String base = prefix + (node.has("name") ? node.get("name").getAsString() : "Node");
        String name = base;
        for (int n = 2; !used.add(name); n++) name = base + "_" + n;
        node.addProperty("name", name);
        JsonArray children = node.getAsJsonArray("children");
        if (children != null) for (JsonElement child : children) rename(child.getAsJsonObject(), prefix, used);
    }

    /** Scales a node and everything under it about the parent's origin. */
    private static void scale(JsonObject node, double factor) {
        multiply(node, "position", factor);
        if (node.has("shape")) {
            JsonObject shape = node.getAsJsonObject("shape");
            multiply(shape, "offset", factor);
            if (!shape.has("stretch")) shape.add("stretch", vector(1, 1, 1));
            multiply(shape, "stretch", factor);
        }
        JsonArray children = node.getAsJsonArray("children");
        if (children != null) for (JsonElement child : children) scale(child.getAsJsonObject(), factor);
    }

    private static void multiply(JsonObject owner, String key, double factor) {
        if (!owner.has(key) || !owner.get(key).isJsonObject()) return;
        JsonObject v = owner.getAsJsonObject(key);
        for (String axis : new String[]{"x", "y", "z"}) {
            if (v.has(axis)) v.addProperty(axis, v.get(axis).getAsDouble() * factor);
        }
    }

    private static boolean collectIds(JsonArray nodes, long[] maxId) {
        boolean numeric = true;
        for (JsonElement element : nodes) {
            JsonObject node = element.getAsJsonObject();
            if (node.has("id")) {
                try {
                    maxId[0] = Math.max(maxId[0], Long.parseLong(node.get("id").getAsString()));
                } catch (NumberFormatException e) {
                    numeric = false;
                }
            }
            JsonArray children = node.getAsJsonArray("children");
            if (children != null && !collectIds(children, maxId)) numeric = false;
        }
        return numeric;
    }

    private static JsonObject vector(double x, double y, double z) {
        JsonObject v = new JsonObject();
        v.addProperty("x", x);
        v.addProperty("y", y);
        v.addProperty("z", z);
        return v;
    }

    private static JsonObject quaternion(double x, double y, double z, double w) {
        JsonObject q = new JsonObject();
        q.addProperty("x", x);
        q.addProperty("y", y);
        q.addProperty("z", z);
        q.addProperty("w", w);
        return q;
    }

    /** Rotation about X, then Y, then Z, all in the bone's axes (q = qz * qy * qx). */
    static JsonObject eulerDegrees(double rx, double ry, double rz) {
        double[] q = euler(rx, ry, rz);
        return quaternion(round(q[0]), round(q[1]), round(q[2]), round(q[3]));
    }

    private static double[] euler(double rx, double ry, double rz) {
        double[] qx = axis(1, 0, 0, rx), qy = axis(0, 1, 0, ry), qz = axis(0, 0, 1, rz);
        return multiply(qz, multiply(qy, qx));
    }

    private static double[] axis(double x, double y, double z, double degrees) {
        double half = Math.toRadians(degrees) / 2;
        double s = Math.sin(half);
        return new double[]{x * s, y * s, z * s, Math.cos(half)};
    }

    private static double[] multiply(double[] a, double[] b) {
        return new double[]{
                a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
                a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
                a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
                a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2]};
    }

    private static double round(double v) {
        double r = Math.round(v * 1e6) / 1e6;
        return r == 0 ? 0 : r;
    }
}
