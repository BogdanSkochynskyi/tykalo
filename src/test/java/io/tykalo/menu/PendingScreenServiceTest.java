package io.tykalo.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.tykalo.list.ListPermissionService;
import io.tykalo.list.ListService;
import io.tykalo.list.ListStatus;
import io.tykalo.list.ListType;
import io.tykalo.list.PendingItem;
import io.tykalo.list.PendingItemService;
import io.tykalo.list.TaskList;
import io.tykalo.telegram.CompactUuid;
import io.tykalo.telegram.TelegramMessageGateway;
import io.tykalo.telegram.conversation.ConversationState;
import io.tykalo.telegram.conversation.ConversationStateService;
import io.tykalo.user.User;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

@ExtendWith(MockitoExtension.class)
class PendingScreenServiceTest {

    private static final long CHAT_ID = 100L;
    private static final int MESSAGE_ID = 7;

    @Mock
    private PendingItemService pendingItemService;

    @Mock
    private ListService listService;

    @Mock
    private ListPermissionService permissionService;

    @Mock
    private ConversationStateService conversationState;

    @Mock
    private TelegramMessageGateway gateway;

    @InjectMocks
    private PendingScreenService service;

    private User user;
    private UUID userId;

    @BeforeEach
    void setUp() {
        user = User.create(CHAT_ID, "tester", ZoneId.of("Europe/Kyiv"), "en");
        userId = UUID.randomUUID();
        user.setId(userId);
    }

    private PendingItem item(final String title, final @Nullable UUID sourceListId) {
        final PendingItem item = PendingItem.defer(userId, title, sourceListId, List.of(), null);
        item.setId(UUID.randomUUID());
        return item;
    }

