package io.tykalo.menu.handler;

import io.tykalo.menu.ArchiveScreenService;
import io.tykalo.menu.CreateListService;
import io.tykalo.menu.HelpService;
import io.tykalo.menu.MenuService;
import io.tykalo.menu.MyListsService;
import io.tykalo.menu.PendingScreenService;
import io.tykalo.menu.SettingsService;
import io.tykalo.telegram.CallbackHandler;
import io.tykalo.user.User;
import io.tykalo.user.UserRepository;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;

/**
 * Handles the main-menu buttons (TK-181), claiming the {@code menu:} {@code callback_data} prefix.
 * {@code menu:my_lists} transitions to the My Lists screen (TK-182) and {@code menu:create} starts the
 * new-list flow (TK-185); {@code menu:help} opens the help screen (TK-189), {@code menu:settings} the
 * settings screen (TK-196), {@code menu:pending} the pending-items screen (TK-257) and
 * {@code menu:archive} the archive screen (TK-260), all by editing the menu message in place. The
 * remaining options' screens land in later tickets (Shared → TK-191, Stats → TBD), so for now they
 * answer with a short placeholder toast. As each screen is built, its case
 * here becomes a real transition. Callbacks that are not a {@code menu:} action are left unclaimed.
 */
@Component
@RequiredArgsConstructor
public class MenuCallbackHandler implements CallbackHandler {

    private final UserRepository userRepository;
    private final MyListsService myListsService;
    private final CreateListService createListService;
    private final HelpService helpService;
    private final SettingsService settingsService;
    private final PendingScreenService pendingScreenService;
    private final ArchiveScreenService archiveScreenService;

    @Override
    public Optional<String> handle(final CallbackQuery callback) {
        final String data = callback.getData();
        if (data == null || !data.startsWith("menu:")) {
            return Optional.empty();
        }
        if (data.equals(MenuService.MY_LISTS)) {
            return openMyLists(callback);
        }
        if (data.equals(MenuService.CREATE)) {
            return openCreate(callback);
        }
        if (data.equals(MenuService.HELP)) {
            return openHelp(callback);
        }
        if (data.equals(MenuService.SETTINGS)) {
            return openSettings(callback);
        }
        if (data.equals(MenuService.PENDING)) {
            return openPending(callback);
        }
        if (data.equals(MenuService.ARCHIVE)) {
            return openArchive(callback);
        }
        return switch (data) {
            case MenuService.SHARED -> Optional.of("👥 Shared lists are coming soon.");
            case MenuService.STATS -> Optional.of("📊 Stats are coming soon.");
            default -> Optional.empty();
        };
    }

    private Optional<String> openMyLists(final CallbackQuery callback) {
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of("This button has expired.");
        }
        final Optional<User> user = userRepository.findByTgChatId(chatId);
        if (user.isEmpty()) {
            return Optional.of("This button has expired.");
        }
        myListsService.navigate(user.get(), messageId, 0);
        return Optional.of("📋 My Lists");
    }

    private Optional<String> openCreate(final CallbackQuery callback) {
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of("This button has expired.");
        }
        final Optional<User> user = userRepository.findByTgChatId(chatId);
        if (user.isEmpty()) {
            return Optional.of("This button has expired.");
        }
        createListService.start(user.get(), messageId);
        return Optional.of("➕ New list");
    }

    private Optional<String> openHelp(final CallbackQuery callback) {
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of("This button has expired.");
        }
        final Optional<User> user = userRepository.findByTgChatId(chatId);
        if (user.isEmpty()) {
            return Optional.of("This button has expired.");
        }
        helpService.navigate(user.get(), messageId);
        return Optional.of("❓ Help");
    }

    private Optional<String> openSettings(final CallbackQuery callback) {
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of("This button has expired.");
        }
        final Optional<User> user = userRepository.findByTgChatId(chatId);
        if (user.isEmpty()) {
            return Optional.of("This button has expired.");
        }
        settingsService.navigate(user.get(), messageId);
        return Optional.of("⚙️ Settings");
    }

    private Optional<String> openPending(final CallbackQuery callback) {
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of("This button has expired.");
        }
        final Optional<User> user = userRepository.findByTgChatId(chatId);
        if (user.isEmpty()) {
            return Optional.of("This button has expired.");
        }
        pendingScreenService.navigate(user.get(), messageId, 0);
        return Optional.of("📥 Pending");
    }

    private Optional<String> openArchive(final CallbackQuery callback) {
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of("This button has expired.");
        }
        final Optional<User> user = userRepository.findByTgChatId(chatId);
        if (user.isEmpty()) {
            return Optional.of("This button has expired.");
        }
        archiveScreenService.open(user.get(), messageId);
        return Optional.of("📦 Archive");
    }
}
