/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package com.cleanroommc.groovyscript.server;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.registries.IForgeRegistry;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

public class Completions extends ArrayList<CompletionItem> {

    private final int limit;
    private String filter;

    public Completions(int limit) {
        this.limit = limit;
        this.filter = null;
    }

    public int getLimit() {
        return limit;
    }

    public boolean reachedLimit() {
        return size() >= this.limit;
    }

    public void setFilter(String filter) {
        this.filter = filter.toLowerCase(Locale.ENGLISH);
    }

    @Override
    public boolean add(CompletionItem item) {
        if (filter == null || item.getLabel().toLowerCase(Locale.ENGLISH).contains(filter)) {
            return super.add(item);
        }
        return false;
    }

    public <V> void addAll(Iterable<V> values, Function<V, @Nullable CompletionItem> toCompletionItem) {
        for (V v : values) {
            if (reachedLimit()) break;
            CompletionItem item = toCompletionItem.apply(v);
            if (item != null) {
                add(item);
            }
        }
    }

    public <V> void addAll(V[] values, Function<V, @Nullable CompletionItem> toCompletionItem) {
        for (V v : values) {
            if (reachedLimit()) break;
            CompletionItem item = toCompletionItem.apply(v);
            if (item != null) {
                add(item);
            }
        }
    }

    public <V> void addAllNamed(Iterable<V> values, Function<V, String> toString) {
        addAll(values, v -> {
            String s = toString.apply(v);
            if (s != null) {
                var item = new CompletionItem(toString.apply(v));
                item.setKind(CompletionItemKind.Constant);
                return item;
            }
            return null;
        });
    }

    public void addAllNamed(Iterable<ResourceLocation> values) {
        addAllNamed(values, ResourceLocation::toString);
    }

    public void addAllOfRegistry(IForgeRegistry<?> registry) {
        addAllOfRegistry(registry.getKeys(), filter == null ? "" : filter);
    }

    void addAllOfRegistry(Iterable<ResourceLocation> keys, String currentFilter) {
        int colon = currentFilter.indexOf(':');
        if (colon < 0) {
            Set<String> namespaces = new TreeSet<>();
            List<ResourceLocation> defaultNamespaceMatches = new ArrayList<>();
            for (ResourceLocation key : keys) {
                namespaces.add(key.getNamespace());
                if (!currentFilter.isEmpty()
                        && "minecraft".equals(key.getNamespace())
                        && key.getPath().startsWith(currentFilter)) {
                    defaultNamespaceMatches.add(key);
                }
            }
            for (String namespace : namespaces) {
                if (namespace.startsWith(currentFilter)) {
                    addNamespace(namespace);
                }
            }
            addAllNamed(defaultNamespaceMatches);
            return;
        }

        String namespace = currentFilter.substring(0, colon);
        String pathPrefix = currentFilter.substring(colon + 1);
        List<ResourceLocation> matches = new ArrayList<>();
        for (ResourceLocation key : keys) {
            if ((namespace.isEmpty() || namespace.equals(key.getNamespace()))
                    && key.getPath().startsWith(pathPrefix)) {
                matches.add(key);
            }
        }
        addAllNamed(matches);
    }

    private void addNamespace(String namespace) {
        if (reachedLimit()) {
            return;
        }
        CompletionItem item = new CompletionItem(namespace + ":");
        item.setKind(CompletionItemKind.Constant);
        add(item);
    }

    public Either<List<CompletionItem>, CompletionList> getResult(boolean incomplete) {
        return incomplete || reachedLimit() ? Either.forRight(new CompletionList(true, this)) : Either.forLeft(this);
    }
}
