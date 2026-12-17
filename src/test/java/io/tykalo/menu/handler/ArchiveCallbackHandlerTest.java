package io.tykalo.menu.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.tykalo.menu.ArchiveScreenService;
import io.tykalo.menu.ArchiveTab;
import io.tykalo.menu.MenuService;
import io.tykalo.user.User;
import io.tykalo.user.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;

@ExtendWith(MockitoExtension.class)
class ArchiveCallbackHandlerTest {

    private static final long CHAT_ID = 100L;
    private static final int MESSAGE_ID = 7;

    @Mock
    private UserRepository userRepository;

    @Mock(answer = Answers.RETURNS_SMART_NULLS)
    private ArchiveScreenService archiveScreenService;

    @Mock
    private MenuService menuService;

    @InjectMocks
    private ArchiveCallbackHandler handler;

    private User user;
    private final UUID listId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        user = User.create(CHAT_ID, "tester", ZoneId.of("Europe/Kyiv"), "en");
    }

    @Test
    void tabButton_navigatesToThatTabAndPage() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        final Optional<String> toast = handler.handle(callbackOnMessage(ArchiveScreenService.TAB_PREFIX + "A:2"));

        assertThat(toast).contains("📦 Archived");
        verify(archiveScreenService).navigate(user, MESSAGE_ID, ArchiveTab.ARCHIVED, 2);
    }

    @Test
    void tabButton_withUnknownTabOrPage_reportsExpired() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        assertThat(handler.handle(callbackOnMessage(ArchiveScreenService.TAB_PREFIX + "X:0"))).contains(
                "This button has expired.");
        assertThat(handler.handle(callbackOnMessage(ArchiveScreenService.TAB_PREFIX + "C:x"))).contains(
                "This button has expired.");
        verifyNoInteractions(archiveScreenService);
    }

    @Test
    void openButton_opensTheClosedList() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));
        when(archiveScreenService.openList(user, MESSAGE_ID, listId)).thenReturn("🛒 Groceries");

        assertThat(handler.handle(callbackOnMessage(ArchiveScreenService.OPEN_PREFIX + listId)))
                .contains("🛒 Groceries");
    }

    @Test
    void listActions_routeToTheirServiceMethods() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        handler.handle(callbackOnMessage(ArchiveScreenService.REOPEN_PREFIX + listId));
        handler.handle(callbackOnMessage(ArchiveScreenService.ARCHIVE_PREFIX + listId));
        handler.handle(callbackOnMessage(ArchiveScreenService.RESTORE_PREFIX + listId));
        handler.handle(callbackOnMessage(ArchiveScreenService.RESTORE_CONFIRM_PREFIX + listId));
        handler.handle(callbackOnMessage(ArchiveScreenService.DELETE_PREFIX + listId));
        handler.handle(callbackOnMessage(ArchiveScreenService.DELETE_CONFIRM_PREFIX + listId));
        handler.handle(callbackOnMessage(ArchiveScreenService.DELETE_FINAL_PREFIX + listId));

        verify(archiveScreenService).reopen(user, MESSAGE_ID, listId);
        verify(archiveScreenService).moveToArchive(user, MESSAGE_ID, listId);
        verify(archiveScreenService).showRestoreConfirm(user, MESSAGE_ID, listId);
        verify(archiveScreenService).restore(user, MESSAGE_ID, listId);
        verify(archiveScreenService).showDeleteConfirm(user, MESSAGE_ID, listId);
        verify(archiveScreenService).showDeleteFinalConfirm(user, MESSAGE_ID, listId);
        verify(archiveScreenService).delete(user, MESSAGE_ID, listId);
    }

    @Test
    void longestCallbackData_fitsTelegramsLimit() {
        final String data = ArchiveScreenService.DELETE_FINAL_PREFIX + listId;

        assertThat(data.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(64);
    }

    @Test
    void malformedListId_reportsExpired() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        assertThat(handler.handle(callbackOnMessage(ArchiveScreenService.OPEN_PREFIX + "not-a-uuid")))
                .contains("This button has expired.");
        verifyNoInteractions(archiveScreenService);
    }

    @Test
    void backAndMenuButtons_navigateBack() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        handler.handle(callbackOnMessage(ArchiveScreenService.BACK));
        handler.handle(callbackOnMessage(ArchiveScreenService.MENU));

        verify(archiveScreenService).back(user, MESSAGE_ID);
        verify(menuService).editToMainMenu(user, MESSAGE_ID);
    }

    @Test
    void unknownUser_reportsExpired() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.empty());

        assertThat(handler.handle(callbackOnMessage(ArchiveScreenService.BACK))).contains("This button has expired.");
        verifyNoInteractions(archiveScreenService);
    }

    @Test
    void otherCallbacks_areLeftUnclaimed() {
        assertThat(handler.handle(callbackOnMessage("pi:back"))).isEmpty();
        assertThat(handler.handle(callback(null))).isEmpty();
    }

    @Test
    void unknownArchiveAction_isLeftUnclaimed() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        assertThat(handler.handle(callbackOnMessage("ar:unknown:" + listId))).isEmpty();
    }

    private CallbackQuery callback(final @Nullable String data) {
        final CallbackQuery query = new CallbackQuery();
        query.setId("cb-id");
        query.setData(data);
        return query;
    }

    private CallbackQuery callbackOnMessage(final String data) {
        final Message message = new Message();
        message.setMessageId(MESSAGE_ID);
        message.setChat(new Chat(CHAT_ID, "private"));
        final CallbackQuery query = callback(data);
        query.setMessage(message);
        return query;
    }
}
