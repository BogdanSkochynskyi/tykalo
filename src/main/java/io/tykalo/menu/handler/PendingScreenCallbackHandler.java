package io.tykalo.menu.handler;

import io.tykalo.menu.MenuService;
import io.tykalo.menu.PendingScreenService;
import io.tykalo.telegram.CallbackHandler;
import io.tykalo.telegram.CompactUuid;
import io.tykalo.user.User;
import io.tykalo.user.UserRepository;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.message.MaybeInaccessibleMessage;

/**
 * Handles the pending-items screen buttons (TK-257), claiming the {@code pi:} {@code callback_data} prefix:
 * {@code pi:page:{n}} pages the screen, {@code pi:restore:{id}} opens the target-list picker and
 * {@code pi:to:{item}:{list}} (compact ids) executes the restore, {@code pi:drop:{id}} asks to confirm and
 * {@code pi:dropok:{id}} drops, {@code pi:back} returns to the screen and {@code pi:menu} to the main menu.
 * Rendering and orchestration live in {@link PendingScreenService}. Non-{@code pi:} callbacks are left
 * unclaimed.
 */
@Component
@RequiredArgsConstructor
public class PendingScreenCallbackHandler implements CallbackHandler {

    private static final String EXPIRED = "This button has expired.";

    private final UserRepository userRepository;
    private final PendingScreenService pendingScreenService;
    private final MenuService menuService;

    @Override
    public Optional<String> handle(final CallbackQuery callback) {
        final String data = callback.getData();
        if (data == null || !data.startsWith("pi:")) {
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
        if (data.equals(PendingScreenService.MENU)) {
            menuService.editToMainMenu(user, messageId);
            return Optional.of("🏠 Main menu");
        }
        if (data.equals(PendingScreenService.BACK)) {
            pendingScreenService.back(user, messageId);
            return Optional.of("📥 Pending");
        }
        if (data.startsWith(PendingScreenService.PAGE_PREFIX)) {
            return page(data.substring(PendingScreenService.PAGE_PREFIX.length()), user, messageId);
        }
        if (data.startsWith(PendingScreenService.RESTORE_TO_PREFIX)) {
            return restoreTo(data.substring(PendingScreenService.RESTORE_TO_PREFIX.length()), user, messageId);
        }
        final UUID itemId = parseUuid(data.substring(data.lastIndexOf(':') + 1));
        if (itemId == null) {
            return Optional.of(EXPIRED);
        }
        if (data.startsWith(PendingScreenService.RESTORE_PREFIX)) {
            return Optional.of(pendingScreenService.showRestorePicker(user, messageId, itemId));
        }
        if (data.startsWith(PendingScreenService.DROP_CONFIRM_PREFIX)) {
            return Optional.of(pendingScreenService.drop(user, messageId, itemId));
        }
        if (data.startsWith(PendingScreenService.DROP_PREFIX)) {
            return Optional.of(pendingScreenService.showDropConfirm(user, messageId, itemId));
        }
        return Optional.empty();
    }

    private Optional<String> page(final String raw, final User user, final int messageId) {
        try {
            final int page = Math.max(0, Integer.parseInt(raw));
            pendingScreenService.navigate(user, messageId, page);
            return Optional.of("Page " + (page + 1));
        } catch (final NumberFormatException e) {
            return Optional.of(EXPIRED);
        }
    }

    private Optional<String> restoreTo(final String rest, final User user, final int messageId) {
        final String[] parts = rest.split(":", 2);
        if (parts.length < 2) {
            return Optional.of(EXPIRED);
        }
        final Optional<UUID> itemId = CompactUuid.decode(parts[0]);
        final Optional<UUID> listId = CompactUuid.decode(parts[1]);
        if (itemId.isEmpty() || listId.isEmpty()) {
            return Optional.of(EXPIRED);
        }
        return Optional.of(pendingScreenService.restore(user, messageId, itemId.get(), listId.get()));
    }

    private @Nullable UUID parseUuid(final String raw) {
        try {
            return UUID.fromString(raw);
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }
}