    private TaskList list(final String name, final ListType type) {
        final TaskList list = TaskList.of(user, name, type);
        list.setId(UUID.randomUUID());
        return list;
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
    void navigate_showsEmptyState_withOnlyBackToMenu_whenNothingIsPending() {
        // Arrange
        when(pendingItemService.findAll(userId)).thenReturn(List.of());

        // Act
        service.navigate(user, MESSAGE_ID, 0);

        // Assert
        verify(conversationState).setState(userId, new ConversationState.PendingItems(0));
        assertThat(renderedText()).contains("Nothing saved for later");
        assertThat(renderedCallbacks()).containsExactly(PendingScreenService.MENU);
    }

    @Test
    void navigate_groupsItemsBySourceList_inOrderOfTheirNewestItem() {
        // Arrange — newest first, two sources interleaved plus one with no source
        final UUID groceries = UUID.randomUUID();
        final UUID work = UUID.randomUUID();
        final PendingItem milk = item("Milk", groceries);
        final PendingItem report = item("Report", work);
        final PendingItem bread = item("Bread", groceries);
        final PendingItem idea = item("Idea", null);
        when(pendingItemService.findAll(userId)).thenReturn(List.of(milk, report, bread, idea));
        when(listService.namesByIds(anyCollection())).thenReturn(Map.of(groceries, "Groceries", work, "Work"));

        // Act
        service.navigate(user, MESSAGE_ID, 0);

        // Assert — Groceries group (Milk, Bread) first, then Work, then the source-less item
        final String text = renderedText();
        assertThat(text).containsSubsequence("Groceries", "Milk", "Bread", "Work", "Report", "No list", "Idea");
        assertThat(renderedCallbacks()).containsExactly(
                PendingScreenService.RESTORE_PREFIX + milk.getId(), PendingScreenService.DROP_PREFIX + milk.getId(),
                PendingScreenService.RESTORE_PREFIX + bread.getId(), PendingScreenService.DROP_PREFIX + bread.getId(),
                PendingScreenService.RESTORE_PREFIX + report.getId(), PendingScreenService.DROP_PREFIX + report.getId(),
                PendingScreenService.RESTORE_PREFIX + idea.getId(), PendingScreenService.DROP_PREFIX + idea.getId(),
                PendingScreenService.MENU);
    }

    @Test
    void navigate_paginatesAfterTwentyItems() {
        // Arrange
        final List<PendingItem> items = IntStream.rangeClosed(1, 21).mapToObj(i -> item("Item " + i, null)).toList();
        when(pendingItemService.findAll(userId)).thenReturn(items);

        // Act
        service.navigate(user, MESSAGE_ID, 1);

        // Assert — the second page holds only the 21st item, with a Prev button and no Next
        verify(conversationState).setState(userId, new ConversationState.PendingItems(1));
        assertThat(renderedText()).contains("Item 21").doesNotContain("Item 20").contains("Page 2/2");
        assertThat(renderedCallbacks()).containsExactly(
                PendingScreenService.RESTORE_PREFIX + items.get(20).getId(),
                PendingScreenService.DROP_PREFIX + items.get(20).getId(),
                PendingScreenService.PAGE_PREFIX + 0,
                PendingScreenService.MENU);
    }

    @Test
    void navigate_firstOfTwoPages_showsTwentyItemsAndNext() {
        // Arrange
        final List<PendingItem> items = IntStream.rangeClosed(1, 21).mapToObj(i -> item("Item " + i, null)).toList();
        when(pendingItemService.findAll(userId)).thenReturn(items);

        // Act
        service.navigate(user, MESSAGE_ID, 0);

        // Assert — 20 items × (restore + drop) + Next + Back to menu
        final List<String> callbacks = renderedCallbacks();
        assertThat(callbacks).hasSize(42).endsWith(PendingScreenService.PAGE_PREFIX + 1, PendingScreenService.MENU);
    }

    @Test
    void navigate_clampsAPageThatNoLongerExists() {
        // Arrange
        when(pendingItemService.findAll(userId)).thenReturn(List.of(item("Only", null)));

        // Act
        service.navigate(user, MESSAGE_ID, 5);

        // Assert
        verify(conversationState).setState(userId, new ConversationState.PendingItems(0));
        assertThat(renderedText()).contains("Only");
    }

    @Test
    void showRestorePicker_offersActiveWritableLists_withTheOriginalListFirst() {
        // Arrange
        final TaskList inbox = list("Inbox", ListType.INBOX);
        final TaskList groceries = list("Groceries", ListType.CHECKLIST);
        final TaskList closed = list("Old", ListType.CHECKLIST);
        closed.setStatus(ListStatus.COMPLETED);
        final TaskList readOnly = list("Shared", ListType.CHECKLIST);
        final PendingItem milk = item("Milk", groceries.getId());
        when(conversationState.getState(userId)).thenReturn(new ConversationState.PendingItems(2));
        when(pendingItemService.findOwned(userId, milk.getId())).thenReturn(Optional.of(milk));
        when(listService.findAllAccessibleLists(userId)).thenReturn(List.of(inbox, groceries, closed, readOnly));
        when(permissionService.canAddItems(userId, inbox.getId())).thenReturn(true);
        when(permissionService.canAddItems(userId, groceries.getId())).thenReturn(true);
        when(permissionService.canAddItems(userId, readOnly.getId())).thenReturn(false);

        // Act
        service.showRestorePicker(user, MESSAGE_ID, milk.getId());

        // Assert — state remembers the page to return to; closed and read-only lists are not offered
        verify(conversationState).setState(userId, new ConversationState.RestoringItem(milk.getId(), 2));
        final String itemPart = CompactUuid.encode(milk.getId());
        assertThat(renderedCallbacks()).containsExactly(
                PendingScreenService.RESTORE_TO_PREFIX + itemPart + ":" + CompactUuid.encode(groceries.getId()),
                PendingScreenService.RESTORE_TO_PREFIX + itemPart + ":" + CompactUuid.encode(inbox.getId()),
                PendingScreenService.BACK);
    }

    @Test
    void showRestorePicker_reRendersTheScreen_whenTheItemIsNoLongerPending() {
        // Arrange
        final UUID stale = UUID.randomUUID();
        when(conversationState.getState(userId)).thenReturn(new ConversationState.PendingItems(0));
        when(pendingItemService.findOwned(userId, stale)).thenReturn(Optional.empty());
        when(pendingItemService.findAll(userId)).thenReturn(List.of());

        // Act
        final String toast = service.showRestorePicker(user, MESSAGE_ID, stale);

        // Assert
        assertThat(toast).contains("no longer pending");
        assertThat(renderedText()).contains("Nothing saved for later");
    }

    @Test
    void restore_movesTheItemIntoTheList_andReturnsToTheRememberedPage() {
        // Arrange
        final TaskList groceries = list("Groceries", ListType.CHECKLIST);
        final PendingItem milk = item("Milk", null);
        final PendingItem other = item("Other", null);
        when(conversationState.getState(userId)).thenReturn(new ConversationState.RestoringItem(milk.getId(), 0));
        when(pendingItemService.findOwned(userId, milk.getId())).thenReturn(Optional.of(milk));
        when(listService.getActiveById(groceries.getId())).thenReturn(Optional.of(groceries));
        when(permissionService.canAddItems(userId, groceries.getId())).thenReturn(true);
        when(pendingItemService.findAll(userId)).thenReturn(List.of(other));

        // Act
        final String toast = service.restore(user, MESSAGE_ID, milk.getId(), groceries.getId());

        // Assert
        assertThat(toast).contains("Restored").contains("Groceries");
        verify(pendingItemService).restore(userId, milk.getId(), groceries.getId());
        verify(conversationState).setState(userId, new ConversationState.PendingItems(0));
        assertThat(renderedText()).contains("Other");
    }

    @Test
    void restore_doesNothing_andReturnsToThePicker_whenTheTargetListWasClosed() {
        // Arrange
        final TaskList groceries = list("Groceries", ListType.CHECKLIST);
        groceries.setStatus(ListStatus.COMPLETED);
        final PendingItem milk = item("Milk", null);
        when(conversationState.getState(userId)).thenReturn(new ConversationState.RestoringItem(milk.getId(), 0));
        when(pendingItemService.findOwned(userId, milk.getId())).thenReturn(Optional.of(milk));
        when(listService.getActiveById(groceries.getId())).thenReturn(Optional.of(groceries));
        when(listService.findAllAccessibleLists(userId)).thenReturn(List.of(groceries));

        // Act
        final String toast = service.restore(user, MESSAGE_ID, milk.getId(), groceries.getId());

        // Assert
        assertThat(toast).contains("no longer available");
        verify(pendingItemService, never()).restore(any(UUID.class), any(UUID.class), any(UUID.class));
        assertThat(renderedText()).contains("No active list");
    }

    @Test
    void restore_doesNothing_whenTheItemIsNoLongerPending() {
        // Arrange
        final UUID stale = UUID.randomUUID();
        when(conversationState.getState(userId)).thenReturn(new ConversationState.RestoringItem(stale, 0));
        when(pendingItemService.findOwned(userId, stale)).thenReturn(Optional.empty());
        when(pendingItemService.findAll(userId)).thenReturn(List.of());

        // Act
        final String toast = service.restore(user, MESSAGE_ID, stale, UUID.randomUUID());

        // Assert
        assertThat(toast).contains("no longer pending");
        verify(pendingItemService, never()).restore(any(UUID.class), any(UUID.class), any(UUID.class));
    }

    @Test
    void showDropConfirm_asksBeforeDropping() {
        // Arrange
        final PendingItem milk = item("Milk", null);
        when(conversationState.getState(userId)).thenReturn(new ConversationState.PendingItems(0));
        when(pendingItemService.findOwned(userId, milk.getId())).thenReturn(Optional.of(milk));

        // Act
        service.showDropConfirm(user, MESSAGE_ID, milk.getId());

        // Assert
        assertThat(renderedText()).contains("Drop").contains("Milk");
        assertThat(renderedCallbacks())
                .containsExactly(PendingScreenService.DROP_CONFIRM_PREFIX + milk.getId(), PendingScreenService.BACK);
        verify(pendingItemService, never()).drop(any(UUID.class), any(UUID.class));
    }

    @Test
    void drop_removesTheItem_andReRendersTheScreen() {
        // Arrange
        final UUID itemId = UUID.randomUUID();
        when(conversationState.getState(userId)).thenReturn(new ConversationState.PendingItems(0));
        when(pendingItemService.drop(userId, itemId)).thenReturn(true);
        when(pendingItemService.findAll(userId)).thenReturn(List.of());

        // Act
        final String toast = service.drop(user, MESSAGE_ID, itemId);

        // Assert
        assertThat(toast).contains("Dropped");
        assertThat(renderedText()).contains("Nothing saved for later");
    }

    @Test
    void drop_reportsAStaleItem() {
        // Arrange
        final UUID itemId = UUID.randomUUID();
        when(conversationState.getState(userId)).thenReturn(new ConversationState.PendingItems(0));
        when(pendingItemService.drop(userId, itemId)).thenReturn(false);
        when(pendingItemService.findAll(userId)).thenReturn(List.of());

        // Act + Assert
        assertThat(service.drop(user, MESSAGE_ID, itemId)).contains("no longer pending");
        verify(gateway).editMarkdown(anyLong(), anyInt(), anyString(), any(InlineKeyboardMarkup.class));
    }
}
