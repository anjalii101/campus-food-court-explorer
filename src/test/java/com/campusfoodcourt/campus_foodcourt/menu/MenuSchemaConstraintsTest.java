package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.support.AbstractCatalogIntegrationTest;
import com.campusfoodcourt.campus_foodcourt.support.TestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Database-level rules of migration V11 (menu categories and the dish price ceiling), exercised with plain SQL so they
 * are proven independently of the application code. Embedded PostgreSQL only.
 */
class MenuSchemaConstraintsTest extends AbstractCatalogIntegrationTest {

    private UUID insertCategory(UUID outletId, String name, int displayOrder) {
        return jdbc.queryForObject("insert into menu_categories (id, outlet_id, name, display_order, created_at,"
                        + " updated_at) values (gen_random_uuid(), ?, ?, ?, now(), now()) returning id",
                UUID.class, outletId, name, displayOrder);
    }

    private UUID insertCategory(UUID outletId) {
        return insertCategory(outletId, unique("Category"), 0);
    }

    private int setCategory(UUID dishId, UUID categoryId) {
        return jdbc.update("update dishes set category_id = ? where id = ?", categoryId, dishId);
    }

    // ------------------------------------------------------------------ dish -> category

    @Test
    void dishCanUseACategoryOfItsOwnOutletOrNone() {
        UUID outlet = insertOutlet();
        UUID category = insertCategory(outlet);
        UUID dish = insertDish(outlet, unique("Dosa"));

        assertThat(setCategory(dish, category)).isOne();
        assertThat(setCategory(dish, null)).as("uncategorised is valid").isOne();
    }

    @Test
    void dishCannotUseAnotherOutletsCategory() {
        // The composite foreign key (outlet_id, category_id) makes cross-vendor references impossible in the database,
        // even if a service bug passed another outlet's category id.
        UUID mine = insertOutlet();
        UUID theirs = insertOutlet();
        UUID theirCategory = insertCategory(theirs);
        UUID dish = insertDish(mine, unique("Dosa"));

        assertViolates(FOREIGN_KEY_VIOLATION, "fk_dishes_category", () -> setCategory(dish, theirCategory));
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_dishes_category", () -> setCategory(dish, UUID.randomUUID()));
    }

    @Test
    void categoryStillReferencedByADishCannotBeDeletedEvenBySoftDeletedOnes() {
        UUID outlet = insertOutlet();
        UUID category = insertCategory(outlet);
        UUID dish = insertDish(outlet, unique("Dosa"));
        setCategory(dish, category);
        jdbc.update("update dishes set deleted_at = now() where id = ?", dish);

        // ON DELETE RESTRICT: the service clears category_id first (also on soft-deleted dishes), never the database.
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_dishes_category",
                () -> jdbc.update("delete from menu_categories where id = ?", category));

