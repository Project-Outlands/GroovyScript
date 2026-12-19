/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.core;

import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Filters optional compatibility mixins now that Outlands registers every declared config natively.
 * Vanilla/Groovy mixins always apply; a compatibility mixin applies only when its mod is present.
 */
public class GroovyScriptMixinConfigPlugin implements IMixinConfigPlugin {

    private static final Set<String> COMPAT_PACKAGES = Set.of(
            "advancedmortars",
            "appliedenergistics2",
            "armorplus",
            "astralsorcery",
            "betterwithaddons",
            "betterwithmods",
            "thebetweenlands",
            "bloodmagic",
            "erebus",
            "botania",
            "calculator",
            "draconicevolution",
            "enderio",
            "essentialcraft",
            "extendedcrafting",
            "extrautils2",
            "forestry",
            "ic2",
            "industrialforegoing",
            "inspirations",
            "jei",
            "magneticraft",
            "mekanism",
            "pneumaticcraft",
            "primal_tech",
            "projecte",
            "pyrotech",
            "roots",
            "tcomplement",
            "tconstruct",
            "techreborn",
            "thermalexpansion",
            "woot"
    );

    @Override
    public void onLoad(String mixinPackage) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        int packageEnd = mixinClassName.lastIndexOf('.');
        if (packageEnd < 0) return true;
        String packageName = mixinClassName.substring(0, packageEnd);
        String leafPackage = packageName.substring(packageName.lastIndexOf('.') + 1);
        if (!COMPAT_PACKAGES.contains(leafPackage)) return true;
        if (!Loader.isModLoaded(leafPackage)) return false;
        if (leafPackage.equals("ic2")) {
            boolean experimental = Loader.instance().getModList().stream()
                    .filter(container -> "ic2".equals(container.getModId()))
                    .map(ModContainer::getMetadata)
                    .anyMatch(metadata -> metadata.version.contains("ex"));
            boolean classicMixin = mixinClassName.contains("ClassicCanningMachineRegistryAccessor");
            return classicMixin != experimental;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
