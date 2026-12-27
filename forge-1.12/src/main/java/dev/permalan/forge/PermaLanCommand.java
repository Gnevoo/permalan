// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.permalan.client.PermaLanClient;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraftforge.client.IClientCommand;

import java.util.Collections;
import java.util.List;

/** /permalan: runs on the host's computer, never on the server. */
final class PermaLanCommand extends CommandBase implements IClientCommand {
    @Override
    public String getName() {
        return "permalan";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/permalan enable | status | address | invite | sync";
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
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws WrongUsageException {
        if (!PermaLanClient.isLocalHost()) {
            sender.sendMessage(new TextComponentTranslation("permalan.host.not_hosting"));
            return;
        }
        switch (args.length == 1 ? args[0] : "") {
            case "enable": sender.sendMessage(PermaLanClient.enable()); break;
            case "status": PermaLanClient.openStatus(); break;
            case "address": PermaLanClient.address(); break;
            case "invite": PermaLanClient.invite(); break;
            case "sync": sender.sendMessage(PermaLanClient.syncNow()); break;
            default: throw new WrongUsageException(getUsage(sender));
        }
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args, BlockPos target) {
        return args.length == 1 ? getListOfStringsMatchingLastWord(args, "enable", "status", "address", "invite", "sync") : Collections.emptyList();
    }
}
