package com.example.miniauth.mixin;

import com.example.miniauth.MiniAuthMod;
import com.mojang.brigadier.ParseResults;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Memblokir semua command dari pemain yang belum login. Console dan command block tidak terpengaruh. */
@Mixin(CommandManager.class)
public abstract class CommandManagerMixin {

    @Inject(method = "execute", at = @At("HEAD"), cancellable = true)
    private void miniauth$blockLockedPlayers(ParseResults<ServerCommandSource> parseResults, String command,
                                             CallbackInfoReturnable<Integer> cir) {
        ServerCommandSource source = parseResults.getContext().getSource();
        ServerPlayerEntity player = source.getPlayer();
        if (player != null && MiniAuthMod.isLocked(player)) {
            source.sendError(Text.literal("Kamu harus login dulu.").formatted(Formatting.RED));
            cir.setReturnValue(0);
        }
    }
}
