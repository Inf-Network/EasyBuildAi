package cn.infnetwork.easybuildai.api;

/** Register through Bukkit ServicesManager. Called off the server thread.
 * Implementations must be thread-safe, honour interruption and avoid synchronous Bukkit world access.
 * Every registered provider must allow the request. Exceptions and timeouts deny it.
 */
@FunctionalInterface
public interface BuildAuthorizationProvider {
    BuildAuthorizationDecision authorize(BuildAuthorizationRequest request) throws Exception;
}
