package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.support.AbstractMenuApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Dishes of the vendor's own outlet, over HTTP: lifecycle, validation, filters and conflicts. Embedded PostgreSQL only. */
class VendorDishApiTest extends AbstractMenuApiTest {

    private static Map<String, Object> versioned(long version, String field, Object value) {
        Map<String, Object> body = new HashMap<>();
        body.put("version", version);
        body.put(field, value);
        return body;
    }

    // ------------------------------------------------------------------ create

    @Test
    void createWithDefaults() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        JsonNode dish = dish(vendor.account(), "Masala Dosa", 8_050);

        assertThat(dish.path("name").asText()).isEqualTo("Masala Dosa");
        assertThat(dish.path("pricePaise").asLong()).isEqualTo(8_050);
        assertThat(dish.path("dietaryType").asText()).isEqualTo("VEG");
        assertThat(dish.path("available").asBoolean()).as("available by default").isTrue();
        assertThat(dish.path("stockQuantity").isNull()).as("stock untracked by default").isTrue();
        assertThat(dish.path("availableForOrdering").asBoolean()).isTrue();
        assertThat(dish.path("categoryId").isNull()).isTrue();
        assertThat(dish.path("version").asLong()).isZero();
        assertThat(jdbc.queryForObject("select outlet_id from dishes where id = ?", UUID.class, id(dish)))
                .as("the outlet comes from the authenticated vendor").isEqualTo(vendor.outletId());
    }

    @Test
    void createWithEveryOptionalField() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Mains", 0));
        Map<String, Object> body = dishBody("Chicken Biryani", 18_000);
        body.put("dietaryType", "NON_VEG");
        body.put("categoryId", category);
        body.put("available", false);
        body.put("stockQuantity", 12);

        JsonNode dish = dish(vendor.account(), body);

        assertThat(dish.path("categoryId").asText()).isEqualTo(category.toString());
        assertThat(dish.path("available").asBoolean()).isFalse();
        assertThat(dish.path("stockQuantity").asInt()).isEqualTo(12);
        assertThat(dish.path("availableForOrdering").asBoolean()).isFalse();
    }

    @Test
    void clientCannotChooseTheOutletOrOtherServerManagedFields() throws Exception {
        var admin = newAdmin();
        Vendor vendor = newVendor(admin);
        Vendor other = newVendor(admin);
        Map<String, Object> body = dishBody(uniqueName("Sneaky"), 1_000);
        body.put("outletId", other.outletId());
        body.put("id", UUID.randomUUID());
        body.put("version", 7);
        body.put("deletedAt", "2026-01-01T00:00:00Z");
        body.put("imageRef", "../../etc/passwd");

        UUID id = id(dish(vendor.account(), body));

        Map<String, Object> row = jdbc.queryForMap("select outlet_id, version, deleted_at, image_ref from dishes"
                + " where id = ?", id);
        assertThat(row.get("outlet_id")).isEqualTo(vendor.outletId());
        assertThat(row.get("version")).isEqualTo(0L);
        assertThat(row.get("deleted_at")).isNull();
        assertThat(row.get("image_ref")).isNull();
    }

    @Test
    void invalidDishesAreRejected() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        Map<String, Object> blank = dishBody("  　", 1_000);
        Map<String, Object> free = dishBody("Free", 0);
        Map<String, Object> tooExpensive = dishBody("Gold", Dish.MAX_PRICE_PAISE + 1);
        Map<String, Object> longName = dishBody("x".repeat(121), 1_000);
        Map<String, Object> noType = dishBody("Untyped", 1_000);
        noType.remove("dietaryType");
        Map<String, Object> noPrice = dishBody("Unpriced", 1_000);
        noPrice.remove("pricePaise");
        Map<String, Object> negativeStock = dishBody("Negative", 1_000);
        negativeStock.put("stockQuantity", -1);
        Map<String, Object> hugeStock = dishBody("Warehouse", 1_000);
        hugeStock.put("stockQuantity", Dish.MAX_STOCK_QUANTITY + 1);

        for (Map<String, Object> body : List.of(blank, free, tooExpensive, longName, noType, noPrice, negativeStock,
                hugeStock)) {
            createDish(vendor.account(), body).andExpect(status().isBadRequest());
        }
        createDish(vendor.account(), dishBody("Max", Dish.MAX_PRICE_PAISE)).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("select count(*) from dishes where outlet_id = ?", Long.class,
                vendor.outletId())).isOne();
    }

    @Test
    void fractionalPricesAndUnknownDietaryTypesAreRejectedNotCoerced() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String fraction = "{\"name\":\"Half paisa\",\"pricePaise\":1250.5,\"dietaryType\":\"VEG\"}";
        String vegan = "{\"name\":\"Vegan bowl\",\"pricePaise\":1250,\"dietaryType\":\"VEGAN\"}";

        for (String json : List.of(fraction, vegan)) {
            mvc.perform(bearer(post(DISHES), vendor.account()).contentType(MediaType.APPLICATION_JSON).content(json))
                    .andExpect(status().isBadRequest());
        }
        assertThat(jdbc.queryForObject("select count(*) from dishes where outlet_id = ?", Long.class,
                vendor.outletId())).as("12.5 must never become 12").isZero();
    }

    @Test
    void namesAreUniqueIgnoringCaseAndFreedByDeletion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID first = id(dish(vendor.account(), "Filter Coffee", 2_500));

        createDish(vendor.account(), dishBody("FILTER COFFEE", 3_000)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISH_NAME_TAKEN"));

        deleteAs(vendor.account(), DISH, 0, first).andExpect(status().isNoContent());
        createDish(vendor.account(), dishBody("Filter Coffee", 3_000)).andExpect(status().isCreated());
    }

    // ------------------------------------------------------------------ update

    @Test
    void updateReplacesTheDetails() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Tiffin", 0));
        Map<String, Object> created = dishBody("Idli", 3_000);
        created.put("categoryId", category);
        UUID id = id(dish(vendor.account(), created));

        Map<String, Object> replacement = dishUpdate(0, "Idli Vada", 4_500, null);
        replacement.remove("description");
        replacement.put("dietaryType", "EGG");
        JsonNode updated = body(putAs(vendor.account(), DISH, replacement, id).andExpect(status().isOk()).andReturn());

        assertThat(updated.path("name").asText()).isEqualTo("Idli Vada");
        assertThat(updated.path("pricePaise").asLong()).isEqualTo(4_500);
        assertThat(updated.path("dietaryType").asText()).isEqualTo("EGG");
        assertThat(updated.path("description").isNull()).as("PUT: omitted description is cleared").isTrue();
        assertThat(updated.path("categoryId").isNull()).as("PUT: omitted category = uncategorised").isTrue();
        assertThat(updated.path("version").asLong()).isOne();
    }

    @Test
    void updateDoesNotTouchAvailabilityOrStock() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        Map<String, Object> created = dishBody("Vada", 2_000);
        created.put("available", false);
        created.put("stockQuantity", 5);
        UUID id = id(dish(vendor.account(), created));

        putAs(vendor.account(), DISH, dishUpdate(0, "Medu Vada", 2_200, null), id).andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.stockQuantity").value(5));
    }

    @Test
    void anUpdateThatChangesNothingKeepsTheVersion() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(dish(vendor.account(), "Upma", 2_000));

        putAs(vendor.account(), DISH, dishUpdate(0, "Upma", 2_000, null), id).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0));
        putAs(vendor.account(), DISH + "/availability", versioned(0, "available", true), id)
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0));
        putAs(vendor.account(), DISH + "/stock", versioned(0, "stockQuantity", null), id)
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void staleVersionsAreRejected() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(dish(vendor.account(), "Pongal", 3_000));
        putAs(vendor.account(), DISH, dishUpdate(0, "Ven Pongal", 3_000, null), id).andExpect(status().isOk());

        putAs(vendor.account(), DISH, dishUpdate(0, "Sakkarai Pongal", 3_000, null), id)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE_VERSION"));
        putAs(vendor.account(), DISH + "/availability", versioned(0, "available", false), id)
                .andExpect(status().isConflict());
        putAs(vendor.account(), DISH + "/stock", versioned(0, "stockQuantity", 3), id)
                .andExpect(status().isConflict());
        deleteAs(vendor.account(), DISH, 0, id).andExpect(status().isConflict());
        assertThat(dishVersion(id)).isOne();
    }

    @Test
    void renamingToAnotherDishsNameIsAConflict() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        dish(vendor.account(), "Lassi", 4_000);
        UUID id = id(dish(vendor.account(), "Buttermilk", 2_000));

        putAs(vendor.account(), DISH, dishUpdate(0, "LASSI", 2_000, null), id).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISH_NAME_TAKEN"));
    }

    @Test
    void anUnknownCategoryIsNotFound() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        Map<String, Object> body = dishBody("Lost", 1_000);
        body.put("categoryId", UUID.randomUUID());
        createDish(vendor.account(), body).andExpect(status().isNotFound());

        UUID id = id(dish(vendor.account(), "Found", 1_000));
        putAs(vendor.account(), DISH, dishUpdate(0, "Found", 1_000, UUID.randomUUID()), id)
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ availability and stock

    @Test
    void availabilityAndStockAreIndependentAndDeriveWhatStudentsSee() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(dish(vendor.account(), "Samosa", 1_500));

        putAs(vendor.account(), DISH + "/stock", versioned(0, "stockQuantity", 0), id).andExpect(status().isOk())
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.stockQuantity").value(0))
                .andExpect(jsonPath("$.availableForOrdering").value(false)); // sold out

        putAs(vendor.account(), DISH + "/stock", versioned(1, "stockQuantity", 20), id).andExpect(status().isOk())
                .andExpect(jsonPath("$.availableForOrdering").value(true));

        putAs(vendor.account(), DISH + "/availability", versioned(2, "available", false), id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").value(20)) // switching off keeps the stock count
                .andExpect(jsonPath("$.availableForOrdering").value(false));

        putAs(vendor.account(), DISH + "/stock", versioned(3, "stockQuantity", null), id).andExpect(status().isOk())
                .andExpect(jsonPath("$.stockQuantity").doesNotExist())
                .andExpect(jsonPath("$.available").value(false)); // stopping tracking keeps the switch
        assertThat(jdbc.queryForObject("select stock_quantity from dishes where id = ?", Integer.class, id))
                .as("untracked is NULL, not 0").isNull();
    }

    @Test
    void invalidAvailabilityAndStockRequestsAreRejected() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(dish(vendor.account(), "Kachori", 1_500));

        putAs(vendor.account(), DISH + "/availability", Map.of("version", 0), id).andExpect(status().isBadRequest());
        putAs(vendor.account(), DISH + "/stock", versioned(0, "stockQuantity", -1), id)
                .andExpect(status().isBadRequest());
        putAs(vendor.account(), DISH + "/stock", versioned(0, "stockQuantity", Dish.MAX_STOCK_QUANTITY + 1), id)
                .andExpect(status().isBadRequest());
        putAs(vendor.account(), DISH + "/stock", Map.of("stockQuantity", 3), id).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ deletion

    @Test
    void aDeletedDishIsGoneForTheVendor() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = id(dish(vendor.account(), "Cutlet", 2_000));

        deleteAs(vendor.account(), DISH, 0, id).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select deleted_at is not null from dishes where id = ?", Boolean.class, id))
                .as("soft deletion keeps the row").isTrue();
        getAs(vendor.account(), DISH, id).andExpect(status().isNotFound());
        putAs(vendor.account(), DISH, dishUpdate(1, "Cutlet", 2_000, null), id).andExpect(status().isNotFound());
        putAs(vendor.account(), DISH + "/availability", versioned(1, "available", true), id)
                .andExpect(status().isNotFound());
        deleteAs(vendor.account(), DISH, 1, id).andExpect(status().isNotFound());
        getAs(vendor.account(), DISHES).andExpect(jsonPath("$.totalItems").value(0));
    }

    // ------------------------------------------------------------------ listing

    @Test
    void listFiltersSortsAndPages() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID drinks = id(category(vendor.account(), "Drinks", 0));
        Map<String, Object> tea = dishBody("Masala Tea", 1_500);
        tea.put("categoryId", drinks);
        dish(vendor.account(), tea);
        Map<String, Object> soldOut = dishBody("Cold Coffee", 6_000);
        soldOut.put("categoryId", drinks);
        soldOut.put("stockQuantity", 0);
        dish(vendor.account(), soldOut);
        dish(vendor.account(), "aloo Paratha", 5_000);
        dish(vendor.account(), "100% Juice", 4_000);

        getAs(vendor.account(), DISHES).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].name").value(contains("100% Juice", "aloo Paratha", "Cold Coffee",
                        "Masala Tea")));
        mvc.perform(bearer(get(DISHES).param("sort", "PRICE_DESC"), vendor.account()))
                .andExpect(jsonPath("$.items[*].pricePaise").value(contains(6_000, 5_000, 4_000, 1_500)));
        mvc.perform(bearer(get(DISHES).param("categoryId", drinks.toString()), vendor.account()))
                .andExpect(jsonPath("$.items[*].name").value(containsInAnyOrder("Cold Coffee", "Masala Tea")));
        mvc.perform(bearer(get(DISHES).param("available", "false"), vendor.account()))
                .andExpect(jsonPath("$.items[*].name").value(contains("Cold Coffee")));
        // "%" is matched literally, not as a wildcard that would match every dish
        mvc.perform(bearer(get(DISHES).param("q", "%"), vendor.account()))
                .andExpect(jsonPath("$.items[*].name").value(contains("100% Juice")));
        mvc.perform(bearer(get(DISHES).param("q", "PARATHA"), vendor.account()))
                .andExpect(jsonPath("$.items[*].name").value(contains("aloo Paratha")));
        mvc.perform(bearer(get(DISHES).param("size", "3").param("page", "1"), vendor.account()))
                .andExpect(jsonPath("$.items[*].name").value(contains("Masala Tea")))
                .andExpect(jsonPath("$.totalItems").value(4))
                .andExpect(jsonPath("$.totalPages").value(2));
        mvc.perform(bearer(get(DISHES).param("size", "51"), vendor.account())).andExpect(status().isBadRequest());
        mvc.perform(bearer(get(DISHES).param("sort", "STOCK"), vendor.account())).andExpect(status().isBadRequest());
    }

    // ------------------------------------------------------------------ pre-existing overpriced dish (D5, NOT VALID)

    @Test
    void aPreExistingDishAboveThePriceCeilingMustBeRepricedBeforeOtherChanges() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = insertLegacyDish(vendor.outletId(), uniqueName("Banquet"), 5_000_000L);

        // Any change other than a valid price is refused by the database rule: a clear 409, not a 500.
        putAs(vendor.account(), DISH + "/availability", versioned(0, "available", false), id)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PRICE_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("ck_dishes"))));
        // A full update must carry a valid price, so the API's own validation applies first.
        putAs(vendor.account(), DISH, dishUpdate(0, "Banquet", 5_000_000L, null), id)
                .andExpect(status().isBadRequest());

        putAs(vendor.account(), DISH, dishUpdate(0, "Banquet for ten", 900_000L, null), id)
                .andExpect(status().isOk()).andExpect(jsonPath("$.pricePaise").value(900_000));
        putAs(vendor.account(), DISH + "/availability", versioned(1, "available", false), id)
                .andExpect(status().isOk());
    }

    @Test
    void aStockChangeToAPreExistingDishAboveThePriceCeilingIsRefusedCleanly() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = insertLegacyDish(vendor.outletId(), uniqueName("Banquet"), 5_000_000L);

        putAs(vendor.account(), DISH + "/stock", versioned(0, "stockQuantity", 5), id)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PRICE_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("ck_dishes"))));
        assertThat(jdbc.queryForMap("select stock_quantity, version from dishes where id = ?", id))
                .containsEntry("stock_quantity", null).containsEntry("version", 0L);
    }

    /** A pre-existing overpriced dish stays readable by its vendor, at its stored price (public: PublicMenuApiTest). */
    @Test
    void aPreExistingDishAboveThePriceCeilingStaysReadable() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID id = insertLegacyDish(vendor.outletId(), uniqueName("Banquet"), 5_000_000L);

        getAs(vendor.account(), DISH, id).andExpect(status().isOk())
                .andExpect(jsonPath("$.pricePaise").value(5_000_000));
        getAs(vendor.account(), DISHES).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].pricePaise").value(5_000_000));
    }

    /**
     * Review finding M1: the vendor can soft-delete a pre-existing overpriced dish without repricing it. The ceiling
     * CHECK exempts deleted rows; the stored price is kept, and the dish is gone for the vendor.
     */
    @Test
    void aPreExistingDishAboveThePriceCeilingCanBeSoftDeletedWithoutRepricing() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String name = uniqueName("Banquet");
        UUID id = insertLegacyDish(vendor.outletId(), name, 5_000_000L);

        deleteAs(vendor.account(), DISH, 0, id).andExpect(status().isNoContent());

        Map<String, Object> row = jdbc.queryForMap("select deleted_at, price_paise, version from dishes where id = ?", id);
        assertThat(row.get("deleted_at")).as("soft-deleted").isNotNull();
        assertThat(row).containsEntry("price_paise", 5_000_000L).containsEntry("version", 1L);
        getAs(vendor.account(), DISH, id).andExpect(status().isNotFound());
        // The name is free again, and a new dish under it is still bound by the ceiling.
        createDish(vendor.account(), dishBody(name, 5_000_000L)).andExpect(status().isBadRequest());
        createDish(vendor.account(), dishBody(name, Dish.MAX_PRICE_PAISE)).andExpect(status().isCreated());
    }
}
