-- Milestone 4: menu categories and the dish -> category link. Only adds objects and one nullable column; no existing
-- row is changed, and every existing dish stays valid (it is simply uncategorised).

-- Menu categories (maps entity com.campusfoodcourt.campus_foodcourt.menu.MenuCategory): sections of ONE outlet's
-- menu, such as "Beverages". Owned by the outlet, managed by its vendor. Deleted for real (no soft deletion): orders
-- keep their own snapshots, so nothing needs a deleted category's row.
CREATE TABLE menu_categories (
    id            UUID         PRIMARY KEY,
    outlet_id     UUID         NOT NULL,
    name          VARCHAR(60)  NOT NULL,
    display_order INTEGER      NOT NULL DEFAULT 0,
    version       BIGINT       NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT fk_menu_categories_outlet FOREIGN KEY (outlet_id) REFERENCES outlets (id) ON DELETE RESTRICT,
    -- Redundant with the primary key as a uniqueness rule, but required as the target of the composite foreign key
    -- fk_dishes_category below.
    CONSTRAINT uk_menu_categories_outlet_id UNIQUE (outlet_id, id),
    CONSTRAINT ck_menu_categories_display_order CHECK (display_order BETWEEN 0 AND 1000),
    CONSTRAINT ck_menu_categories_updated_after_created CHECK (updated_at >= created_at)
);

-- Category names are unique case-insensitively within one outlet. Also serves "categories of outlet X" lookups.
CREATE UNIQUE INDEX uk_menu_categories_outlet_name_lower ON menu_categories (outlet_id, lower(name));

-- category_id is nullable: an uncategorised dish is valid. Adding a nullable column without a default does not
-- rewrite the table.
ALTER TABLE dishes ADD COLUMN category_id UUID;

-- Composite foreign key: a dish can only reference a category of ITS OWN outlet, guaranteed by the database rather
-- than only by the service. With the default MATCH SIMPLE, a NULL category_id is not checked. Every existing row has
-- category_id NULL, so adding the constraint cannot fail on existing data.
ALTER TABLE dishes ADD CONSTRAINT fk_dishes_category
    FOREIGN KEY (outlet_id, category_id) REFERENCES menu_categories (outlet_id, id) ON DELETE RESTRICT;

-- Serves the category filter, clearing a category from its dishes, and the foreign-key check when a category is
-- deleted. Deliberately not partial: soft-deleted dishes can still reference a category until it is deleted.
CREATE INDEX idx_dishes_outlet_category ON dishes (outlet_id, category_id);

-- Price ceiling of Rs 10,000 (1,000,000 paise) for dishes that are not soft-deleted, matching the API validation.
-- NOT VALID: existing rows are NOT scanned, so this migration cannot fail on a database whose existing data was never
-- inspected. The rule applies to every INSERT and to every UPDATE of a row (whatever columns the UPDATE changes):
--   * an active dish (deleted_at IS NULL) can only be saved with a price within the ceiling, so a pre-existing active
--     dish above it must be repriced before any other change, and cannot be restored once deleted;
--   * soft-deleting such a dish (setting deleted_at) is allowed without repricing it; a deleted row is exempt.
-- A later migration can run VALIDATE CONSTRAINT once a read-only check has shown that no active dish violates it.
ALTER TABLE dishes ADD CONSTRAINT ck_dishes_price_max
    CHECK (deleted_at IS NOT NULL OR price_paise <= 1000000) NOT VALID;