        setCategory(dish, null);
        assertThat(jdbc.update("delete from menu_categories where id = ?", category)).isOne();
    }

    // ------------------------------------------------------------------ categories

    @Test
    void categoryNamesAreUniqueIgnoringCasePerOutlet() {
        UUID outlet = insertOutlet();
        UUID other = insertOutlet();
        String name = unique("Beverages");
        insertCategory(outlet, name, 0);

        assertViolates(UNIQUE_VIOLATION, "uk_menu_categories_outlet_name_lower",
                () -> insertCategory(outlet, name.toUpperCase(), 1));
        assertThatCode(() -> insertCategory(other, name, 0)).as("another outlet may use the same name")
                .doesNotThrowAnyException();
    }

    @Test
    void categoryNeedsAnExistingOutlet() {
        assertViolates(FOREIGN_KEY_VIOLATION, "fk_menu_categories_outlet",
                () -> insertCategory(UUID.randomUUID(), unique("Orphan"), 0));
    }

    @Test
    void displayOrderIsBetweenZeroAndOneThousand() {
        UUID outlet = insertOutlet();
        assertViolates(CHECK_VIOLATION, "ck_menu_categories_display_order",
                () -> insertCategory(outlet, unique("Negative"), -1));
        assertViolates(CHECK_VIOLATION, "ck_menu_categories_display_order",
                () -> insertCategory(outlet, unique("Huge"), 1001));
        assertThatCode(() -> insertCategory(outlet, unique("Max"), 1000)).doesNotThrowAnyException();
    }

    @Test
    void categoryNameIsLimitedAndRequired() {
        UUID outlet = insertOutlet();
        assertViolates(STRING_TOO_LONG, null, () -> insertCategory(outlet, "x".repeat(61), 0));
        assertViolates(NOT_NULL_VIOLATION, null, () -> insertCategory(outlet, null, 0));
    }

    @Test
    void categoryUpdatedAtCannotPrecedeCreatedAt() {
        UUID category = insertCategory(insertOutlet());
        assertViolates(CHECK_VIOLATION, "ck_menu_categories_updated_after_created", () -> jdbc.update(
                "update menu_categories set updated_at = created_at - interval '1 second' where id = ?", category));
    }

    // ------------------------------------------------------------------ price ceiling

    @Test
    void newAndUpdatedDishesCannotExceedTheCeiling() {
        UUID outlet = insertOutlet();
        UUID dish = insertDish(outlet, unique("Thali"));

        assertThat(jdbc.update("update dishes set price_paise = 1000000 where id = ?", dish)).isOne();
        assertViolates(CHECK_VIOLATION, "ck_dishes_price_max",
                () -> jdbc.update("update dishes set price_paise = 1000001 where id = ?", dish));
        assertViolates(CHECK_VIOLATION, "ck_dishes_price_max", () -> jdbc.update("insert into dishes (id, outlet_id,"
                + " name, price_paise, dietary_type, created_at, updated_at) values (gen_random_uuid(), ?, ?, 1000001,"
                + " 'VEG', now(), now())", outlet, unique("Feast")));
    }

    /**
     * The ceiling binds every dish that is not soft-deleted, and only those: a deleted row is exempt, but it can never
     * become active again with a price above the ceiling.
     */
    @Test
    void theCeilingAppliesToActiveDishesOnly() {
        String definition = jdbc.queryForObject("select pg_get_constraintdef(oid) from pg_constraint"
                + " where conrelid = 'dishes'::regclass and conname = 'ck_dishes_price_max'", String.class);
        assertThat(definition).contains("deleted_at IS NOT NULL").contains("price_paise <= 1000000")
                .endsWith("NOT VALID");

        UUID outlet = insertOutlet();
        UUID dish = insertDish(outlet, unique("Platter"));
        assertThat(jdbc.update("update dishes set deleted_at = now(), updated_at = now() where id = ?", dish)).isOne();
        assertThat(jdbc.update("update dishes set price_paise = 2000000 where id = ?", dish))
                .as("a soft-deleted row is exempt").isOne();
        assertViolates(CHECK_VIOLATION, "ck_dishes_price_max",
                () -> jdbc.update("update dishes set deleted_at = null where id = ?", dish));

        assertViolates(CHECK_VIOLATION, "ck_dishes_price_max", () -> jdbc.update("insert into dishes (id, outlet_id,"
                + " name, price_paise, dietary_type, deleted_at, created_at, updated_at) values (gen_random_uuid(), ?,"
                + " ?, 1000001, 'VEG', null, now(), now())", outlet, unique("Active feast")));
    }

    /**
     * The approved NOT VALID behaviour, end to end on a separate throwaway database: a dish priced above the ceiling
     * that existed before V11 does not stop the migration and stays readable. As long as it is active, it cannot be
     * updated (whatever the UPDATE changes) until its price is brought within the ceiling; it can, however, be
     * soft-deleted as it is.
     */
    @Test
    void preExistingOverpricedDishSurvivesTheMigrationButMustBeRepricedBeforeAnyOtherUpdate() {
        DataSource database = TestDatabase.createEmptyDatabase("cfc_price_ceiling");
        JdbcTemplate db = new JdbcTemplate(database);
        flyway(database).target("10").load().migrate();

        long vendor = db.queryForObject("insert into users (name, email, password, role) values ('Legacy',"
                + " 'legacy@campus.test', 'not-a-real-hash', 'ROLE_VENDOR') returning id", Long.class);
        UUID outlet = db.queryForObject("insert into outlets (id, vendor_user_id, name, location, status, created_at,"
                + " updated_at) values (gen_random_uuid(), ?, 'Legacy Outlet', 'North Block', 'ACTIVE', now(), now())"
                + " returning id", UUID.class, vendor);
        UUID dish = db.queryForObject("insert into dishes (id, outlet_id, name, price_paise, dietary_type,"
                + " created_at, updated_at) values (gen_random_uuid(), ?, 'Banquet', 5000000, 'VEG', now(), now())"
                + " returning id", UUID.class, outlet);
        UUID retired = db.queryForObject("insert into dishes (id, outlet_id, name, price_paise, dietary_type,"
                + " created_at, updated_at) values (gen_random_uuid(), ?, 'Grand Feast', 7500000, 'VEG', now(), now())"
                + " returning id", UUID.class, outlet);

        assertThat(flyway(database).load().migrate().success).as("V11 does not scan existing rows").isTrue();
        assertThat(db.queryForObject("select price_paise from dishes where id = ?", Long.class, dish))
                .isEqualTo(5_000_000L);

        assertViolates(CHECK_VIOLATION, "ck_dishes_price_max",
                () -> db.update("update dishes set description = 'Feeds ten' where id = ?", dish));
        assertThat(db.update("update dishes set price_paise = 900000, description = 'Feeds ten' where id = ?", dish))
                .as("bringing the price within the ceiling makes the row updatable again").isOne();

        assertThat(db.update("update dishes set deleted_at = now(), updated_at = now(), version = version + 1"
                + " where id = ?", retired)).as("soft deletion needs no repricing").isOne();
        assertThat(db.queryForObject("select price_paise from dishes where id = ?", Long.class, retired))
                .isEqualTo(7_500_000L);
        assertViolates(CHECK_VIOLATION, "ck_dishes_price_max",
                () -> db.update("update dishes set deleted_at = null where id = ?", retired));
        assertThat(db.queryForObject("select count(*) from dishes where deleted_at is null and price_paise > 1000000",
                Long.class)).as("the documented pre-VALIDATE check now passes").isZero();
    }

    private static org.flywaydb.core.api.configuration.FluentConfiguration flyway(DataSource database) {
        return Flyway.configure().dataSource(database).locations("classpath:db/migration").cleanDisabled(true);
    }
}
