package io.tykalo.menu;

import io.tykalo.list.ListStatus;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/** A filter tab of the archive screen (TK-260); {@link #code} is its compact form in {@code callback_data}. */
public enum ArchiveTab {

    COMPLETED("C", "Completed", EnumSet.of(ListStatus.COMPLETED)),
    ARCHIVED("A", "Archived", EnumSet.of(ListStatus.ARCHIVED)),
    ALL("L", "All closed", EnumSet.of(ListStatus.COMPLETED, ListStatus.ARCHIVED));

    private final String code;
    private final String label;
    private final Set<ListStatus> statuses;

    ArchiveTab(final String code, final String label, final Set<ListStatus> statuses) {
        this.code = code;
        this.label = label;
        this.statuses = statuses;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public boolean includes(final ListStatus status) {
        return statuses.contains(status);
    }

    public static Optional<ArchiveTab> fromCode(final String code) {
        return Arrays.stream(values()).filter(tab -> tab.code.equals(code)).findFirst();
    }
}
