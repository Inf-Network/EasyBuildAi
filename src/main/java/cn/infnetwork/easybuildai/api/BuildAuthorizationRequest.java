package cn.infnetwork.easybuildai.api;

import java.util.Objects;
import java.util.UUID;

/** Immutable identity and inclusive world coordinates; no live Bukkit objects. */
public record BuildAuthorizationRequest(
        UUID playerId, UUID serverId, UUID worldId, BuildRegion region, BuildOperation operation) {
    public BuildAuthorizationRequest {
        Objects.requireNonNull(playerId);
        Objects.requireNonNull(serverId);
        Objects.requireNonNull(worldId);
        Objects.requireNonNull(region);
        Objects.requireNonNull(operation);
    }
}
