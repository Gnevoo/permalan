// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.permalan.client.PermaLanCommands;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.client.IClientCommand;

import java.util.List;

/** /permalan: runs on the player's own computer, never on the server. */
final class PermaLanCommand extends CommandBase implements IClientCommand {
    @Override
    public String getName() {
        return "permalan";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/permalan";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public boolean allowUsageWithoutPrefix(ICommandSender sender, String message) {
        return false;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) {
        PermaLanCommands.run("/" + line(args));
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, BlockPos target) {
        return PermaLanCommands.suggest(line(args));
    }

    private String line(String[] args) {
        return getName() + " " + String.join(" ", args);
    }
}
