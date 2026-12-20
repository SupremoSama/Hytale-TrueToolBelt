package com.supremosan.truetoolbelt;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.CommandContext;
import com.hypixel.hytale.server.core.command.system.arguments.system.RequiredArg;
import com.hypixel.hytale.server.core.command.system.arguments.types.ArgTypes;
import com.hypixel.hytale.server.core.command.system.basecommands.AbstractPlayerCommand;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.supremosan.truetoolbelt.BeltModelBuilder.Placement;

import javax.annotation.Nonnull;
import java.util.Locale;

/**
 * Admin tool to place the belt slots by eye: {@code /toolbelt tune} moves a slot for everyone wearing a belt, until
 * the server restarts. Copy the numbers you like into {@link BeltSlots#reset}.
 */
public final class ToolBeltCommand extends AbstractPlayerCommand {

    private static final String USAGE = String.join("\n",
            "/toolbelt slots  - list the slot positions",
            "/toolbelt tune <slot> <x> <y> <z> <rotX> <rotY> <rotZ> <scale>  - move a slot (bone space: +x left, +y up, +z forward)",
            "/toolbelt reset  - put every slot back where the mod ships it",
            "/toolbelt edit  - open the tool layout editor for your own belt (also the gear on the belt page)",
            "Slots: " + String.join(", ", BeltSlots.ALL));

    private final RequiredArg<String> argsArg;

    public ToolBeltCommand() {
        super("toolbelt", "Place the tool belt slots");
        this.requirePermission("truebackpack.command.toolbelt");
        this.argsArg = this.withRequiredArg("args", "slots|tune|reset ...", ArgTypes.GREEDY_STRING);
    }

    @Override
    protected void execute(@Nonnull CommandContext context, @Nonnull Store<EntityStore> store,
                           @Nonnull Ref<EntityStore> ref, @Nonnull PlayerRef playerRef, @Nonnull World world) {
        String[] args = argsArg.get(context).trim().toLowerCase(Locale.ROOT).split("\\s+");
        try {
            switch (args[0]) {
                case "slots" -> {
                    for (String slot : BeltSlots.ALL) reply(context, "%s = %s", slot, describe(BeltSlots.get(slot)));
                }
                case "tune" -> {
                    if (args.length != 9 || !BeltSlots.exists(args[1])) throw new IllegalArgumentException(USAGE);
                    Placement old = BeltSlots.get(args[1]);
                    Placement placement = old.withPose(number(args[2]), number(args[3]), number(args[4]),
                            number(args[5]), number(args[6]), number(args[7]), number(args[8]));
                    BeltSlots.set(args[1], placement);
                    int players = ToolBelt.refreshAll();
                    reply(context, "%s = %s (%d belt%s updated)", args[1], describe(placement), players, players == 1 ? "" : "s");
                }
                case "edit" -> BeltLayoutPage.open(ref, store);
                case "reset" -> {
                    BeltSlots.reset();
                    ToolBelt.refreshAll();
                    reply(context, "Slots reset");
                }
                default -> context.sendMessage(Message.raw(USAGE));
            }
        } catch (IllegalArgumentException e) {
            context.sendMessage(Message.raw(e.getMessage()));
        }
    }

    private static double number(String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not a number: " + text);
        }
    }

    private static String describe(Placement p) {
        return String.format(Locale.ROOT, "%s pos (%.1f, %.1f, %.1f) rot (%.0f, %.0f, %.0f) scale %.2f%s",
                p.bone(), p.x(), p.y(), p.z(), p.rotX(), p.rotY(), p.rotZ(), p.scale(),
                p.swing() == null ? "" : ", swings from " + p.swing().node());
    }

    private static void reply(CommandContext context, String format, Object... args) {
        context.sendMessage(Message.raw("[ToolBelt] " + String.format(Locale.ROOT, format, args)));
    }
}
