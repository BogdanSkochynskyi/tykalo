package io.tykalo.menu;

import io.tykalo.list.ListLifecycleService;
import io.tykalo.list.ListPermissionService;
import io.tykalo.list.ListRenderer;
import io.tykalo.list.ListService;
import io.tykalo.list.ListStatus;
import io.tykalo.list.Task;
import io.tykalo.list.TaskList;
import io.tykalo.list.TaskService;
import io.tykalo.list.TaskStatus;
import io.tykalo.telegram.TelegramMessageGateway;
import io.tykalo.telegram.conversation.ConversationState;
import io.tykalo.telegram.conversation.ConversationStateService;
import io.tykalo.user.User;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

/**
 * The "📦 Archive" screen (TK-260), reached from the main menu: every closed (COMPLETED or ARCHIVED),
 * non-deleted list the user can access — owned or shared — most recently closed first, filtered by an
 * {@link ArchiveTab} and paged at {@link #PAGE_SIZE}. A stats line on top counts the lists completed and
 * archived this calendar month in the user's timezone; each row shows the type icon, name, how long ago it
 * was closed and how many of its items were done.
 *
 * <p>Tapping a list opens it read-only ({@link ConversationState.ArchivedListView}) with the actions the
 * user's role allows: {@code 🔄 Reopen} and {@code 📦 Move to archive} for a COMPLETED list (OWNER/EDITOR),
 * {@code 🔼 Restore} for an ARCHIVED one (OWNER, after a confirmation) and {@code 🗑️ Delete permanently}
 * (OWNER, after two confirmations). Reopen and restore land on the regular list view, now active.
 *
 * <p>Every action re-reads the list, so a button that went stale — the list was meanwhile reopened,
 * restored or deleted by someone else — degrades to a toast and a fresh archive render rather than an
 * exception.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ArchiveScreenService {

    public static final String TAB_PREFIX = "ar:tab:";
    public static final String OPEN_PREFIX = "ar:open:";
    public static final String REOPEN_PREFIX = "ar:reopen:";
    public static final String ARCHIVE_PREFIX = "ar:arch:";
    public static final String RESTORE_PREFIX = "ar:rest:";
    public static final String RESTORE_CONFIRM_PREFIX = "ar:restok:";
    public static final String DELETE_PREFIX = "ar:del:";
    public static final String DELETE_CONFIRM_PREFIX = "ar:delok:";
    public static final String DELETE_FINAL_PREFIX = "ar:delfin:";
    public static final String BACK = "ar:back";
    public static final String MENU = "ar:menu";

    static final int PAGE_SIZE = 10;
    static final int ITEMS_SHOWN = 30;

    private static final ArchiveTab DEFAULT_TAB = ArchiveTab.ALL;
    private static final String LIST_GONE = "That list is no longer in the archive.";
    private static final String RESTORE_DENIED = "Only the owner can restore a list.";
    private static final String DELETE_DENIED = "Only the owner can delete a list.";

    private final ListLifecycleService lifecycleService;
    private final ListService listService;
    private final TaskService taskService;
    private final ListPermissionService permissionService;
    private final ListViewService listViewService;
    private final ConversationStateService conversationState;
    private final TelegramMessageGateway gateway;
    private final Clock clock;

    /** Opens the archive on its default tab — the main-menu entry point. */
    public void open(final User user, final int messageId) {
        navigate(user, messageId, DEFAULT_TAB, 0);
    }

    /** Renders {@code tab} at {@code page} (clamped) into {@code messageId} and enters {@code Archive}. */
    public void navigate(final User user, final int messageId, final ArchiveTab tab, final int page) {
        final UUID userId = Objects.requireNonNull(user.getId());
        final List<TaskList> closed = lifecycleService.findClosed(userId,
                EnumSet.of(ListStatus.COMPLETED, ListStatus.ARCHIVED));
        final List<TaskList> lists = closed.stream().filter(list -> tab.includes(list.getStatus())).toList();
        final int pageCount = Math.max(1, (lists.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        final int shown = Math.clamp(page, 0, pageCount - 1);
        conversationState.setState(userId, new ConversationState.Archive(tab, shown));
        final int from = shown * PAGE_SIZE;
        final List<TaskList> pageLists = lists.subList(from, Math.min(from + PAGE_SIZE, lists.size()));
        final ZoneId zone = zone(user);
        gateway.editMarkdown(user.getTgChatId(), messageId, archiveBody(closed, pageLists, tab, from, zone),
                archiveKeyboard(pageLists, tab, shown, pageCount));
        log.debug("Showed archive tab={} page={} to user id={}", tab, shown, userId);
    }

    /** Returns to the archive on the tab and page the user came from. */
    public void back(final User user, final int messageId) {
        final Position position = position(user);
        navigate(user, messageId, position.tab(), position.page());
    }

    /** Opens {@code listId} read-only and enters {@code ArchivedListView}; a stale list re-renders the archive. */
    public String openList(final User user, final int messageId, final UUID listId) {
        final Optional<TaskList> list = closedList(user, listId);
        if (list.isEmpty()) {
            back(user, messageId);
            return LIST_GONE;
        }
        final Position position = position(user);
        conversationState.setState(user.getId(),
                new ConversationState.ArchivedListView(listId, position.tab(), position.page()));
        gateway.editMarkdown(user.getTgChatId(), messageId, listBody(list.get(), zone(user)),
                listKeyboard(user, list.get()));
        return "%s %s".formatted(ListIcons.of(list.get().getType()), list.get().getName());
    }

    /** {@code COMPLETED -> ACTIVE} (OWNER/EDITOR), then shows the now-active list view. */
    public String reopen(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, ListStatus.COMPLETED, permissionService::canEditList,
                "Only owners and editors can reopen a list.", list -> {
                    lifecycleService.reopen(user.getId(), listId);
                    listViewService.show(user, messageId, listId, 0);
                    return "🔄 List reopened";
                });
    }

    /** {@code COMPLETED -> ARCHIVED} (OWNER/EDITOR), then re-renders the list read-only. */
    public String moveToArchive(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, ListStatus.COMPLETED, permissionService::canEditList,
                "Only owners and editors can archive a list.", list -> {
                    lifecycleService.markArchived(user.getId(), listId);
                    openList(user, messageId, listId);
                    return "📦 Moved to archive";
                });
    }

    /** Asks the OWNER to confirm restoring an ARCHIVED list. */
    public String showRestoreConfirm(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, ListStatus.ARCHIVED, permissionService::canRestoreList,
                RESTORE_DENIED, list -> {
                    confirm(user, messageId, "🔼 Restore \"%s\"?\n\nIt goes back to your active lists."
                            .formatted(list.getName()), button("🔼 Yes, restore", RESTORE_CONFIRM_PREFIX + listId),
                            listId);
                    return "🔼 Restore?";
                });
    }

    /** {@code ARCHIVED -> ACTIVE} (OWNER), then shows the now-active list view. */
    public String restore(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, ListStatus.ARCHIVED, permissionService::canRestoreList,
                RESTORE_DENIED, list -> {
                    lifecycleService.restore(user.getId(), listId);
                    listViewService.show(user, messageId, listId, 0);
                    return "🔼 List restored";
                });
    }

    /** First delete confirmation (OWNER). */
    public String showDeleteConfirm(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, null, permissionService::canDeleteList, DELETE_DENIED, list -> {
            confirm(user, messageId, "🗑️ Delete \"%s\" permanently?\n\nThe list and its items will be gone."
                    .formatted(list.getName()), button("🗑️ Delete", DELETE_CONFIRM_PREFIX + listId), listId);
            return "🗑️ Delete?";
        });
    }

    /** Second, final delete confirmation (OWNER). */
    public String showDeleteFinalConfirm(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, null, permissionService::canDeleteList, DELETE_DENIED, list -> {
            confirm(user, messageId, "⚠️ Are you sure? \"%s\" cannot be restored after this."
                    .formatted(list.getName()), button("🗑️ Yes, delete forever", DELETE_FINAL_PREFIX + listId),
                    listId);
            return "⚠️ Last chance";
        });
    }

    /** Deletes a closed list (OWNER) and returns to the archive. */
    public String delete(final User user, final int messageId, final UUID listId) {
        return guarded(user, messageId, listId, null, permissionService::canDeleteList, DELETE_DENIED, list -> {
            listService.deleteList(user.getId(), listId);
            back(user, messageId);
            return "🗑️ List deleted";
        });
    }

    /**
     * Runs {@code action} on a closed list once it is confirmed to still be in the archive, in
     * {@code requiredStatus} (any closed status when null) and actionable by the user. A list gone from the
     * archive re-renders the archive; one whose status changed meanwhile re-renders its current state; a
     * missing permission only toasts.
     */
    private String guarded(final User user, final int messageId, final UUID listId,
            final @Nullable ListStatus requiredStatus, final BiPredicate<UUID, UUID> allowed, final String denied,
            final ListAction action) {
        final Optional<TaskList> list = closedList(user, listId);
        if (list.isEmpty()) {
            back(user, messageId);
            return LIST_GONE;
        }
        if (requiredStatus != null && list.get().getStatus() != requiredStatus) {
            openList(user, messageId, listId);
            return "This list has changed meanwhile.";
        }
        if (!allowed.test(user.getId(), listId)) {
            return denied;
        }
        return action.run(list.get());
    }

    /** A COMPLETED or ARCHIVED, non-deleted list the user can view. */
    private Optional<TaskList> closedList(final User user, final UUID listId) {
        return listService.getById(listId)
                .filter(list -> list.getDeletedAt() == null)
                .filter(list -> list.getStatus() != ListStatus.ACTIVE)
                .filter(list -> permissionService.canView(user.getId(), listId));
    }

    private void confirm(final User user, final int messageId, final String text,
            final InlineKeyboardButton confirmButton, final UUID listId) {
        gateway.editMarkdown(user.getTgChatId(), messageId, ListRenderer.escape(text),
                keyboard(List.of(row(confirmButton, button("❌ Cancel", OPEN_PREFIX + listId)))));
    }

    private Position position(final User user) {
        return switch (conversationState.getState(user.getId())) {
            case ConversationState.Archive state -> new Position(state.tab(), state.page());
            case ConversationState.ArchivedListView state -> new Position(state.tab(), state.page());
            default -> new Position(DEFAULT_TAB, 0);
        };
    }

    private String archiveBody(final List<TaskList> closed, final List<TaskList> pageLists, final ArchiveTab tab,
            final int from, final ZoneId zone) {
        final StringBuilder out = new StringBuilder("📦 Archive — %s\n".formatted(tab.label()));
        out.append(statsLine(closed, zone)).append('\n');
        if (pageLists.isEmpty()) {
            out.append("\nNo closed lists here yet. Lists you close show up in the archive.");
        }
        for (int i = 0; i < pageLists.size(); i++) {
            final TaskList list = pageLists.get(i);
            final TaskService.Counts counts = taskService.counts(Objects.requireNonNull(list.getId()));
            out.append("\n%d. %s %s%s\n    %s · %d/%d items done".formatted(from + i + 1,
                    ListIcons.of(list.getType()), list.getName(), archivedMark(list, tab),
                    closedAgo(list, zone), counts.done(), counts.total()));
        }
        return ListRenderer.escape(out.toString().stripTrailing());
    }

    /** "📊 This month: X completed, Y archived" — calendar month in the user's zone. */
    String statsLine(final List<TaskList> closed, final ZoneId zone) {
        final Instant monthStart = LocalDate.now(clock.withZone(zone)).withDayOfMonth(1).atStartOfDay(zone)
                .toInstant();
        final long completed = closed.stream().filter(list -> isSince(list.getClosedAt(), monthStart)).count();
        final long archived = closed.stream()
                .filter(list -> list.getStatus() == ListStatus.ARCHIVED)
                .filter(list -> isSince(list.getArchivedAt(), monthStart))
                .count();
        return "📊 This month: %d completed, %d archived".formatted(completed, archived);
    }

    /** "Closed today" / "Closed yesterday" / "Closed N days ago", by calendar days in the user's zone. */
    String closedAgo(final TaskList list, final ZoneId zone) {
        final @Nullable Instant closedAt = list.getClosedAt() != null ? list.getClosedAt() : list.getArchivedAt();
        if (closedAt == null) {
            return "Closed";
        }
        final long days = Math.max(0, ChronoUnit.DAYS.between(LocalDate.ofInstant(closedAt, zone),
                LocalDate.now(clock.withZone(zone))));
        if (days == 0) {
            return "Closed today";
        }
        return days == 1 ? "Closed yesterday" : "Closed %d days ago".formatted(days);
    }

    private String archivedMark(final TaskList list, final ArchiveTab tab) {
        return tab == ArchiveTab.ALL && list.getStatus() == ListStatus.ARCHIVED ? " 📦" : "";
    }

    private String listBody(final TaskList list, final ZoneId zone) {
        final UUID listId = Objects.requireNonNull(list.getId());
        final TaskService.Counts counts = taskService.counts(listId);
        final String status = list.getStatus() == ListStatus.ARCHIVED ? "📦 Archived" : "✅ Completed";
        final StringBuilder out = new StringBuilder("%s %s\n%s · %s · %d/%d items done\n".formatted(
                ListIcons.of(list.getType()), list.getName(), status, closedAgo(list, zone),
                counts.done(), counts.total()));
        final List<Task> tasks = taskService.activeTasks(listId);
        if (tasks.isEmpty()) {
            out.append("\nNo items.");
        }
        tasks.stream().limit(ITEMS_SHOWN).forEach(task -> out.append("\n%s %s".formatted(
                task.getStatus() == TaskStatus.DONE ? "✅" : "☐", task.getTitle())));
        if (tasks.size() > ITEMS_SHOWN) {
            out.append("\n…and %d more".formatted(tasks.size() - ITEMS_SHOWN));
        }
        return ListRenderer.escape(out.toString().stripTrailing());
    }

    private InlineKeyboardMarkup archiveKeyboard(final List<TaskList> pageLists, final ArchiveTab tab,
            final int page, final int pageCount) {
        final List<InlineKeyboardRow> rows = new ArrayList<>();
        final InlineKeyboardRow tabs = new InlineKeyboardRow();
        for (final ArchiveTab candidate : ArchiveTab.values()) {
            final String label = candidate == tab ? "• " + candidate.label() : candidate.label();
            tabs.add(button(label, TAB_PREFIX + candidate.code() + ":0"));
        }
        rows.add(tabs);
        for (final TaskList list : pageLists) {
            rows.add(row(button("%s %s".formatted(ListIcons.of(list.getType()), list.getName()),
                    OPEN_PREFIX + list.getId())));
        }
        if (pageCount > 1) {
            final InlineKeyboardRow pager = new InlineKeyboardRow();
            if (page > 0) {
                pager.add(button("⬅️ Prev", TAB_PREFIX + tab.code() + ":" + (page - 1)));
            }
            if (page < pageCount - 1) {
                pager.add(button("Next ➡️", TAB_PREFIX + tab.code() + ":" + (page + 1)));
            }
            rows.add(pager);
        }
        rows.add(row(button("⬅️ Back to menu", MENU)));
        return keyboard(rows);
    }

    private InlineKeyboardMarkup listKeyboard(final User user, final TaskList list) {
        final UUID listId = Objects.requireNonNull(list.getId());
        final List<InlineKeyboardRow> rows = new ArrayList<>();
        if (list.getStatus() == ListStatus.COMPLETED && permissionService.canEditList(user.getId(), listId)) {
            rows.add(row(button("🔄 Reopen", REOPEN_PREFIX + listId),
                    button("📦 Move to archive", ARCHIVE_PREFIX + listId)));
        }
        if (list.getStatus() == ListStatus.ARCHIVED && permissionService.canRestoreList(user.getId(), listId)) {
            rows.add(row(button("🔼 Restore", RESTORE_PREFIX + listId)));
        }
        if (permissionService.canDeleteList(user.getId(), listId)) {
            rows.add(row(button("🗑️ Delete permanently", DELETE_PREFIX + listId)));
        }
        rows.add(row(button("⬅️ Back to archive", BACK)));
        return keyboard(rows);
    }

    private ZoneId zone(final User user) {
        return Optional.ofNullable(user.getTimezone()).orElse(ZoneOffset.UTC);
    }

    private static boolean isSince(final @Nullable Instant instant, final Instant since) {
        return instant != null && !instant.isBefore(since);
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

    @FunctionalInterface
    private interface ListAction {
        String run(TaskList list);
    }

    private record Position(ArchiveTab tab, int page) {
    }
}
