package io.tykalo.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.tykalo.list.ListLifecycleService;
import io.tykalo.list.ListPermissionService;
import io.tykalo.list.ListService;
import io.tykalo.list.ListStatus;
import io.tykalo.list.ListType;
import io.tykalo.list.TaskList;
import io.tykalo.list.TaskService;
import io.tykalo.telegram.TelegramMessageGateway;
import io.tykalo.telegram.conversation.ConversationState;
import io.tykalo.telegram.conversation.ConversationStateService;
import io.tykalo.user.User;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

@ExtendWith(MockitoExtension.class)
class ArchiveScreenServiceTest {

    private static final long CHAT_ID = 100L;
    private static final int MESSAGE_ID = 7;
    private static final ZoneId KYIV = ZoneId.of("Europe/Kyiv");
    /** 2026-12-17 12:00 in Kyiv (UTC+2). */
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Mock
    private ListLifecycleService lifecycleService;

    @Mock
    private ListService listService;

    @Mock
    private TaskService taskService;

    @Mock
    private ListPermissionService permissionService;

    @Mock
    private ListViewService listViewService;

    @Mock
    private ConversationStateService conversationState;

    @Mock
    private TelegramMessageGateway gateway;

    private ArchiveScreenService service;
    private User user;
    private UUID userId;

    @BeforeEach
    void setUp() {
        service = new ArchiveScreenService(lifecycleService, listService, taskService, permissionService,
                listViewService, conversationState, gateway, Clock.fixed(NOW, ZoneOffset.UTC));
        user = User.create(CHAT_ID, "tester", KYIV, "en");
        userId = UUID.randomUUID();
        user.setId(userId);
        lenient().when(conversationState.getState(userId)).thenReturn(new ConversationState.Idle());
        lenient().when(taskService.counts(any())).thenReturn(new TaskService.Counts(0, 0));
    }

    private TaskList closed(final String name, final ListStatus status, final @Nullable Instant closedAt) {
        final TaskList list = TaskList.of(user, name, ListType.CHECKLIST);
        list.setId(UUID.randomUUID());
        list.setStatus(status);
        list.setClosedAt(closedAt);
        if (status == ListStatus.ARCHIVED) {
            list.setArchivedAt(NOW.minus(Duration.ofHours(1)));
        }
        return list;
    }

    private void givenClosedLists(final List<TaskList> lists) {
        when(lifecycleService.findClosed(eq(userId), any())).thenReturn(lists);
    }

    private void givenOpenable(final TaskList list) {
        when(listService.getById(list.getId())).thenReturn(Optional.of(list));
        when(permissionService.canView(userId, list.getId())).thenReturn(true);
    }

    private String renderedText() {
        final ArgumentCaptor<String> text = ArgumentCaptor.captor();
        verify(gateway).editMarkdown(eq(CHAT_ID), eq(MESSAGE_ID), text.capture(), any(InlineKeyboardMarkup.class));
        return text.getValue();
    }

    private List<String> renderedCallbacks() {
        final ArgumentCaptor<InlineKeyboardMarkup> keyboard = ArgumentCaptor.captor();
        verify(gateway).editMarkdown(eq(CHAT_ID), eq(MESSAGE_ID), anyString(), keyboard.capture());
        return keyboard.getValue().getKeyboard().stream()
                .flatMap(Collection::stream)
                .map(InlineKeyboardButton::getCallbackData)
                .toList();
    }

    @Test
    void open_showsAllClosedTab_withStatsAndRetrospectiveRows() {
        // Arrange
        final TaskList groceries = closed("Groceries", ListStatus.COMPLETED, NOW.minus(Duration.ofDays(3)));
        final TaskList trip = closed("Trip", ListStatus.ARCHIVED, Instant.parse("2026-11-10T10:00:00Z"));
        givenClosedLists(List.of(groceries, trip));
        when(taskService.counts(groceries.getId())).thenReturn(new TaskService.Counts(7, 5));

        // Act
        service.open(user, MESSAGE_ID);

        // Assert
        verify(conversationState).setState(userId, new ConversationState.Archive(ArchiveTab.ALL, 0));
        assertThat(renderedText())
                .contains("This month: 1 completed, 1 archived")
                .contains("Groceries")
                .contains("Closed 3 days ago · 5/7 items done")
                .contains("Trip 📦")
                .contains("Closed 37 days ago");
    }

