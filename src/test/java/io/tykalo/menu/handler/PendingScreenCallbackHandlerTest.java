package io.tykalo.menu.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.tykalo.menu.MenuService;
import io.tykalo.menu.PendingScreenService;
import io.tykalo.telegram.CompactUuid;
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
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;

@ExtendWith(MockitoExtension.class)
class PendingScreenCallbackHandlerTest {

    private static final long CHAT_ID = 100L;
    private static final int MESSAGE_ID = 7;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PendingScreenService pendingScreenService;

    @Mock
    private MenuService menuService;

    @InjectMocks
    private PendingScreenCallbackHandler handler;

    private User user;

    @BeforeEach
    void setUp() {
        user = User.create(CHAT_ID, "tester", ZoneId.of("Europe/Kyiv"), "en");
    }

    @Test
    void pageButton_navigatesToThatPage() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        assertThat(handler.handle(callbackOnMessage(PendingScreenService.PAGE_PREFIX + 1))).contains("Page 2");
        verify(pendingScreenService).navigate(user, MESSAGE_ID, 1);
    }

    @Test
    void restoreButton_opensThePicker() {
        final UUID itemId = UUID.randomUUID();
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));
        when(pendingScreenService.showRestorePicker(user, MESSAGE_ID, itemId)).thenReturn("🔄 Restore");

        assertThat(handler.handle(callbackOnMessage(PendingScreenService.RESTORE_PREFIX + itemId)))
                .contains("🔄 Restore");
    }

    @Test
    void restoreToButton_decodesBothCompactIds() {
        final UUID itemId = UUID.randomUUID();
        final UUID listId = UUID.randomUUID();
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));
        when(pendingScreenService.restore(user, MESSAGE_ID, itemId, listId)).thenReturn("🔄 Restored");
        final String data = PendingScreenService.RESTORE_TO_PREFIX
                + CompactUuid.encode(itemId) + ":" + CompactUuid.encode(listId);

        assertThat(data.getBytes(StandardCharsets.UTF_8)).hasSizeLessThanOrEqualTo(64);
        assertThat(handler.handle(callbackOnMessage(data))).contains("🔄 Restored");
    }

    @Test
    void dropButtons_confirmThenDrop() {
        final UUID itemId = UUID.randomUUID();
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));
        when(pendingScreenService.showDropConfirm(user, MESSAGE_ID, itemId)).thenReturn("🗑️ Drop?");
        when(pendingScreenService.drop(user, MESSAGE_ID, itemId)).thenReturn("🗑️ Dropped");

        assertThat(handler.handle(callbackOnMessage(PendingScreenService.DROP_PREFIX + itemId))).contains("🗑️ Drop?");
        assertThat(handler.handle(callbackOnMessage(PendingScreenService.DROP_CONFIRM_PREFIX + itemId)))
                .contains("🗑️ Dropped");
    }

    @Test
    void backAndMenuButtons_navigate() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        handler.handle(callbackOnMessage(PendingScreenService.BACK));
        handler.handle(callbackOnMessage(PendingScreenService.MENU));

        verify(pendingScreenService).back(user, MESSAGE_ID);
        verify(menuService).editToMainMenu(user, MESSAGE_ID);
    }

    @Test
    void malformedIds_reportExpired() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.of(user));

        assertThat(handler.handle(callbackOnMessage(PendingScreenService.DROP_PREFIX + "nope"))).get()
                .asString().contains("expired");
        assertThat(handler.handle(callbackOnMessage(PendingScreenService.RESTORE_TO_PREFIX + "x"))).get()
                .asString().contains("expired");
        assertThat(handler.handle(callbackOnMessage(PendingScreenService.PAGE_PREFIX + "abc"))).get()
                .asString().contains("expired");
        verifyNoInteractions(pendingScreenService);
    }

    @Test
    void unknownUser_reportsExpired() {
        when(userRepository.findByTgChatId(CHAT_ID)).thenReturn(Optional.empty());

        assertThat(handler.handle(callbackOnMessage(PendingScreenService.BACK))).get().asString().contains("expired");
        verifyNoInteractions(pendingScreenService);
    }

    @Test
    void otherCallbacks_areLeftUnclaimed() {
        assertThat(handler.handle(callbackOnMessage("lists:menu"))).isEmpty();
        assertThat(handler.handle(callback(null))).isEmpty();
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
