package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.support.AbstractMenuApiTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Public menu browsing and dish search, without authentication. The shared test database holds dishes of many tests,
 * so every assertion is scoped to this test's own outlet or to unique names. Embedded PostgreSQL only.
 */
class PublicMenuApiTest extends AbstractMenuApiTest {

    private static final String SEARCH = "/api/v1/dishes";

    private MvcResult search(Map<String, String> params) throws Exception {
        var request = get(SEARCH);
        params.forEach(request::param);
        return mvc.perform(request).andReturn();
    }

    private JsonNode searchOk(Map<String, String> params) throws Exception {
        MvcResult result = search(params);
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(200);
        return body(result);
    }

    // ------------------------------------------------------------------ access and response shape

    @Test
    void anyoneCanBrowseWithoutSigningIn() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID category = id(category(vendor.account(), "Breakfast", 0));
        Map<String, Object> body = dishBody("Poha", 2_500);
        body.put("categoryId", category);
        UUID dish = id(dish(vendor.account(), body));

        anonymousGet("/api/v1/outlets/{id}/categories", vendor.outletId()).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Breakfast"));
        anonymousGet(SEARCH + "?outletId={id}", vendor.outletId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(dish.toString()));
        anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isOk())
                .andExpect(jsonPath("$.categoryName").value("Breakfast"));
    }

    @Test
    void publicResponsesExposeOnlyTheAllowedFields() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        Map<String, Object> body = dishBody("Pav Bhaji", 7_000);
        body.put("stockQuantity", 9);
        UUID dish = id(dish(vendor.account(), body));
        UUID category = id(category(vendor.account(), "Street Food", 2));

        JsonNode single = body(anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isOk()).andReturn());
        assertThat(fieldNames(single)).isEqualTo(new TreeSet<>(Set.of("id", "outletId", "outletName", "categoryId",
                "categoryName", "name", "description", "pricePaise", "dietaryType", "available")));
        assertThat(single.path("outletId").asText()).isEqualTo(vendor.outletId().toString());
        assertThat(single.path("available").asBoolean()).isTrue();
        assertThat(single.toString()).as("exact stock stays private").doesNotContain("stock").doesNotContain("\"9\"");

        JsonNode categories = body(anonymousGet("/api/v1/outlets/{id}/categories", vendor.outletId()).andReturn());
        assertThat(fieldNames(categories.get(0))).isEqualTo(new TreeSet<>(Set.of("id", "name", "displayOrder")));
        assertThat(categories.get(0).path("id").asText()).isEqualTo(category.toString());
    }

    // ------------------------------------------------------------------ visibility

    @Test
    void deletedDishesAreNeverVisible() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID dish = id(dish(vendor.account(), "Old Special", 3_000));
        deleteAs(vendor.account(), DISH, 0, dish).andExpect(status().isNoContent());

        anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isNotFound());
        assertThat(searchOk(Map.of("outletId", vendor.outletId().toString())).path("totalItems").asLong()).isZero();
    }

    @Test
    void aSuspendedOutletsMenuIsHidden() throws Exception {
        var admin = newAdmin();
        Vendor vendor = newVendor(admin);
        UUID dish = id(dish(vendor.account(), "Hidden Thali", 9_000));
        category(vendor.account(), "Hidden", 0);

        suspendOutlet(admin, vendor.outletId());

        anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isNotFound());
        anonymousGet("/api/v1/outlets/{id}/categories", vendor.outletId()).andExpect(status().isNotFound());
        assertThat(searchOk(Map.of("outletId", vendor.outletId().toString())).path("totalItems").asLong()).isZero();
        // The vendor still manages the menu of a suspended outlet (as with the outlet itself in M3).
        getAs(vendor.account(), DISH, dish).andExpect(status().isOk());
    }

    /**
     * Review finding M1, public side: a pre-existing dish above the price ceiling stays publicly readable at its stored
     * price, and disappears from public browsing once the vendor soft-deletes it (no repricing needed).
     */
    @Test
    void aPreExistingOverpricedDishIsPubliclyReadableUntilSoftDeleted() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID dish = insertLegacyDish(vendor.outletId(), uniqueName("Banquet"), 5_000_000L);

        anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isOk())
                .andExpect(jsonPath("$.pricePaise").value(5_000_000));
        anonymousGet(SEARCH + "?outletId={id}", vendor.outletId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(dish.toString()));

        deleteAs(vendor.account(), DISH, 0, dish).andExpect(status().isNoContent());

        anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isNotFound());
        anonymousGet(SEARCH + "?outletId={id}", vendor.outletId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").value(empty()));
    }

    @Test
    void anInactiveOwnersMenuIsHidden() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID dish = id(dish(vendor.account(), "Orphan Dosa", 4_000));

        setStatus(vendor.id(), AccountStatus.SUSPENDED);

        anonymousGet("/api/v1/dishes/{id}", dish).andExpect(status().isNotFound());
        anonymousGet("/api/v1/outlets/{id}/categories", vendor.outletId()).andExpect(status().isNotFound());
        assertThat(searchOk(Map.of("outletId", vendor.outletId().toString())).path("totalItems").asLong()).isZero();
    }

    @Test
    void unknownIdsAreNotFound() throws Exception {
        anonymousGet("/api/v1/dishes/{id}", UUID.randomUUID()).andExpect(status().isNotFound());
        anonymousGet("/api/v1/outlets/{id}/categories", UUID.randomUUID()).andExpect(status().isNotFound());
        anonymousGet("/api/v1/dishes/{id}", "not-a-uuid").andExpect(status().isBadRequest());
    }

    @Test
    void unavailableDishesAreListedButMarkedUnavailable() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        Map<String, Object> soldOut = dishBody("Sold Out Cake", 5_000);
        soldOut.put("stockQuantity", 0);
        UUID soldOutId = id(dish(vendor.account(), soldOut));
        Map<String, Object> off = dishBody("Switched Off Shake", 6_000);
        off.put("available", false);
        UUID offId = id(dish(vendor.account(), off));
        UUID onId = id(dish(vendor.account(), "Plain Shake", 4_000));
        String outlet = vendor.outletId().toString();

        anonymousGet("/api/v1/dishes/{id}", soldOutId).andExpect(jsonPath("$.available").value(false));
        anonymousGet("/api/v1/dishes/{id}", offId).andExpect(jsonPath("$.available").value(false));
        assertThat(searchOk(Map.of("outletId", outlet)).path("totalItems").asLong()).isEqualTo(3);
        assertThat(searchOk(Map.of("outletId", outlet, "available", "true")).path("items").findValuesAsText("id"))
                .containsExactly(onId.toString());
        assertThat(searchOk(Map.of("outletId", outlet, "available", "false")).path("items").findValuesAsText("id"))
                .containsExactlyInAnyOrder(soldOutId.toString(), offId.toString());
    }

    // ------------------------------------------------------------------ filters and sorting

    @Test
    void searchFiltersCombine() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String tag = UUID.randomUUID().toString().substring(0, 8);
        UUID mains = id(category(vendor.account(), "Mains", 0));
        Map<String, Object> paneer = dishBody("Paneer Tikka " + tag, 16_000);
        paneer.put("categoryId", mains);
        dish(vendor.account(), paneer);
        Map<String, Object> chicken = dishBody("Chicken Tikka " + tag, 22_000);
        chicken.put("categoryId", mains);
        chicken.put("dietaryType", "NON_VEG");
        dish(vendor.account(), chicken);
        Map<String, Object> omelette = dishBody("Omelette " + tag, 5_000);
        omelette.put("dietaryType", "EGG");
        omelette.put("description", "Masala TIKKA style");
        dish(vendor.account(), omelette);

        assertThat(names(searchOk(Map.of("q", "tikka " + tag)))).containsExactly("Chicken Tikka " + tag,
                "Paneer Tikka " + tag);
        assertThat(names(searchOk(Map.of("q", tag, "dietaryType", "VEG")))).containsExactly("Paneer Tikka " + tag);
        assertThat(names(searchOk(Map.of("q", tag, "categoryId", mains.toString())))).hasSize(2);
        assertThat(names(searchOk(Map.of("q", tag, "minPricePaise", "5000", "maxPricePaise", "16000"))))
                .containsExactly("Omelette " + tag, "Paneer Tikka " + tag);
        assertThat(names(searchOk(Map.of("q", "tikka", "outletId", vendor.outletId().toString()))))
                .as("the description is searched too").hasSize(3);
        assertThat(names(searchOk(Map.of("q", tag, "sort", "PRICE_ASC"))))
                .containsExactly("Omelette " + tag, "Paneer Tikka " + tag, "Chicken Tikka " + tag);
        assertThat(names(searchOk(Map.of("q", tag, "sort", "PRICE_DESC"))))
                .containsExactly("Chicken Tikka " + tag, "Paneer Tikka " + tag, "Omelette " + tag);
    }

    @Test
    void searchTextWildcardsAreMatchedLiterally() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        String tag = UUID.randomUUID().toString().substring(0, 8);
        dish(vendor.account(), "Combo_" + tag, 9_000);
        dish(vendor.account(), "ComboX" + tag, 9_000);

        assertThat(names(searchOk(Map.of("q", "combo_" + tag)))).containsExactly("Combo_" + tag);
        assertThat(searchOk(Map.of("q", "%", "outletId", vendor.outletId().toString())).path("totalItems").asLong())
                .isZero();
    }

    @Test
    void pagesAreStable() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        for (int i = 0; i < 5; i++) {
            dish(vendor.account(), "Same Price " + i, 3_000); // equal prices: ties broken by name, then id
        }
        String outlet = vendor.outletId().toString();

        JsonNode first = searchOk(Map.of("outletId", outlet, "sort", "PRICE_ASC", "size", "2", "page", "0"));
        JsonNode second = searchOk(Map.of("outletId", outlet, "sort", "PRICE_ASC", "size", "2", "page", "1"));
        JsonNode third = searchOk(Map.of("outletId", outlet, "sort", "PRICE_ASC", "size", "2", "page", "2"));

        assertThat(names(first)).containsExactly("Same Price 0", "Same Price 1");
        assertThat(names(second)).containsExactly("Same Price 2", "Same Price 3");
        assertThat(names(third)).containsExactly("Same Price 4");
        assertThat(first.path("totalItems").asLong()).isEqualTo(5);
    }

    @Test
    void invalidSearchParametersAreRejectedWithoutInternals() throws Exception {
        for (Map<String, String> params : new Map[] {
                Map.of("minPricePaise", "5000", "maxPricePaise", "100"),
                Map.of("sort", "STOCK"),
                Map.of("dietaryType", "VEGAN"),
                Map.of("minPricePaise", "-1"),
                Map.of("maxPricePaise", String.valueOf(Dish.MAX_PRICE_PAISE + 1)),
                Map.of("q", "x".repeat(101)),
                Map.of("outletId", "not-a-uuid"),
                Map.of("size", "0"),
                Map.of("size", "51")}) {
            MvcResult result = search(params);
            String content = result.getResponse().getContentAsString();
            assertThat(result.getResponse().getStatus()).as("%s -> %s", params, content).isEqualTo(400);
            assertThat(content).as("no Java internals for %s", params).doesNotContain("java.")
                    .doesNotContain("com.campusfoodcourt").doesNotContain("Exception");
        }
        mvc.perform(get(SEARCH).param("q", "   ")).andExpect(status().isOk()); // blank text = no text filter
    }

    @Test
    void categoriesAreInMenuOrder() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        category(vendor.account(), "Desserts", 9);
        category(vendor.account(), "starters", 1);
        category(vendor.account(), "Mains", 1);

        anonymousGet("/api/v1/outlets/{id}/categories", vendor.outletId())
                .andExpect(jsonPath("$[*].name").value(contains("Mains", "starters", "Desserts")));
        Vendor empty = newVendor(newAdmin());
        anonymousGet("/api/v1/outlets/{id}/categories", empty.outletId()).andExpect(status().isOk())
                .andExpect(jsonPath("$").value(empty()));
    }

    private static java.util.List<String> names(JsonNode page) {
        return page.path("items").findValuesAsText("name");
    }

    private static TreeSet<String> fieldNames(JsonNode node) {
        TreeSet<String> names = new TreeSet<>();
        for (Iterator<String> it = node.fieldNames(); it.hasNext(); ) {
            names.add(it.next());
        }
        return names;
    }
}
