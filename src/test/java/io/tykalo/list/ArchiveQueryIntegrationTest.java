package io.tykalo.list;

import static org.assertj.core.api.Assertions.assertThat;

import io.tykalo.AbstractIntegrationTest;
import io.tykalo.user.User;
import io.tykalo.user.UserRepository;
import java.time.Instant;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Exercises the archive query {@link ListRepository#findClosedAccessible} (TK-260) against the real
 * Flyway-migrated schema (V22 {@code deleted_at}): closed lists only, owned or shared through an ACTIVE
 * membership, deleted lists excluded, most recently closed first. Uses the 1_040_00x tg_chat_id range (the
 * singleton Postgres is shared and never reset between integration-test classes).
 */
class ArchiveQueryIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private ListRepository listRepository;

    @Autowired
    private ListMemberRepository listMemberRepository;

    @Autowired
    private UserRepository userRepository;

    private User savedUser(final long tgChatId, final String username) {
        return userRepository.save(User.create(tgChatId, username, ZoneId.of("Europe/Kyiv"), "uk"));
    }

    private TaskList savedList(final User owner, final String name, final ListStatus status,
            final @Nullable Instant closedAt) {
        final TaskList list = TaskList.checklist(owner, name);
        list.setStatus(status);
        list.setClosedAt(closedAt);
        if (status == ListStatus.ARCHIVED) {
            list.setArchivedAt(closedAt);
        }
        return listRepository.save(list);
    }

    @Test
    void findClosedAccessible_returnsOwnedAndSharedClosedLists_newestFirst_excludingDeleted() {
        // Arrange
        final User me = savedUser(1_040_001L, "archivist");
        final User friend = savedUser(1_040_002L, "friend");
        final User stranger = savedUser(1_040_003L, "stranger");
        final TaskList oldCompleted = savedList(me, "Old", ListStatus.COMPLETED, Instant.parse("2026-01-01T00:00:00Z"));
        final TaskList newArchived = savedList(me, "New", ListStatus.ARCHIVED, Instant.parse("2026-03-01T00:00:00Z"));
        savedList(me, "Active", ListStatus.ACTIVE, null);
        final TaskList deleted = savedList(me, "Deleted", ListStatus.ARCHIVED, Instant.parse("2026-04-01T00:00:00Z"));
        deleted.setDeletedAt(Instant.now());
        listRepository.save(deleted);
        final TaskList shared = savedList(friend, "Shared", ListStatus.COMPLETED,
                Instant.parse("2026-02-01T00:00:00Z"));
        listMemberRepository.save(ListMember.of(shared.getId(), me.getId(), ListMemberRole.EDITOR));
        savedList(stranger, "Not mine", ListStatus.COMPLETED, Instant.parse("2026-02-15T00:00:00Z"));

        // Act
        final var result = listRepository.findClosedAccessible(me.getId(),
                EnumSet.of(ListStatus.COMPLETED, ListStatus.ARCHIVED));

        // Assert
        assertThat(result).extracting(TaskList::getId)
                .containsExactly(newArchived.getId(), shared.getId(), oldCompleted.getId());
    }

    @Test
    void findClosedAccessible_filtersByStatus() {
        // Arrange
        final User me = savedUser(1_040_011L, "filter");
        final TaskList completed = savedList(me, "Done", ListStatus.COMPLETED, Instant.now());
        savedList(me, "Stored", ListStatus.ARCHIVED, Instant.now());

        // Act
        final var result = listRepository.findClosedAccessible(me.getId(), EnumSet.of(ListStatus.COMPLETED));

        // Assert
        assertThat(result).extracting(TaskList::getId).containsExactly(completed.getId());
    }

    @Test
    void findClosedAccessible_ignoresPendingInvites() {
        // Arrange
        final User me = savedUser(1_040_021L, "invitee");
        final User owner = savedUser(1_040_022L, "inviter");
        final TaskList list = savedList(owner, "Invited", ListStatus.COMPLETED, Instant.now());
        listMemberRepository.save(ListMember.pendingInvite(list.getId(), me.getId(), ListMemberRole.MEMBER,
                owner.getId()));

        // Act + Assert
        assertThat(listRepository.findClosedAccessible(me.getId(), EnumSet.of(ListStatus.COMPLETED))).isEmpty();
    }

    @Test
    void deletedAt_survivesARoundTrip() {
        // Arrange
        final User me = savedUser(1_040_031L, "roundtrip");
        final TaskList list = savedList(me, "Gone", ListStatus.COMPLETED, Instant.now());
        final UUID id = list.getId();
        list.setDeletedAt(Instant.parse("2026-05-05T05:05:05Z"));
        listRepository.save(list);

        // Act + Assert
        assertThat(listRepository.findById(id).orElseThrow().getDeletedAt())
                .isEqualTo(Instant.parse("2026-05-05T05:05:05Z"));
    }
}
