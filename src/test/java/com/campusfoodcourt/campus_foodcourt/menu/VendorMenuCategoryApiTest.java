package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.support.AbstractMenuApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Menu categories of the vendor's own outlet, over HTTP. Embedded PostgreSQL only. */
class VendorMenuCategoryApiTest extends AbstractMenuApiTest {

    private static Map<String, Object> update(long version, String name, Integer displayOrder) {
        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put("name", name);
        body.put("displayOrder", displayOrder);
        return body;
    }

    @Test
    void createdCategoriesAreListedInMenuOrder() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        category(vendor.account(), "Desserts", 20);
        JsonNode drinks = category(vendor.account(), "drinks", 10);
        category(vendor.account(), "Beverages", 10);
        JsonNode defaulted = body(createCategory(vendor.account(), "Specials", null).andExpect(status().isCreated())
                .andReturn());

        assertThat(drinks.path("version").asLong()).isZero();
        assertThat(defaulted.path("displayOrder").asInt()).as("display order defaults to 0").isZero();
        // display order first, then name ignoring case
        getAs(vendor.account(), CATEGORIES).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name").value(org.hamcrest.Matchers.contains(
                        "Specials", "Beverages", "drinks", "Desserts")));
    }

    @Test
    void namesAreUniqueIgnoringCaseWithinAnOutletOnly() throws Exception {
        var admin = newAdmin();
        Vendor vendor = newVendor(admin);
        Vendor other = newVendor(admin);
        category(vendor.account(), "Beverages", 0);

        createCategory(vendor.account(), "BEVERAGES", 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NAME_TAKEN"));
        createCategory(other.account(), "Beverages", 0).andExpect(status().isCreated());
    }

    @Test
    void invalidCategoriesAreRejected() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        createCategory(vendor.account(), "", 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").exists());
        // only Unicode whitespace (no-break space, ideographic space)
        createCategory(vendor.account(), " 　", 0).andExpect(status().isBadRequest());
        createCategory(vendor.account(), "x".repeat(61), 0).andExpect(status().isBadRequest());
        createCategory(vendor.account(), "Negative", -1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.displayOrder").exists());
        createCategory(vendor.account(), "Huge", 1001).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("select count(*) from menu_categories where outlet_id = ?", Long.class,
                vendor.outletId())).isZero();
    }

    @Test
    void namesAreStoredWithoutSurroundingWhitespace() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        JsonNode created = category(vendor.account(), "　 Chaat  ", 0);
        assertThat(created.path("name").asText()).isEqualTo("Chaat");
    }

    @Test
    void updateRenamesAndReordersWithTheCurrentVersion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(category(vendor.account(), "Snacks", 5));

        JsonNode updated = body(putAs(vendor.account(), CATEGORY, update(0, "Light Bites", 1), id)
                .andExpect(status().isOk()).andReturn());
        assertThat(updated.path("name").asText()).isEqualTo("Light Bites");
        assertThat(updated.path("displayOrder").asInt()).isOne();
        assertThat(updated.path("version").asLong()).isOne();

        putAs(vendor.account(), CATEGORY, update(0, "Stale", 1), id).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));
        putAs(vendor.account(), CATEGORY, update(1, "Light Bites", null), id).andExpect(status().isBadRequest());
    }

    @Test
    void anUpdateThatChangesNothingKeepsTheVersion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(category(vendor.account(), "Rice", 3));

        putAs(vendor.account(), CATEGORY, update(0, "Rice", 3), id).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void renamingToAnotherCategorysNameIsAConflict() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        category(vendor.account(), "Curries", 0);
        UUID id = id(category(vendor.account(), "Breads", 0));

        putAs(vendor.account(), CATEGORY, update(0, "curries", 0), id).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_NAME_TAKEN"));
    }

    @Test
    void deletingACategoryUncategorisesItsDishesButKeepsThem() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Combos", 0));
        Map<String, Object> body = dishBody(uniqueName("Combo"), 12_000);
        body.put("categoryId", category);
        UUID current = id(dish(vendor.account(), body));
        body.put("name", uniqueName("Old combo"));
        UUID deleted = id(dish(vendor.account(), body));
        deleteAs(vendor.account(), DISH, 0, deleted).andExpect(status().isNoContent());

        deleteAs(vendor.account(), CATEGORY, 0, category).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select count(*) from menu_categories where id = ?", Long.class, category))
                .isZero();
        assertThat(dishCategory(current)).as("the dish still exists, uncategorised").isNull();
        assertThat(dishCategory(deleted)).as("soft-deleted dishes release the category too").isNull();
        assertThat(dishVersion(current)).as("the dish changed, so its version moved on").isOne();
        getAs(vendor.account(), DISH, current).andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryId").doesNotExist());
    }

    @Test
    void deleteNeedsTheCurrentVersion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(category(vendor.account(), "Soups", 0));
        putAs(vendor.account(), CATEGORY, update(0, "Soups", 4), id).andExpect(status().isOk());

        deleteAs(vendor.account(), CATEGORY, 0, id).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_VERSION"));
        mvc.perform(bearer(delete(CATEGORY, id), vendor.account())).andExpect(status().isBadRequest());
        deleteAs(vendor.account(), CATEGORY, 1, id).andExpect(status().isNoContent());
        deleteAs(vendor.account(), CATEGORY, 1, id).andExpect(status().isNotFound());
    }

    @Test
    void aDeletedCategorysNameCanBeReused() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(category(vendor.account(), "Seasonal", 0));
        deleteAs(vendor.account(), CATEGORY, 0, id).andExpect(status().isNoContent());

        createCategory(vendor.account(), "Seasonal", 0).andExpect(status().isCreated());
    }

    @Test
    void anOutletHasAtMostFiftyCategories() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        for (int i = 0; i < MenuCategory.MAX_PER_OUTLET; i++) {
            createCategory(vendor.account(), "Section " + i, 0).andExpect(status().isCreated());
        }

        createCategory(vendor.account(), "One too many", 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_LIMIT_REACHED"));
        assertThat(jdbc.queryForObject("select count(*) from menu_categories where outlet_id = ?", Long.class,
                vendor.outletId())).isEqualTo(MenuCategory.MAX_PER_OUTLET);
    }
}
