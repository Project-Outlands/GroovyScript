/*
 * Copyright (c) 2022-2026 CleanroomMC contributors
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package net.prominic.groovyls.classindex;

/**
 * A member resolved through an MCP/SRG name mapping.
 */
public record MemberRef(
        String owner,
        String name,
        String descriptor,
        boolean method) {
}
