// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.forge;

import dev.hopline.compat.legacy.Texts;
import dev.permalan.client.Backups;
import dev.permalan.client.BackupsButtonLayout;
import dev.permalan.client.PermaLanClient;
import dev.permalan.client.ServerListBridge;
import dev.permalan.mc.OutsideTaskQueue;
import dev.permalan.mc.gui.Button;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.world.storage.WorldSummary;

import java.util.ArrayList;
import java.util.List;

/** What the mixins do with lambdas: before 1.12 the game closes if one of them has any (see DECISIONS.md). */
public final class MixinCalls {
    private MixinCalls() {}

    public static void shutdownLater(Minecraft mc) {
        OutsideTaskQueue.run(mc::shutdown);
    }

    public static Button menuButton(GuiScreen screen) {
        return Button.builder(Texts.translatable("permalan.status.button"), button -> PermaLanClient.openMenu(screen))
            .bounds(5, 5, 80, 20).build();
    }

    public static Button backupsButton(GuiScreen screen, BackupsButtonLayout.Box box) {
        return Button.builder(Texts.translatable("permalan.backups.open"), button -> Backups.open(screen))
            .bounds(box.getX(), box.getY(), box.getWidth(), box.getHeight()).build();
    }

    public static List<WorldSummary> withoutPermanent(List<WorldSummary> worlds) {
        List<WorldSummary> kept = new ArrayList<>(worlds);
        kept.removeIf(summary -> ServerListBridge.isPermanentWorld(summary.getFileName()));
        return kept;
    }
}
