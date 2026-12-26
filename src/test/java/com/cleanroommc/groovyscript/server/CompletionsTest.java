package com.cleanroommc.groovyscript.server;

import net.minecraft.util.ResourceLocation;
import org.eclipse.lsp4j.CompletionItem;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompletionsTest {

    @Test
    void emptyFilterCompletesNamespacesInsteadOfEveryRegistryPath() {
        Completions items = new Completions(10_000);
        items.setFilter("");
        items.addAllOfRegistry(registryKeys(), "");

        assertEquals(List.of("foo:", "groovyscript:", "minecraft:"), labels(items));
    }

    @Test
    void namespaceOnlyFilterCompletesAllPathsInThatNamespace() {
        Completions items = new Completions(10_000);
        items.setFilter("minecraft:");
        items.addAllOfRegistry(registryKeys(), "minecraft:");

        assertEquals(List.of("minecraft:diamond", "minecraft:diamond_sword", "minecraft:stone"), labels(items));
    }

    @Test
    void prefixWithoutColonUsesTheMinecraftDefaultNamespace() {
        Completions items = new Completions(10_000);
        items.setFilter("dia");
        items.addAllOfRegistry(registryKeys(), "dia");

        assertEquals(List.of("minecraft:diamond", "minecraft:diamond_sword"), labels(items));
    }

    @Test
    void prefixWithoutColonAlsoCompletesKnownNamespaces() {
        Completions items = new Completions(10_000);
        items.setFilter("groov");
        items.addAllOfRegistry(registryKeys(), "groov");

        assertEquals(List.of("groovyscript:"), labels(items));
    }

    @Test
    void colonSwitchesCompletionToPathsWithinTheNamespace() {
        Completions items = new Completions(10_000);
        items.setFilter("minecraft:dia");
        items.addAllOfRegistry(registryKeys(), "minecraft:dia");

        assertEquals(List.of("minecraft:diamond", "minecraft:diamond_sword"), labels(items));
    }

    private static List<ResourceLocation> registryKeys() {
        return List.of(
                new ResourceLocation("minecraft:diamond"),
                new ResourceLocation("minecraft:diamond_sword"),
                new ResourceLocation("minecraft:stone"),
                new ResourceLocation("groovyscript:test_item"),
                new ResourceLocation("foo:bar"));
    }

    private static List<String> labels(Completions items) {
        return items.stream().map(CompletionItem::getLabel).collect(Collectors.toList());
    }

    @Test
    void keepsRegistryEntriesBeyondTheLegacyThousandItemLimit() {
        Completions items = new Completions(10_000);
        for (int i = 0; i < 2_000; i++) {
            items.add(new CompletionItem("minecraft:test_" + i));
        }
        items.add(new CompletionItem("minecraft:diamond"));

        assertEquals(2_001, items.size());
        assertTrue(items.stream().anyMatch(item -> item.getLabel().equals("minecraft:diamond")));
    }

    @Test
    void appliesThePrefixFilterBeforeCountingTowardTheLimit() {
        Completions items = new Completions(1_000);
        items.setFilter("diamond");
        for (int i = 0; i < 2_000; i++) {
            items.add(new CompletionItem("minecraft:test_" + i));
        }
        items.add(new CompletionItem("minecraft:diamond"));

        assertEquals(1, items.size());
        assertEquals("minecraft:diamond", items.getFirst().getLabel());
    }
}