    @Test
    void navigate_completedTab_showsOnlyCompletedLists_inRepositoryOrder() {
        // Arrange
        final TaskList newer = closed("Newer", ListStatus.COMPLETED, NOW.minus(Duration.ofDays(1)));
        final TaskList archived = closed("Old trip", ListStatus.ARCHIVED, NOW.minus(Duration.ofDays(2)));
        final TaskList older = closed("Older", ListStatus.COMPLETED, NOW.minus(Duration.ofDays(5)));
        givenClosedLists(List.of(newer, archived, older));

        // Act
        service.navigate(user, MESSAGE_ID, ArchiveTab.COMPLETED, 0);

        // Assert
        assertThat(renderedCallbacks())
                .filteredOn(data -> data.startsWith(ArchiveScreenService.OPEN_PREFIX))
                .containsExactly(ArchiveScreenService.OPEN_PREFIX + newer.getId(),
                        ArchiveScreenService.OPEN_PREFIX + older.getId());
    }

    @Test
    void navigate_archivedTab_showsOnlyArchivedLists() {
        // Arrange
        final TaskList completed = closed("Done", ListStatus.COMPLETED, NOW);
        final TaskList archived = closed("Stored", ListStatus.ARCHIVED, NOW);
        givenClosedLists(List.of(completed, archived));

        // Act
        service.navigate(user, MESSAGE_ID, ArchiveTab.ARCHIVED, 0);

        // Assert
        assertThat(renderedCallbacks())
                .filteredOn(data -> data.startsWith(ArchiveScreenService.OPEN_PREFIX))
                .containsExactly(ArchiveScreenService.OPEN_PREFIX + archived.getId());
    }

    @Test
    void navigate_showsEmptyState_withTabsAndBackToMenu() {
        // Arrange
        givenClosedLists(List.of());

        // Act
        service.navigate(user, MESSAGE_ID, ArchiveTab.ARCHIVED, 0);

        // Assert
        assertThat(renderedText()).contains("No closed lists here yet");
        assertThat(renderedCallbacks()).containsExactly(
                ArchiveScreenService.TAB_PREFIX + "C:0", ArchiveScreenService.TAB_PREFIX + "A:0",
                ArchiveScreenService.TAB_PREFIX + "L:0", ArchiveScreenService.MENU);
    }

    @Test
    void navigate_pagesAtTen_andClampsAPageBeyondTheLast() {
        // Arrange
        final List<TaskList> lists = new ArrayList<>(IntStream.range(0, 11)
                .mapToObj(i -> closed("List " + i, ListStatus.COMPLETED, NOW))
                .toList());
        givenClosedLists(lists);

        // Act
        service.navigate(user, MESSAGE_ID, ArchiveTab.COMPLETED, 5);

        // Assert
        verify(conversationState).setState(userId, new ConversationState.Archive(ArchiveTab.COMPLETED, 1));
        assertThat(renderedCallbacks())
                .contains(ArchiveScreenService.TAB_PREFIX + "C:0")
                .filteredOn(data -> data.startsWith(ArchiveScreenService.OPEN_PREFIX))
                .containsExactly(ArchiveScreenService.OPEN_PREFIX + lists.get(10).getId());
    }

    @Test
    void closedAgo_countsCalendarDaysInTheUsersZone() {
        // 23:30 UTC on the 16th is already 01:30 on the 17th in Kyiv.
        final TaskList justAfterMidnight = closed("A", ListStatus.COMPLETED, Instant.parse("2026-12-16T23:30:00Z"));
        final TaskList yesterday = closed("B", ListStatus.COMPLETED, Instant.parse("2026-12-16T12:00:00Z"));

        assertThat(service.closedAgo(justAfterMidnight, KYIV)).isEqualTo("Closed today");
        assertThat(service.closedAgo(justAfterMidnight, ZoneOffset.UTC)).isEqualTo("Closed yesterday");
        assertThat(service.closedAgo(yesterday, KYIV)).isEqualTo("Closed yesterday");
    }

    @Test
    void closedAgo_fallsBackToArchivedAt_andToNoDate() {
        final TaskList noClosedAt = closed("A", ListStatus.ARCHIVED, null);
        final TaskList noDates = closed("B", ListStatus.COMPLETED, null);

        assertThat(service.closedAgo(noClosedAt, KYIV)).isEqualTo("Closed today");
        assertThat(service.closedAgo(noDates, KYIV)).isEqualTo("Closed");
    }

