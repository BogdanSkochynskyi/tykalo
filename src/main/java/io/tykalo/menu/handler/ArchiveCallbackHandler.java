package io.tykalo.menu.handler;

import io.tykalo.menu.ArchiveScreenService;
import io.tykalo.menu.ArchiveTab;
import io.tykalo.menu.MenuService;
import io.tykalo.telegram.CallbackHandler;
import io.tykalo.user.User;
import io.tykalo.user.UserRepository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;

/**
 * Handles the archive screen buttons (TK-260), claiming the {@code ar:} {@code callback_data} prefix:
 * {@code ar:tab:{tab}:{page}} switches tab or page, {@code ar:open:{id}} opens a closed list read-only, the
 * per-list actions ({@code ar:reopen}, {@code ar:arch}, {@code ar:rest}/{@code ar:restok},
 * {@code ar:del}/{@code ar:delok}/{@code ar:delfin}) carry the list id, {@code ar:back} returns to the
 * archive and {@code ar:menu} to the main menu. Rendering and orchestration live in
 * {@link ArchiveScreenService}. Non-{@code ar:} callbacks are left unclaimed.
 */
@Component
@RequiredArgsConstructor
public class ArchiveCallbackHandler implements CallbackHandler {

    private static final String EXPIRED = "This button has expired.";

    private static final Map<String, ListAction> ACTIONS = Map.of(
            ArchiveScreenService.OPEN_PREFIX, ArchiveScreenService::openList,
            ArchiveScreenService.REOPEN_PREFIX, ArchiveScreenService::reopen,
            ArchiveScreenService.ARCHIVE_PREFIX, ArchiveScreenService::moveToArchive,
            ArchiveScreenService.RESTORE_PREFIX, ArchiveScreenService::showRestoreConfirm,
            ArchiveScreenService.RESTORE_CONFIRM_PREFIX, ArchiveScreenService::restore,
            ArchiveScreenService.DELETE_PREFIX, ArchiveScreenService::showDeleteConfirm,
            ArchiveScreenService.DELETE_CONFIRM_PREFIX, ArchiveScreenService::showDeleteFinalConfirm,
            ArchiveScreenService.DELETE_FINAL_PREFIX, ArchiveScreenService::delete);

    private final UserRepository userRepository;
    private final ArchiveScreenService archiveScreenService;
    private final MenuService menuService;

    @Override
    public Optional<String> handle(final CallbackQuery callback) {
        final String data = callback.getData();
        if (data == null || !data.startsWith("ar:")) {
            return Optional.empty();
        }
        final MaybeInaccessibleMessage message = callback.getMessage();
        final Long chatId = message == null ? null : message.getChatId();
        final Integer messageId = message == null ? null : message.getMessageId();
        if (chatId == null || messageId == null) {
            return Optional.of(EXPIRED);
        }
        return userRepository.findByTgChatId(chatId)
                .map(user -> route(data, user, messageId))
                .orElse(Optional.of(EXPIRED));
    }

    private Optional<String> route(final String data, final User user, final int messageId) {
        if (data.equals(ArchiveScreenService.MENU)) {
            menuService.editToMainMenu(user, messageId);
            return Optional.of("🏠 Main menu");
        }
        if (data.equals(ArchiveScreenService.BACK)) {
            archiveScreenService.back(user, messageId);
            return Optional.of("📦 Archive");
        }
        if (data.startsWith(ArchiveScreenService.TAB_PREFIX)) {
            return tab(data.substring(ArchiveScreenService.TAB_PREFIX.length()), user, messageId);
        }
        return listAction(data, user, messageId);
    }

    private Optional<String> tab(final String rest, final User user, final int messageId) {
        final String[] parts = rest.split(":", 2);
        final Optional<ArchiveTab> tab = ArchiveTab.fromCode(parts[0]);
        if (parts.length < 2 || tab.isEmpty()) {
            return Optional.of(EXPIRED);
        }
        try {
            archiveScreenService.navigate(user, messageId, tab.get(), Math.max(0, Integer.parseInt(parts[1])));
            return Optional.of("📦 " + tab.get().label());
        } catch (final NumberFormatException e) {
            return Optional.of(EXPIRED);
        }
    }

    private Optional<String> listAction(final String data, final User user, final int messageId) {
        final int split = data.lastIndexOf(':') + 1;
        final ListAction action = ACTIONS.get(data.substring(0, split));
        if (action == null) {
            return Optional.empty();
        }
        final UUID listId;
        try {
            listId = UUID.fromString(data.substring(split));
        } catch (final IllegalArgumentException e) {
            return Optional.of(EXPIRED);
        }
        return Optional.of(action.apply(archiveScreenService, user, messageId, listId));
    }

    @FunctionalInterface
    private interface ListAction {
        String apply(ArchiveScreenService service, User user, int messageId, UUID listId);
    }
}
