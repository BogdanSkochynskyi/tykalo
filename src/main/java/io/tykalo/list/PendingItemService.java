package io.tykalo.list;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The "saved for later" bucket (TK-255): foundation for the close-list carry-over (TK-254), "save for
 * later" from a task (TK-256), the pending screen (TK-257) and tag-matched suggestions on new lists
 * (TK-258). Pending items live independently of the list lifecycle — deferring removes nothing from a
 * list, and restoring re-materialises the item as a {@link Task} in a target list.
 *
 * <p>The actor-less methods do not enforce permission: they run within a flow that has already authorised
 * the user (e.g. MEMBER+ to add items in TK-256, or a list the user just created in TK-258). The
 * actor-aware {@link #restore(UUID, UUID, UUID)} and {@link #drop(UUID, UUID)} used by the pending screen
 * (TK-257) enforce ownership of the item and the add-items permission on the target list themselves.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PendingItemService {

    private final PendingItemRepository pendingItemRepository;
    private final ListRepository listRepository;
    private final TaskRepository taskRepository;
    private final ListPermissionService permissionService;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Defers {@code title} for {@code userId}, capturing the source list ({@code sourceListId}) and a
     * snapshot of its tags (for tag matching in TK-258) plus the optional {@code sourceTaskId}. A
     * {@code null} {@code sourceListId} defers with no provenance and no tags.
     */
    @Transactional
    public PendingItem defer(final UUID userId, final String title, final @Nullable UUID sourceListId,
            final @Nullable UUID sourceTaskId) {
        final List<String> tags = sourceListId == null ? List.of()
                : listRepository.findById(sourceListId).map(TaskList::getTags).orElse(List.of());
        final PendingItem saved =
                pendingItemRepository.save(PendingItem.defer(userId, title, sourceListId, tags, sourceTaskId));
        log.info("Deferred '{}' for user {} (pending {})", title, userId, saved.getId());
        return saved;
    }

    /**
     * A user's pending items whose captured tags overlap any of {@code tags}, newest first (TK-258).
     * Returns empty for an empty tag set without touching the database.
     */
    @Transactional(readOnly = true)
    public List<PendingItem> findByTags(final UUID userId, final List<String> tags) {
        if (tags.isEmpty()) {
            return List.of();
        }
        return pendingItemRepository.findByUserIdAndTagsOverlapping(userId, tags.toArray(String[]::new));
    }

    /** A user's pending items, newest first — the pending screen (TK-257). */
    @Transactional(readOnly = true)
    public List<PendingItem> findAll(final UUID userId) {
        return pendingItemRepository.findByUserIdOrderByDeferredAtDesc(userId);
    }

    /**
     * Restores a pending item back into active use: creates a title-only {@link Task} in
     * {@code targetListId} and removes the item from the bucket (TK-258). Throws if the pending item
     * or the target list no longer exists. Use {@link #delete} to discard without restoring.
     */
    @Transactional
    public Task restore(final UUID pendingItemId, final UUID targetListId) {
        final PendingItem item = pendingItemRepository.findById(pendingItemId)
                .orElseThrow(() -> new IllegalArgumentException("Pending item not found: " + pendingItemId));
        final TaskList target = listRepository.findById(targetListId)
                .orElseThrow(() -> new IllegalArgumentException("List not found: " + targetListId));
        final Task task = taskRepository.save(Task.create(target, item.getTitle()));
        pendingItemRepository.delete(item);
        log.info("Restored pending item {} into list {} as task {}", pendingItemId, targetListId, task.getId());
        return task;
    }

    /** One of {@code userId}'s pending items; empty if it no longer exists or belongs to someone else. */
    @Transactional(readOnly = true)
    public Optional<PendingItem> findOwned(final UUID userId, final UUID pendingItemId) {
        return pendingItemRepository.findById(pendingItemId).filter(item -> item.getUserId().equals(userId));
    }

    /**
     * Restores one of {@code actorId}'s pending items into {@code targetListId} on their behalf (TK-257):
     * like {@link #restore(UUID, UUID)}, but the item must belong to the actor, the target must be an
     * ACTIVE non-deleted list, and the actor must be allowed to add items to it. Because the target may be
     * a shared list, it announces the change like any other add — task-created, a live-message refresh and an
     * attributable "added 1 item" activity. Throws {@link IllegalArgumentException} for a missing/foreign item or
     * missing list, {@link IllegalStateException} for a closed list and
     * {@link ListPermissionDeniedException} when the actor may not add to it.
     */
    @Transactional
    public Task restore(final UUID actorId, final UUID pendingItemId, final UUID targetListId) {
        final PendingItem item = findOwned(actorId, pendingItemId)
                .orElseThrow(() -> new IllegalArgumentException("Pending item not found: " + pendingItemId));
        final TaskList target = listRepository.findById(targetListId)
                .filter(list -> list.getArchivedAt() == null)
                .orElseThrow(() -> new IllegalArgumentException("List not found: " + targetListId));
        if (target.getStatus() != ListStatus.ACTIVE) {
            throw new IllegalStateException("Cannot restore into list %s with status %s"
                    .formatted(targetListId, target.getStatus()));
        }
        permissionService.requireCanAddItems(actorId, targetListId);
        final Task task = taskRepository.save(Task.create(target, item.getTitle()));
        pendingItemRepository.delete(item);
        eventPublisher.publishEvent(new TaskCreatedEvent(task, target.getType()));
        eventPublisher.publishEvent(new ListChangedEvent(targetListId));
        eventPublisher.publishEvent(new ListActivityEvent(targetListId, actorId, ListActivityEvent.Kind.ADDED, 1));
        log.info("User {} restored pending item {} into list {} as task {}",
                actorId, pendingItemId, targetListId, task.getId());
        return task;
    }

    /**
     * Discards one of {@code actorId}'s pending items (TK-257). Returns {@code false} — touching nothing —
     * when the item is already gone or belongs to someone else, so a replayed button is harmless.
     */
    @Transactional
    public boolean drop(final UUID actorId, final UUID pendingItemId) {
        final Optional<PendingItem> item = findOwned(actorId, pendingItemId);
        item.ifPresent(pendingItemRepository::delete);
        item.ifPresent(dropped -> log.info("User {} dropped pending item {}", actorId, pendingItemId));
        return item.isPresent();
    }

    /** Discards a pending item without restoring it — the "drop selected" path of TK-258. */
    @Transactional
    public void delete(final UUID pendingItemId) {
        pendingItemRepository.deleteById(pendingItemId);
    }
}