    @Test
    void statsLine_usesTheCalendarMonthInTheUsersZone() {
        // Month start in Kyiv is 2026-11-30T22:00Z.
        final TaskList inMonth = closed("In", ListStatus.COMPLETED, Instant.parse("2026-11-30T23:00:00Z"));
        final TaskList beforeMonth = closed("Out", ListStatus.COMPLETED, Instant.parse("2026-11-30T21:00:00Z"));
        final TaskList archivedThisMonth = closed("Arch", ListStatus.ARCHIVED, Instant.parse("2026-11-01T00:00:00Z"));

        assertThat(service.statsLine(List.of(inMonth, beforeMonth, archivedThisMonth), KYIV))
                .isEqualTo("📊 This month: 1 completed, 1 archived");
    }

    @Test
    void openList_completedForEditor_offersReopenAndArchive_butNotDelete() {
        // Arrange
        final TaskList list = closed("Groceries", ListStatus.COMPLETED, NOW);
        givenOpenable(list);
        when(permissionService.canEditList(userId, list.getId())).thenReturn(true);

        // Act
        service.openList(user, MESSAGE_ID, list.getId());

        // Assert
        verify(conversationState).setState(userId,
                new ConversationState.ArchivedListView(list.getId(), ArchiveTab.ALL, 0));
        assertThat(renderedText()).contains("✅ Completed");
        assertThat(renderedCallbacks()).containsExactly(ArchiveScreenService.REOPEN_PREFIX + list.getId(),
                ArchiveScreenService.ARCHIVE_PREFIX + list.getId(), ArchiveScreenService.BACK);
    }

