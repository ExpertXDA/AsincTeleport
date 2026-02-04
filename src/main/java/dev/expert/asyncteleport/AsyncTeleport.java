package dev.expert.asyncteleport;

import dev.expert.asyncteleport.commands.AsyncTpCommand;
import org.bukkit.plugin.java.JavaPlugin;

public class AsyncTeleport extends JavaPlugin {
    @Override
    public void onEnable() {
        // Register executor
        this.getCommand("atp").setExecutor(new AsyncTpCommand(this));
        getLogger().info("AsincTeleport enabled.");
    }

    @Override
    public void onDisable() {
        getLogger().info("AsincTeleport disabled.");
    }
}