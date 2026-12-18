package se.aurellgoods.platform.web;

import java.util.UUID;

/**
 * Parses a UUID from a path variable inside the controller method. A string that is no UUID cannot name an existing
 * resource, so it gets the same 404 as an unknown ID.
 *
 * <p>Take the path variable as a {@code String} and call this, rather than declaring {@code @PathVariable UUID}:
 * Spring converts typed arguments before {@code @PreAuthorize} runs, so a caller with the wrong role would get 400 or
 * 404 for a malformed ID instead of 403.
 */
public final class ResourceIds {

    private ResourceIds() {
    }

    /** @throws NotFoundException if {@code id} is not a UUID */
    public static UUID uuid(String id, String resource) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new NotFoundException(resource);
        }
    }
}