    @Test
    void openList_archivedForOwner_offersRestoreAndDelete() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);
        when(permissionService.canRestoreList(userId, list.getId())).thenReturn(true);
        when(permissionService.canDeleteList(userId, list.getId())).thenReturn(true);

        // Act
        service.openList(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(renderedText()).contains("📦 Archived");
        assertThat(renderedCallbacks()).containsExactly(ArchiveScreenService.RESTORE_PREFIX + list.getId(),
                ArchiveScreenService.DELETE_PREFIX + list.getId(), ArchiveScreenService.BACK);
    }

    @Test
    void openList_forMember_isReadOnly() {
        // Arrange
        final TaskList list = closed("Shared", ListStatus.COMPLETED, NOW);
        givenOpenable(list);

        // Act
        service.openList(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(renderedCallbacks()).containsExactly(ArchiveScreenService.BACK);
    }

    @Test
    void openList_returnsToTheArchiveTabTheUserCameFrom() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);
        when(conversationState.getState(userId)).thenReturn(new ConversationState.Archive(ArchiveTab.ARCHIVED, 2));

        // Act
        service.openList(user, MESSAGE_ID, list.getId());

        // Assert
        verify(conversationState).setState(userId,
                new ConversationState.ArchivedListView(list.getId(), ArchiveTab.ARCHIVED, 2));
    }

    @Test
    void openList_ofADeletedList_rerendersTheArchive() {
        // Arrange
        final TaskList list = closed("Gone", ListStatus.ARCHIVED, NOW);
        list.setDeletedAt(NOW);
        when(listService.getById(list.getId())).thenReturn(Optional.of(list));
        givenClosedLists(List.of());

        // Act
        final String toast = service.openList(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("That list is no longer in the archive.");
        verify(conversationState).setState(userId, new ConversationState.Archive(ArchiveTab.ALL, 0));
    }

    @Test
    void openList_ofAListTheUserCannotView_rerendersTheArchive() {
        // Arrange
        final TaskList list = closed("Someone else's", ListStatus.COMPLETED, NOW);
        when(listService.getById(list.getId())).thenReturn(Optional.of(list));
        givenClosedLists(List.of());

        // Act
        final String toast = service.openList(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("That list is no longer in the archive.");
        verify(conversationState).setState(userId, new ConversationState.Archive(ArchiveTab.ALL, 0));
    }

    @Test
    void reopen_reopensACompletedList_andShowsTheActiveListView() {
        // Arrange
        final TaskList list = closed("Groceries", ListStatus.COMPLETED, NOW);
        givenOpenable(list);
        when(permissionService.canEditList(userId, list.getId())).thenReturn(true);

        // Act
        final String toast = service.reopen(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("🔄 List reopened");
        verify(lifecycleService).reopen(userId, list.getId());
        verify(listViewService).show(user, MESSAGE_ID, list.getId(), 0);
    }

    @Test
    void reopen_isDeniedForAMember() {
        // Arrange
        final TaskList list = closed("Groceries", ListStatus.COMPLETED, NOW);
        givenOpenable(list);

        // Act
        final String toast = service.reopen(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).contains("Only owners and editors");
        verify(lifecycleService, never()).reopen(any(), any());
    }

    @Test
    void reopen_ofAListArchivedMeanwhile_showsItsCurrentState() {
        // Arrange
        final TaskList list = closed("Groceries", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);

        // Act
        final String toast = service.reopen(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("This list has changed meanwhile.");
        assertThat(renderedText()).contains("📦 Archived");
        verify(lifecycleService, never()).reopen(any(), any());
    }

    @Test
    void moveToArchive_archivesACompletedList_andRerendersIt() {
        // Arrange
        final TaskList list = closed("Groceries", ListStatus.COMPLETED, NOW);
        givenOpenable(list);
        when(permissionService.canEditList(userId, list.getId())).thenReturn(true);
        when(lifecycleService.markArchived(userId, list.getId())).thenAnswer(invocation -> {
            list.setStatus(ListStatus.ARCHIVED);
            return list;
        });

        // Act
        final String toast = service.moveToArchive(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("📦 Moved to archive");
        assertThat(renderedText()).contains("📦 Archived");
    }

    @Test
    void showRestoreConfirm_asksTheOwnerToConfirm() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);
        when(permissionService.canRestoreList(userId, list.getId())).thenReturn(true);

        // Act
        service.showRestoreConfirm(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(renderedCallbacks()).containsExactly(ArchiveScreenService.RESTORE_CONFIRM_PREFIX + list.getId(),
                ArchiveScreenService.OPEN_PREFIX + list.getId());
        verify(lifecycleService, never()).restore(any(), any());
    }

    @Test
    void restore_restoresAnArchivedList_andShowsTheActiveListView() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);
        when(permissionService.canRestoreList(userId, list.getId())).thenReturn(true);

        // Act
        final String toast = service.restore(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("🔼 List restored");
        verify(lifecycleService).restore(userId, list.getId());
        verify(listViewService).show(user, MESSAGE_ID, list.getId(), 0);
    }

    @Test
    void restore_isDeniedForAnEditor() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);

        // Act
        final String toast = service.restore(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("Only the owner can restore a list.");
        verify(lifecycleService, never()).restore(any(), any());
    }

    @Test
    void delete_takesTwoConfirmations_beforeDeleting() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);
        when(permissionService.canDeleteList(userId, list.getId())).thenReturn(true);

        // Act
        service.showDeleteConfirm(user, MESSAGE_ID, list.getId());
        service.showDeleteFinalConfirm(user, MESSAGE_ID, list.getId());

        // Assert
        final ArgumentCaptor<InlineKeyboardMarkup> keyboards = ArgumentCaptor.captor();
        verify(gateway, times(2))
                .editMarkdown(eq(CHAT_ID), eq(MESSAGE_ID), anyString(), keyboards.capture());
        assertThat(keyboards.getAllValues().get(0).getKeyboard().getFirst().getFirst().getCallbackData())
                .isEqualTo(ArchiveScreenService.DELETE_CONFIRM_PREFIX + list.getId());
        assertThat(keyboards.getAllValues().get(1).getKeyboard().getFirst().getFirst().getCallbackData())
                .isEqualTo(ArchiveScreenService.DELETE_FINAL_PREFIX + list.getId());
        verify(listService, never()).deleteList(any(), any());
    }

    @Test
    void delete_deletesTheList_andReturnsToTheArchive() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.ARCHIVED, NOW);
        givenOpenable(list);
        when(permissionService.canDeleteList(userId, list.getId())).thenReturn(true);
        when(conversationState.getState(userId))
                .thenReturn(new ConversationState.ArchivedListView(list.getId(), ArchiveTab.ARCHIVED, 0));
        givenClosedLists(List.of());

        // Act
        final String toast = service.delete(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("🗑️ List deleted");
        verify(listService).deleteList(userId, list.getId());
        verify(conversationState).setState(userId, new ConversationState.Archive(ArchiveTab.ARCHIVED, 0));
    }

    @Test
    void delete_isDeniedForANonOwner() {
        // Arrange
        final TaskList list = closed("Trip", ListStatus.COMPLETED, NOW);
        givenOpenable(list);

        // Act
        final String toast = service.delete(user, MESSAGE_ID, list.getId());

        // Assert
        assertThat(toast).isEqualTo("Only the owner can delete a list.");
        verify(listService, never()).deleteList(any(), any());
        verify(gateway, never()).editMarkdown(anyLong(), anyInt(), anyString(), any());
    }
}
