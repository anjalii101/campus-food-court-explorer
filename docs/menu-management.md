# Menu management (Milestone 4)

Vendors manage the menu of their own outlet: menu categories, and dishes with a price, a dietary type, an availability
switch and an optional stock count. Anyone can browse menus and search dishes without signing in.

Ordering is **not** part of this milestone. Reserving and deducting stock, carts, checkout, orders and payments belong
to later milestones. Image upload is deferred too, so a dish's `image_ref` is neither exposed nor writable yet.

## Approved decisions

| # | Decision |
|---|---|
| D1 | Categories are **outlet-specific** menu sections (for example "Beverages"), managed by the outlet's vendor. |
| D2 | Menu browsing and dish search are **public**, like outlet discovery. |
| D3 | Deleting a category makes its dishes **uncategorised** in the same transaction. Dishes are never deleted or hidden by it. |
| D4 | At most **50 categories** per outlet, so a menu's category list never needs paging. |
| D5 | Maximum price **Rs 10,000** (1,000,000 paise): API validation plus a PostgreSQL CHECK added `NOT VALID` (see below). |
| D6 | Exact stock counts are **private** to the vendor. The public sees only whether a dish can be ordered. |
| D7 | Image upload and `ImageStorage` are **deferred**. |
| D8 | Menu management uses migration **V11**. The deferred `users.role` CHECK takes a later version. |
| D9 | OpenAPI documentation is a **separate step** after M4. It is still on the roadmap. |
| D10 | Deletes use `DELETE …?version=N`. |

## Data model

```
outlets 1 ──< menu_categories            (outlet_id, ON DELETE RESTRICT)
outlets 1 ──< dishes                     (outlet_id, ON DELETE RESTRICT; V5)
menu_categories 0..1 ──< dishes          (outlet_id, category_id) → menu_categories (outlet_id, id), ON DELETE RESTRICT
```

Everything is owned through the outlet, and the outlet belongs to exactly one vendor (`outlets.vendor_user_id`).

### Migration V11 (`V11__create_menu_categories.sql`)

The migration only adds objects and one nullable column. It changes no existing row, and every existing dish stays
valid as an uncategorised dish.

| Object | Purpose |
|---|---|
| `menu_categories` table | `id` UUID, `outlet_id`, `name` VARCHAR(60), `display_order` 0–1000 (default 0), `version`, `created_at`, `updated_at` (≥ `created_at`). |
| `uk_menu_categories_outlet_id UNIQUE (outlet_id, id)` | Required as the target of the composite foreign key below. |
| `uk_menu_categories_outlet_name_lower` | Category names are unique per outlet, ignoring case. Also serves "categories of outlet X". |
| `dishes.category_id` UUID NULL | The dish's category. NULL means uncategorised. |
| `fk_dishes_category (outlet_id, category_id)` | **A dish can only reference a category of its own outlet.** The database enforces this even if a service had a bug. A NULL `category_id` is not checked. |
| `idx_dishes_outlet_category (outlet_id, category_id)` | Serves the category filter, clearing a deleted category from its dishes, and the foreign-key check when a category is deleted. |
| `ck_dishes_price_max CHECK (deleted_at IS NOT NULL OR price_paise <= 1000000) NOT VALID` | The price ceiling (D5) for every dish that is not soft-deleted. |

Categories are deleted for real rather than soft-deleted. Orders will store their own snapshots, so nothing needs a
deleted category's row.

### The price ceiling and existing rows (`NOT VALID`)

- **The migration cannot fail on existing data.** PostgreSQL does not scan existing rows when the constraint is added,
  and a database whose data was never inspected might contain a higher price.
- **The rule applies to every new and every updated row that is not soft-deleted**, whatever the update changes. An
  existing active dish priced above Rs 10,000 stays readable and listed (vendor and public), and:
  - **Soft deletion works without repricing** (`DELETE …/dishes/{id}` → 204): the updated row has `deleted_at` set, so
    the CHECK holds. The stored price is kept unchanged on the deleted row.
  - A full update (`PUT …/dishes/{id}`) must carry a valid price, so the API's own validation answers 400 first.
  - Availability or stock requests get **409 `PRICE_OUT_OF_RANGE`**: "change the price first".
- **What the relaxed rule allows.** At the database level a soft-deleted row is exempt, so it could be given any price
  by SQL. The API never changes a deleted dish (it is a 404), and never creates one deleted. Restoring a deleted dish
  (`deleted_at` back to NULL) is checked again, so an overpriced dish can never become active. Anything that later reads
  deleted dishes (reports, review history) must expect prices above Rs 10,000 on them; orders store their own price
  snapshots.
