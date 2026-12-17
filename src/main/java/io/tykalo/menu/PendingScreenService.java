package io.tykalo.menu;

import io.tykalo.list.ListPermissionService;
import io.tykalo.list.ListRenderer;
import io.tykalo.list.ListService;
import io.tykalo.list.ListStatus;
import io.tykalo.list.PendingItem;
import io.tykalo.list.PendingItemService;
import io.tykalo.list.TaskList;
import io.tykalo.telegram.CompactUuid;
import io.tykalo.telegram.TelegramMessageGateway;
import io.tykalo.telegram.conversation.ConversationState;
import io.tykalo.telegram.conversation.ConversationStateService;
import io.tykalo.user.User;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

/**
 * The "📥 Pending items" screen (TK-257), reached from the main menu: every item the user has "saved for
 * later" ({@link PendingItem}), newest first, {@link #PAGE_SIZE} per page. Within a page the items are
 * grouped under the list they came from (groups ordered by their newest item), and each one gets a
 * {@code 🔄 Restore} and a {@code 🗑️ Drop} button:
 *
 * <ul>
 *   <li><b>Restore</b> opens a picker of the user's active lists (the item's original list first, when it is
 *       still active) and enters {@link ConversationState.RestoringItem}; picking one turns the item back into
 *       a task there and removes it from the bucket.</li>
 *   <li><b>Drop</b> asks for confirmation, then deletes the item.</li>
 * </ul>
 *
 * <p>The page shown is kept in {@link ConversationState.PendingItems} (and carried through
 * {@code RestoringItem}), so after a restore or drop the user lands back on the page they were on, clamped
 * if it has since emptied. Every action re-reads the item through {@link PendingItemService#findOwned}, so a
 * replayed or stale button degrades to a toast and a fresh render rather than an exception.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PendingScreenService {

    public static final String PAGE_PREFIX = "pi:page:";
    public static final String RESTORE_PREFIX = "pi:restore:";
    public static final String RESTORE_TO_PREFIX = "pi:to:";
    public static final String DROP_PREFIX = "pi:drop:";
    public static final String DROP_CONFIRM_PREFIX = "pi:dropok:";
    public static final String BACK = "pi:back";
    public static final String MENU = "pi:menu";

    static final int PAGE_SIZE = 20;

    private static final int BUTTON_TITLE_MAX = 24;
    private static final String ITEM_GONE = "That item is no longer pending.";
    private static final String LIST_GONE = "That list is no longer available.";

    private final PendingItemService pendingItemService;
    private final ListService listService;
    private final ListPermissionService permissionService;
    private final ConversationStateService conversationState;
    private final TelegramMessageGateway gateway;

    /** Renders page {@code page} of the pending screen into {@code messageId} and enters {@code PendingItems}. */
    public void navigate(final User user, final int messageId, final int page) {
        final UUID userId = Objects.requireNonNull(user.getId());
        final List<PendingItem> items = pendingItemService.findAll(userId);
        final int pageCount = Math.max(1, (items.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        final int shown = Math.clamp(page, 0, pageCount - 1);
        conversationState.setState(userId, new ConversationState.PendingItems(shown));
        if (items.isEmpty()) {
            gateway.editMarkdown(user.getTgChatId(), messageId, ListRenderer.escape("""
                    📥 Pending items

                    Nothing saved for later. Items you save from a task, or carry over when closing a list, \
                    show up here."""), keyboard(List.of(row(button("⬅️ Back to menu", MENU)))));
            return;
        }
        final int from = shown * PAGE_SIZE;
        final List<PendingItem> grouped = groupBySource(items.subList(from, Math.min(from + PAGE_SIZE, items.size())));
        gateway.editMarkdown(user.getTgChatId(), messageId, body(grouped, items.size(), from, shown, pageCount),
                pageKeyboard(grouped, from, shown, pageCount));
        log.debug("Showed pending page {} of {} to user id={}", shown, pageCount, userId);
    }

    /** Returns to the pending screen on the page the user was on — the "Back"/"Cancel" of the sub-screens. */
    public void back(final User user, final int messageId) {
        navigate(user, messageId, currentPage(user));
    }

    /**
     * Shows the "restore to which list?" picker for {@code itemId} and enters {@code RestoringItem}. Returns
     * the toast; a stale item re-renders the pending screen instead.
     */
    public String showRestorePicker(final User user, final int messageId, final UUID itemId) {
        final int page = currentPage(user);
        final Optional<PendingItem> item = pendingItemService.findOwned(user.getId(), itemId);
        if (item.isEmpty()) {
            navigate(user, messageId, page);
            return ITEM_GONE;
        }
        conversationState.setState(user.getId(), new ConversationState.RestoringItem(itemId, page));
        final List<TaskList> targets = restoreTargets(user, item.get());
        final String text = targets.isEmpty()
                ? "No active list to restore \"%s\" into — create one first.".formatted(item.get().getTitle())
                : "🔄 Restore \"%s\" to:".formatted(item.get().getTitle());
        gateway.editMarkdown(user.getTgChatId(), messageId, ListRenderer.escape(text),
                pickerKeyboard(item.get(), targets));
        return "🔄 Restore";
    }

    /**
     * Restores {@code itemId} into {@code listId} and returns to the pending screen. A stale item, or a target
     * that has meanwhile closed or become read-only for the user, yields a toast instead.
     */
    public String restore(final User user, final int messageId, final UUID itemId, final UUID listId) {
        final int page = currentPage(user);
        if (pendingItemService.findOwned(user.getId(), itemId).isEmpty()) {
            navigate(user, messageId, page);
            return ITEM_GONE;
        }
        final Optional<TaskList> target = listService.getActiveById(listId)
                .filter(list -> list.getStatus() == ListStatus.ACTIVE)
                .filter(list -> permissionService.canAddItems(user.getId(), listId));
        if (target.isEmpty()) {
            showRestorePicker(user, messageId, itemId);
            return LIST_GONE;
        }
        pendingItemService.restore(user.getId(), itemId, listId);
        navigate(user, messageId, page);
        return "🔄 Restored to \"%s\"".formatted(target.get().getName());
    }

    /** Asks to confirm dropping {@code itemId}; a stale item re-renders the pending screen instead. */
    public String showDropConfirm(final User user, final int messageId, final UUID itemId) {
        final int page = currentPage(user);
        final Optional<PendingItem> item = pendingItemService.findOwned(user.getId(), itemId);
        if (item.isEmpty()) {
            navigate(user, messageId, page);
            return ITEM_GONE;
        }
        conversationState.setState(user.getId(), new ConversationState.PendingItems(page));
        final String text = "🗑️ Drop \"%s\"?\n\nIt will be removed from your pending items for good."
                .formatted(item.get().getTitle());
        gateway.editMarkdown(user.getTgChatId(), messageId, ListRenderer.escape(text), keyboard(List.of(
                row(button("🗑️ Yes, drop", DROP_CONFIRM_PREFIX + itemId), button("❌ Cancel", BACK)))));
        return "🗑️ Drop?";
    }

    /** Drops {@code itemId} and returns to the pending screen. */
    public String drop(final User user, final int messageId, final UUID itemId) {
        final int page = currentPage(user);
        final boolean dropped = pendingItemService.drop(user.getId(), itemId);
        navigate(user, messageId, page);
        return dropped ? "🗑️ Dropped" : ITEM_GONE;
    }

    private int currentPage(final User user) {
        return switch (conversationState.getState(user.getId())) {
            case ConversationState.PendingItems state -> state.page();
            case ConversationState.RestoringItem state -> state.page();
            default -> 0;
        };
    }

    private List<TaskList> restoreTargets(final User user, final PendingItem item) {
        final UUID original = item.getOriginalListId().orElse(null);
        return listService.findAllAccessibleLists(user.getId()).stream()
                .filter(list -> list.getStatus() == ListStatus.ACTIVE)
                .filter(list -> permissionService.canAddItems(user.getId(), list.getId()))
                .sorted(Comparator.comparing((TaskList list) -> !list.getId().equals(original)))
                .toList();
    }

    /** Stable-groups items by source list, each group placed where its newest item falls. */
    private List<PendingItem> groupBySource(final List<PendingItem> items) {
        final Map<@Nullable UUID, List<PendingItem>> groups = new LinkedHashMap<>();
        for (final PendingItem item : items) {
            groups.computeIfAbsent(item.getOriginalListId().orElse(null), key -> new ArrayList<>()).add(item);
        }
        return groups.values().stream().flatMap(List::stream).toList();
    }

    private String body(final List<PendingItem> grouped, final int total, final int from, final int page,
            final int pageCount) {
        final Map<UUID, String> names = listService.namesByIds(grouped.stream()
                .flatMap(item -> item.getOriginalListId().stream())
                .distinct()
                .toList());
        final StringBuilder out = new StringBuilder("📥 Pending items (%d)\n".formatted(total));
        @Nullable UUID currentGroup = null;
        for (int i = 0; i < grouped.size(); i++) {
            final PendingItem item = grouped.get(i);
            final @Nullable UUID source = item.getOriginalListId().orElse(null);
            if (i == 0 || !Objects.equals(source, currentGroup)) {
                out.append('\n').append(groupHeader(source, names)).append('\n');
                currentGroup = source;
            }
            out.append("%d. %s\n".formatted(from + i + 1, item.getTitle()));
        }
        if (pageCount > 1) {
            out.append("\nPage %d/%d".formatted(page + 1, pageCount));
        }
        return ListRenderer.escape(out.toString().stripTrailing());
    }

    private String groupHeader(final @Nullable UUID source, final Map<UUID, String> names) {
        if (source == null || !names.containsKey(source)) {
            return "No list:";
        }
        return "From \"%s\":".formatted(names.get(source));
    }

    private InlineKeyboardMarkup pageKeyboard(final List<PendingItem> grouped, final int from, final int page,
            final int pageCount) {
        final List<InlineKeyboardRow> rows = new ArrayList<>();
        for (int i = 0; i < grouped.size(); i++) {
            final PendingItem item = grouped.get(i);
            final int number = from + i + 1;
            rows.add(row(button("🔄 %d. %s".formatted(number, truncate(item.getTitle())), RESTORE_PREFIX + item.getId()),
                    button("🗑️ %d".formatted(number), DROP_PREFIX + item.getId())));
        }
        if (pageCount > 1) {
            final InlineKeyboardRow pager = new InlineKeyboardRow();
            if (page > 0) {
                pager.add(button("⬅️ Prev", PAGE_PREFIX + (page - 1)));
            }
            if (page < pageCount - 1) {
                pager.add(button("Next ➡️", PAGE_PREFIX + (page + 1)));
            }
            rows.add(pager);
        }
        rows.add(row(button("⬅️ Back to menu", MENU)));
        return keyboard(rows);
    }

    private InlineKeyboardMarkup pickerKeyboard(final PendingItem item, final List<TaskList> targets) {
        final UUID original = item.getOriginalListId().orElse(null);
        final String itemPart = CompactUuid.encode(Objects.requireNonNull(item.getId()));
        final List<InlineKeyboardRow> rows = new ArrayList<>();
        for (final TaskList target : targets) {
            final String mark = target.getId().equals(original) ? "↩️ " : "";
            final String targetPart = CompactUuid.encode(Objects.requireNonNull(target.getId()));
            rows.add(row(button("%s%s %s".formatted(mark, ListIcons.of(target.getType()), target.getName()),
                    RESTORE_TO_PREFIX + itemPart + ":" + targetPart)));
        }
        rows.add(row(button("⬅️ Back", BACK)));
        return keyboard(rows);
    }

    private String truncate(final String title) {
        return title.length() <= BUTTON_TITLE_MAX ? title : title.substring(0, BUTTON_TITLE_MAX - 1) + "…";
    }

    private InlineKeyboardMarkup keyboard(final List<InlineKeyboardRow> rows) {
        return InlineKeyboardMarkup.builder().keyboard(rows).build();
    }

    private InlineKeyboardRow row(final InlineKeyboardButton... buttons) {
        final InlineKeyboardRow row = new InlineKeyboardRow();
        for (final InlineKeyboardButton button : buttons) {
            row.add(button);
        }
        return row;
    }

    private InlineKeyboardButton button(final String text, final String callbackData) {
        return InlineKeyboardButton.builder().text(text).callbackData(callbackData).build();
    }
}
