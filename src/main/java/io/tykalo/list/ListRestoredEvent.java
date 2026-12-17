package io.tykalo.list;

import java.util.UUID;

/**
 * Signals that a list transitioned {@code ARCHIVED -> ACTIVE} via {@link ListLifecycleService#restore}
 * (TK-260) — pulled back out of long-term storage by its owner.
 *
 * @param listId  the list that was restored
 * @param actorId the user who restored it
 */
public record ListRestoredEvent(UUID listId, UUID actorId) {
}