- **A fresh database still shows the constraint as "not validated"** (`pg_constraint.convalidated = false`), although no
  row violates it. A later migration can run `ALTER TABLE dishes VALIDATE CONSTRAINT ck_dishes_price_max` once a
  read-only check of each persistent database shows no active dish above the ceiling (deleted ones no longer matter):

  ```sql
  BEGIN READ ONLY;
  SELECT count(*) FROM dishes WHERE deleted_at IS NULL AND price_paise > 1000000;
  ROLLBACK;
  ```

The entity enforces the same range (`Dish.MAX_PRICE_PAISE`).

## Dish lifecycle

| State | Stored as | Vendor | Public |
|---|---|---|---|
| Can be ordered | `available = true`, stock NULL or > 0 | listed | listed, `available: true` |
| Switched off | `available = false` | listed | listed, `available: false` |
| Sold out | `available = true`, `stock_quantity = 0` | listed (stock 0) | listed, `available: false` |
| Deleted | `deleted_at` set | 404 | 404, never listed |
| Outlet suspended, or owner not ACTIVE | outlet / account status | still managed by the vendor | menu hidden: 404 or absent |

- **Public `available`** is `Dish.isAvailableForOrdering()`: switched on, and stock not tracked or above zero. The
  `available` filter uses the same rule in SQL (`DishSpecifications.availableForOrdering`).
- **The vendor sees both** the stored switch and the derived value (`available`, `stockQuantity`,
  `availableForOrdering`), so "switched off" and "sold out" can be told apart.
- **Availability and stock are independent.** Switching a dish off keeps its stock count, and stopping stock tracking
  (`stockQuantity: null`, stored as NULL, not 0) keeps the switch.
- **Deletion is soft and final.** The row stays, because reviews may reference it. The name becomes free for a new dish
  (partial unique index, V5), and any change to the deleted dish is a 404. There is no restore.
- **Whether the outlet is open right now** does not affect browsing. It matters for ordering in a later milestone.

## API

All paths are under `/api/v1`. Errors are RFC 9457 problem responses. 409 responses carry a stable `code`, and 400
validation errors list fields under `errors`.

### Vendor (`ROLE_VENDOR`, own outlet only)

The outlet is always resolved from the authenticated vendor, and no path or body carries an outlet id. Another vendor's
dish or category is answered exactly like a missing one (**404**), so its existence is not revealed.

| Method and path | Body or query | Result |
|---|---|---|
| `GET /vendor/outlet/categories` | | all categories, in menu order (display order, then name ignoring case, then id) |
| `POST /vendor/outlet/categories` | `{name, displayOrder?}` | 201; 409 `CATEGORY_NAME_TAKEN` / `CATEGORY_LIMIT_REACHED` |
| `PUT /vendor/outlet/categories/{id}` | `{version, name, displayOrder}` | 200; 409 `STALE_VERSION` / `CATEGORY_NAME_TAKEN` |
| `DELETE /vendor/outlet/categories/{id}?version=` | | 204; its dishes become uncategorised (and get a new version) |
| `GET /vendor/outlet/dishes` | `q, categoryId, available, sort, page, size` | current dishes (deleted excluded) |
| `GET /vendor/outlet/dishes/{id}` | | the dish |
| `POST /vendor/outlet/dishes` | `{name, description?, pricePaise, dietaryType, categoryId?, available?, stockQuantity?}` | 201; 409 `DISH_NAME_TAKEN`; 404 unknown category |
| `PUT /vendor/outlet/dishes/{id}` | `{version, name, description?, pricePaise, dietaryType, categoryId?}` | full replacement: an omitted description or category is cleared |
| `PUT /vendor/outlet/dishes/{id}/availability` | `{version, available}` | 200 |
| `PUT /vendor/outlet/dishes/{id}/stock` | `{version, stockQuantity}` (NULL or omitted stops tracking) | 200 |
| `DELETE /vendor/outlet/dishes/{id}?version=` | | 204 (soft deletion) |

- **Availability and stock have their own endpoints**, so editing a description never interferes with stock. This
  matters once orders start deducting stock.
- **A request that changes nothing writes nothing**, and the version stays the same.
- **Clients cannot set server-managed fields:** the outlet, ids, versions on create, timestamps, the deleted flag and
  `image_ref`.

