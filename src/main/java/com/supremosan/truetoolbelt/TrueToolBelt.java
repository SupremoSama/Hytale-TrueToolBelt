package com.supremosan.truetoolbelt;

import com.hypixel.hytale.logger.HytaleLogger;
import com.hypixel.hytale.server.core.plugin.JavaPlugin;
import com.hypixel.hytale.server.core.plugin.JavaPluginInit;
import com.supremosan.custominventory.api.InventoryRegistry;
import com.supremosan.custominventory.api.PlayerMotion;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The tool belt for CustomInventory's belt slot: tools hang on the hips, thighs and back, sway as the player moves,
 * and swap into the hand with the belt key.
 */
public class TrueToolBelt extends JavaPlugin {

    private static final HytaleLogger LOGGER = HytaleLogger.forEnclosingClass();
    private static final String MOTION_OWNER = "TrueToolBelt";
    private static final List<InventoryRegistry.Registration> REGISTRATIONS = new CopyOnWriteArrayList<>();

    public TrueToolBelt(JavaPluginInit init) {
        super(init);
    }

    @Override
    protected void setup() {
        com.supremosan.custominventory.CustomInventoryPlugin.get();
        BeltTooltipListener.register();
        getCommandRegistry().registerCommand(new ToolBeltCommand());
        LOGGER.atInfo().log("[TrueToolBelt] Setup complete");
    }

    @Override
    protected void start() {
        REGISTRATIONS.addAll(ToolBelt.register(this));
        int moving = PlayerMotion.register(MOTION_OWNER, TrueToolBelt.class, "belt_motion.json");
        LOGGER.atInfo().log("[TrueToolBelt] Belt tool swing added to %s player animations", moving);
        LOGGER.atInfo().log("[TrueToolBelt] Ready");
    }

    @Override
    protected void shutdown() {
        try {
            for (var registration : REGISTRATIONS) registration.close();
            REGISTRATIONS.clear();
        } finally {
            BeltTooltipListener.unregister();
            PlayerMotion.unregister(MOTION_OWNER);
        }
    }
}
