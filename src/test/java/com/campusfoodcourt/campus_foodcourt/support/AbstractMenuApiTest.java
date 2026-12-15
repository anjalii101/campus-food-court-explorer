package com.campusfoodcourt.campus_foodcourt.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTTP helpers for menu management (categories and dishes) on top of the vendor onboarding helpers. */
public abstract class AbstractMenuApiTest extends AbstractVendorApiTest {

    protected static final String CATEGORIES = "/api/v1/vendor/outlet/categories";
    protected static final String CATEGORY = "/api/v1/vendor/outlet/categories/{id}";
    protected static final String DISHES = "/api/v1/vendor/outlet/dishes";
    protected static final String DISH = "/api/v1/vendor/outlet/dishes/{id}";

    protected static Map<String, Object> dishBody(String name, long pricePaise) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", "Freshly made");
        body.put("pricePaise", pricePaise);
        body.put("dietaryType", "VEG");
        return body;
    }

    /** Full replacement body for PUT /dishes/{id}. */
    protected static Map<String, Object> dishUpdate(long version, String name, long pricePaise, UUID categoryId) {
        Map<String, Object> body = dishBody(name, pricePaise);
        body.put("version", version);
        body.put("categoryId", categoryId);
        return body;
    }

    protected ResultActions createDish(Account vendor, Map<String, Object> body) throws Exception {
        return postAs(vendor, DISHES, body);
    }

    /** Creates a dish and returns its JSON (201 asserted). */
    protected JsonNode dish(Account vendor, Map<String, Object> body) throws Exception {
        return body(createDish(vendor, body).andExpect(status().isCreated()).andReturn());
    }

    protected JsonNode dish(Account vendor, String name, long pricePaise) throws Exception {
        return dish(vendor, dishBody(name, pricePaise));
    }

    protected ResultActions createCategory(Account vendor, String name, Integer displayOrder) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("displayOrder", displayOrder);
        return postAs(vendor, CATEGORIES, body);
    }

    /** Creates a category and returns its JSON (201 asserted). */
    protected JsonNode category(Account vendor, String name, int displayOrder) throws Exception {
        return body(createCategory(vendor, name, displayOrder).andExpect(status().isCreated()).andReturn());
    }

    protected ResultActions deleteAs(Account account, String url, long version, Object... vars) throws Exception {
        return mvc.perform(bearer(delete(url, vars).param("version", String.valueOf(version)), account));
    }

    protected ResultActions anonymousGet(String url, Object... vars) throws Exception {
        return mvc.perform(get(url, vars));
    }

    protected static UUID id(JsonNode node) {
        return UUID.fromString(node.path("id").asText());
    }

    protected long dishVersion(UUID dishId) {
        return jdbc.queryForObject("select version from dishes where id = ?", Long.class, dishId);
    }

    protected UUID dishCategory(UUID dishId) {
        return jdbc.queryForObject("select category_id from dishes where id = ?", UUID.class, dishId);
    }

    /**
     * Recreates, on the embedded test database only, an active dish that existed before V11 with a price above the
     * ceiling: the ceiling CHECK is dropped, the row inserted, and the CHECK re-added NOT VALID with the exact
     * definition it had (read from the catalogue, so the helper follows any change to the migration).
     */
    protected UUID insertLegacyDish(UUID outletId, String name, long pricePaise) {
        String definition = jdbc.queryForObject("select pg_get_constraintdef(oid) from pg_constraint"
                + " where conrelid = 'dishes'::regclass and conname = 'ck_dishes_price_max'", String.class);
        if (definition == null || !definition.endsWith("NOT VALID")) {
            throw new IllegalStateException("Unexpected ceiling constraint: " + definition);
        }
        jdbc.execute("alter table dishes drop constraint ck_dishes_price_max");
        try {
            return jdbc.queryForObject("insert into dishes (id, outlet_id, name, price_paise, dietary_type, created_at,"
                            + " updated_at) values (gen_random_uuid(), ?, ?, ?, 'VEG', now(), now()) returning id",
                    UUID.class, outletId, name, pricePaise);
        } finally {
            jdbc.execute("alter table dishes add constraint ck_dishes_price_max " + definition);
        }
    }

    /** Suspends an outlet through the admin API, as an administrator would. */
    protected void suspendOutlet(Account admin, UUID outletId) throws Exception {
        postAs(admin, "/api/v1/admin/outlets/{id}/suspend", Map.of("version", outletVersion(outletId)), outletId)
                .andExpect(status().isOk());
    }
}