Students and administrators get 403 on these endpoints, and anonymous callers get 401.

### Public (no authentication)

| Method and path | Result |
|---|---|
| `GET /outlets/{id}/categories` | the outlet's categories in menu order `[{id, name, displayOrder}]`; 404 if the outlet is unknown or not publicly visible |
| `GET /dishes` | paged search across all visible outlets |
| `GET /dishes/{id}` | one dish; 404 if unknown, deleted, or its outlet is not publicly visible |

**Visibility** is the same rule as outlet discovery: the outlet is ACTIVE and its owner's account is ACTIVE.

**Search filters** (all optional):

| Filter | Meaning |
|---|---|
| `outletId` | One outlet only. |
| `categoryId` | One category only. |
| `q` | Case-insensitive text in the name or description, up to 100 characters. Blank means no text filter. `%`, `_` and `\` match literally. |
| `dietaryType` | `VEG`, `NON_VEG` or `EGG`. |
| `available` | `true` for dishes that can be ordered now; `false` for those that cannot. |
| `minPricePaise`, `maxPricePaise` | Inclusive, 0 to 1,000,000; min must not exceed max. |
| `sort` | `NAME` (default), `PRICE_ASC` or `PRICE_DESC`. |
| `page`, `size` | As in every list endpoint: size 1–50, default 20. |

Every sort order ends with the name (ignoring case) and then the id, so pages are stable. Sorting is limited to this
fixed list rather than a client-chosen property name.

**Public dish response:** `{id, outletId, outletName, categoryId, categoryName, name, description, pricePaise,
dietaryType, available}`. The fields are listed explicitly in the code. There is no stock count, no separate on/off
switch, no version, no timestamps and nothing about the owner.

### Validation

| Field | Rule |
|---|---|
| Text fields | Stripped of leading and trailing Unicode whitespace before validation (`InputText`). A whitespace-only name is a 400. |
| Dish name | 1–120 characters. |
| Description | Up to 1000 characters. Blank is stored as NULL. |
| Category name | 1–60 characters. |
| `pricePaise` | Integer, 1–1,000,000. A JSON number with a fraction (`12.5`) is rejected, never truncated; this applies application-wide (`spring.jackson.deserialization.accept-float-as-int=false`). |
| `stockQuantity` | 0–100,000 or NULL. |
| `displayOrder` | 0–1000. |
| Query values | An unconvertible value (for example `sort=STOCK`) is a 400 with the fixed message "has an invalid value", never a framework message naming Java types. |

## Concurrency and transactions

Every change runs in one transaction, carries the version the client last saw, and is flushed inside the service.
Database rule violations are mapped to stable 409 codes there, never surfacing as a 500 at commit.

| Situation | Protection |
|---|---|
| Two edits with the same version | The version check, then JPA `@Version` on the write: exactly one wins, the other gets 409 `STALE_VERSION` (`MenuConcurrencyTest`). |
| Same dish or category name created at once | Unique indexes: exactly one 201, the rest 409. |
| The 50-category limit | Creating a category first locks the vendor's outlet row, so a second creation waits and then sees the first one's row. |
| Category deleted while a dish is moved into it | See below. |

When a category is deleted while a dish is being moved into it:
1. The delete locks the category row with an explicit `SELECT … FOR UPDATE` (native SQL).
2. Before writing the dish, the move (or a dish creation naming the category) locks the category with
   `SELECT … FOR KEY SHARE`, so it waits, without having locked the dish.
3. Once the delete commits, that lookup finds no row and the move gets 404, and nothing changes. (The foreign-key
   check stays as a backstop and is mapped to the same 404.)
4. If the move took its lock first, the delete waits for it to commit, then clears that dish's category as well.

Either way no dish is left pointing at a deleted category.

A rename or reorder of a category that is being deleted waits for the delete's lock; once the delete commits, the
update matches no row and gets 409 `STALE_VERSION`.

**Why native SQL for that lock.** JPA `PESSIMISTIC_WRITE` is rendered by Hibernate 6 as `FOR NO KEY UPDATE` on
PostgreSQL. That mode does **not** conflict with `FOR KEY SHARE`, so it would let the move through. A test caught this
during implementation.

The outlet lock for the category limit deliberately keeps `PESSIMISTIC_WRITE` (`FOR NO KEY UPDATE`). Two creations still
exclude each other, and inserting dishes into the same outlet is not blocked.

**Row locks taken by menu operations** (PostgreSQL modes; READ COMMITTED):

| Operation | Locks, in acquisition order |
|---|---|
| Create category | outlet `FOR NO KEY UPDATE` (explicit, JPA `PESSIMISTIC_WRITE`) → insert (its outlet foreign-key check is covered by the lock already held) |
| Rename / reorder category | category `FOR NO KEY UPDATE` (its `UPDATE`) |
| Delete category | category `FOR UPDATE` (explicit, native) → each dish in it `FOR NO KEY UPDATE` (bulk `UPDATE`) → delete of the category row |
| Create dish | if a category is given: that category `FOR KEY SHARE` (explicit, native) → insert of the new row (foreign-key checks: outlet `FOR KEY SHARE`, category already held) |
| Update dish | if the category changes to a category: that category `FOR KEY SHARE` (explicit, native) → dish `FOR NO KEY UPDATE` (its `UPDATE`) |
| Availability, stock, delete dish | dish `FOR NO KEY UPDATE` (its `UPDATE`) only |

Vendor onboarding (M3) uses users → vendor_applications → outlets, and no menu operation takes a lock on users or
vendor_applications. Within the menu, **every operation that locks a category does so before any dish row**, and
holds at most one category lock. Category deletes and dish moves therefore cannot form a lock cycle. Without the
explicit category lock, the move's only category lock would come from its foreign-key check, after the dish row, and
two deletes with two crossing moves (delete X waits for dish D, D's move to Y waits for delete Y, which waits for dish
E, whose move to X waits for delete X) deadlocked; `MenuConcurrencyTest` reproduces that interleaving.

**Deadlocks that still happen** (for example with a future code path that takes locks in another order) are answered
**409 `CONCURRENT_UPDATE`**: PostgreSQL rolled the transaction back, nothing changed, and the request can be retried
as is. Only SQLSTATE `40P01` gets this answer; any other locking or database failure keeps its previous handling.

**Note for the ordering milestones.** Vendors set stock as an absolute, version-checked value. When checkout starts
deducting stock (with a conditional `UPDATE … WHERE stock_quantity >= n`), that milestone must decide whether a deduction
also increments the dish's `version`:
- **If it does**, a vendor's stale stock edit is rejected with 409.
- **If it does not**, a vendor's absolute value can overwrite a concurrent deduction.

## Performance

- **A public page of dishes costs a fixed number of SQL statements:** the page query, which fetches the outlets in the
  same query; the count query; and one query for the names of the categories on the page. `MenuQueryCountTest` verifies
  this with Hibernate statistics.
- **Text search is not index-assisted.** `q` uses `lower(...) LIKE '%…%'` over the visible dishes, which is adequate
  for a campus-sized catalogue. A trigram index (`pg_trgm`) is the documented next step if search becomes slow. It needs
  a PostgreSQL extension and was therefore not added without a demonstrated need.

## Tests

All tests use the embedded throwaway PostgreSQL server, never a local database.

| Test class | Covers |
|---|---|
| `MenuSchemaConstraintsTest` | V11 rules in plain SQL, including the `NOT VALID` behaviour end to end on a separate database migrated V10 → V11. |
| `SchemaMappingCompatibilityTest`, `CatalogueTableMappingTest` | Exact columns and entity mappings; V11 applied; the ceiling constraint not validated. |
| `VendorMenuCategoryApiTest`, `VendorDishApiTest` | Lifecycle, validation, conflicts, filters, sorting, paging, and the pre-existing overpriced dish. |
| `MenuAuthorizationTest` | Cross-vendor isolation (404), role checks (403/401), suspended vendor. |
| `PublicMenuApiTest` | Anonymous access, visibility, response fields, derived availability, filters, wildcard escaping, stable paging, safe 400s. |
| `MenuQueryCountTest` | No N+1. |
| `MenuConcurrencyTest` | Version race, parallel same-name creation, category delete versus a dish move or creation (either order), category delete versus rename, the former two-delete/two-move deadlock, a genuine deadlock answered 409 `CONCURRENT_UPDATE`, the category limit under concurrency. |
| `DeadlockResponseTest` | Only SQLSTATE `40P01` becomes 409 `CONCURRENT_UPDATE`; other locking failures are not converted. |

## Not part of Milestone 4

- Stock reservation and deduction, cart, checkout, orders, payments.
- Image upload (`ImageStorage`) and serving images.
- Administrative menu moderation. Administrators can suspend the whole outlet.
- Ordering dishes within a category, restoring deleted dishes, bulk import.
- OpenAPI documentation (a separate step after M4).
