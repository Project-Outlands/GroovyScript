/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.core.mixin;

import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;
import net.minecraftforge.oredict.OreDictionary;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(value = OreDictionary.class, remap = false)
public interface OreDictionaryAccessor {

    @Accessor
    static List<String> getIdToName() {
        throw new AssertionError();
    }

    @Accessor
    static Object2IntOpenHashMap<String> getNameToId() {
        throw new AssertionError();
    }

    @Accessor
    static List<NonNullList<ItemStack>> getIdToStack() {
        throw new AssertionError();
    }

    @Accessor
    static List<NonNullList<ItemStack>> getIdToStackUn() {
        throw new AssertionError();
    }

    @Accessor
    static Int2ObjectOpenHashMap<IntList> getStackToId() {
        throw new AssertionError();
    }
}
