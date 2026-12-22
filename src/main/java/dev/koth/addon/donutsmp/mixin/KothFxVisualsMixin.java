package dev.koth.addon.donutsmp.mixin;

import dev.koth.addon.donutsmp.module.AnticheatProbeModule;
import dev.koth.addon.donutsmp.module.DonutBaseHunterModule;
import dev.koth.addon.donutsmp.module.PlayerBypassPlusModule;
import dev.koth.addon.donutsmp.module.PrimePulseFinderModule;
import dev.koth.addon.fx.KothFxVisuals;
import dev.koth.addon.fx.module.ClientModule;
import dev.koth.addon.fx.module.ModuleRegistry;
import dev.koth.module.KothRuntimeModules;
import dev.koth.module.combat.KothPvpCombat;
import java.util.List;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = KothFxVisuals.class, remap = false)
abstract class KothFxVisualsMixin {
    @Unique private static boolean donutsmp$registered;

    @Inject(method = "modules()Ljava/util/List;", at = @At("RETURN"))
    private static void donutsmp$register(CallbackInfoReturnable<List<ClientModule>> callback) {
        if (donutsmp$registered) {
            return;
        }
        var modules = callback.getReturnValue();
        ClientModule[] added = {
                new DonutBaseHunterModule(),
                new PrimePulseFinderModule(),
                new PlayerBypassPlusModule(),
                new AnticheatProbeModule()
        };
        for (ClientModule module : added) {
            if (ModuleRegistry.get(module.getClass()) == null) {
                modules.add(module);
                ModuleRegistry.add(module);
            }
        }
        donutsmp$registered = true;
    }

    @Inject(method = "tickHead", at = @At("HEAD"))
    private static void donutsmp$endSession(CallbackInfo callback) {
        if (!donutsmp$registered || MinecraftClient.getInstance().world != null) {
            return;
        }
        for (String name : List.of(
                DonutBaseHunterModule.NAME, PrimePulseFinderModule.NAME, PlayerBypassPlusModule.NAME, AnticheatProbeModule.NAME)) {
            if (KothPvpCombat.owns(name) && KothPvpCombat.enabled(name)) {
                KothRuntimeModules.setEnabled(name, false);
            }
        }
    }
}
