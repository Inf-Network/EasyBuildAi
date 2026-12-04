package cn.infnetwork.easybuildai.api;

import java.util.Objects;

/** The reason is player-visible plain text. */
public record BuildAuthorizationDecision(boolean allowed, String reason) {
    public BuildAuthorizationDecision {
        Objects.requireNonNull(reason);
    }

    public static BuildAuthorizationDecision allow() {
        return new BuildAuthorizationDecision(true, "");
    }

    public static BuildAuthorizationDecision deny(String reason) {
        return new BuildAuthorizationDecision(false, reason);
    }
}
