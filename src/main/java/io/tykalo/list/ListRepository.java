package io.tykalo.list;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ListRepository extends JpaRepository<TaskList, UUID> {

    List<TaskList> findByOwnerId(UUID ownerId);

    List<TaskList> findByOwnerIdAndArchivedAtIsNull(UUID ownerId);

    List<TaskList> findByOwnerIdAndTypeAndArchivedAtIsNull(UUID ownerId, ListType type);

    /**
     * Lists in the given lifecycle status for the owner, excluding soft-deleted rows (TK-252). The
     * extra {@code archivedAt IS NULL} guard matters for {@code ACTIVE}: {@link ListService#deleteList}
     * soft-deletes by stamping {@code archivedAt} without flipping {@code status}, so an ACTIVE-status
     * but soft-deleted list must not surface on the main screen.
     */
    List<TaskList> findByOwnerIdAndStatusAndArchivedAtIsNull(UUID ownerId, ListStatus status);

    /** Non-deleted lists for the owner in the given status whose {@code closedAt} falls in {@code [from, to]}. */
    List<TaskList> findByOwnerIdAndStatusAndDeletedAtIsNullAndClosedAtBetween(UUID ownerId, ListStatus status,
            Instant from, Instant to);

    /**
     * Non-deleted lists in one of {@code statuses} that the user can access — owned, or held through an
     * {@link ListMemberStatus#ACTIVE} membership — most recently closed first. Backs the archive screen (TK-260).
     */
    @Query("""
            SELECT l FROM TaskList l
            WHERE l.status IN :statuses
              AND l.deletedAt IS NULL
              AND (l.ownerId = :userId
                   OR l.id IN (SELECT m.listId FROM ListMember m
                               WHERE m.userId = :userId AND m.status = io.tykalo.list.ListMemberStatus.ACTIVE))
            ORDER BY l.closedAt DESC NULLS LAST, l.name ASC
            """)
    List<TaskList> findClosedAccessible(@Param("userId") UUID userId,
            @Param("statuses") Collection<ListStatus> statuses);

    /** All lists in the given status archived after {@code after} — for retrospective queries (TK-252 acceptance). */
    List<TaskList> findByStatusAndArchivedAtAfter(ListStatus status, Instant after);
}
