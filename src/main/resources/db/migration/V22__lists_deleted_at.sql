-- Separates "deleted" from "archived" (TK-260). archived_at has so far doubled as the soft-delete marker,
-- and markArchived (TK-252) stamps it too, so an archived list could not be told apart from a deleted one.
-- deleted_at becomes the delete authority; archived_at keeps meaning "hidden from the active views".
ALTER TABLE lists
    ADD COLUMN deleted_at TIMESTAMP WITH TIME ZONE;

-- Backfill: until TK-260 no UI path archived a list, so every row with archived_at set is a deletion —
-- including the pre-V19 deletions the V19 backfill relabelled as status ARCHIVED.
UPDATE lists
SET deleted_at = archived_at
WHERE archived_at IS NOT NULL;
