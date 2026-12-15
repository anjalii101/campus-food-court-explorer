package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.support.AbstractMenuApiTest;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Resource-level authorization of menu management: a vendor can only ever address their own outlet's dishes and
 * categories (another vendor's are indistinguishable from missing ones), and only vendors can manage menus.
 * Embedded PostgreSQL only.
 */
class MenuAuthorizationTest extends AbstractMenuApiTest {

    @Test
    void aVendorCannotReadOrChangeAnotherVendorsDish() throws Exception {
        var admin = newAdmin();
        Vendor owner = newVendor(admin);
        Vendor intruder = newVendor(admin);
        UUID dish = id(dish(owner.account(), "Rasam Rice", 6_000));

        getAs(intruder.account(), DISH, dish).andExpect(status().isNotFound());
        putAs(intruder.account(), DISH, dishUpdate(0, "Hijacked", 1, null), dish).andExpect(status().isNotFound());
        putAs(intruder.account(), DISH + "/availability", Map.of("version", 0, "available", false), dish)
                .andExpect(status().isNotFound());
        putAs(intruder.account(), DISH + "/stock", Map.of("version", 0, "stockQuantity", 0), dish)
                .andExpect(status().isNotFound());
        deleteAs(intruder.account(), DISH, 0, dish).andExpect(status().isNotFound());

        Map<String, Object> row = jdbc.queryForMap("select name, available, stock_quantity, deleted_at, version"
                + " from dishes where id = ?", dish);
        assertThat(row).containsEntry("name", "Rasam Rice").containsEntry("available", true)
                .containsEntry("stock_quantity", null).containsEntry("deleted_at", null).containsEntry("version", 0L);
        getAs(intruder.account(), DISHES).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.totalItems")
                        .value(0));
    }

    @Test
    void aVendorCannotUseOrChangeAnotherVendorsCategory() throws Exception {
        var admin = newAdmin();
        Vendor owner = newVendor(admin);
        Vendor intruder = newVendor(admin);
        UUID theirCategory = id(category(owner.account(), "Specials", 0));

        Map<String, Object> body = dishBody("Borrowed", 1_000);
        body.put("categoryId", theirCategory);
        createDish(intruder.account(), body).andExpect(status().isNotFound());
        UUID mine = id(dish(intruder.account(), "Mine", 1_000));
        putAs(intruder.account(), DISH, dishUpdate(0, "Mine", 1_000, theirCategory), mine)
                .andExpect(status().isNotFound());

        putAs(intruder.account(), CATEGORY, Map.of("version", 0, "name", "Taken", "displayOrder", 0), theirCategory)
                .andExpect(status().isNotFound());
        deleteAs(intruder.account(), CATEGORY, 0, theirCategory).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select name from menu_categories where id = ?", String.class, theirCategory))
                .isEqualTo("Specials");
        assertThat(dishCategory(mine)).isNull();
    }

    @Test
    void studentsAndAdministratorsCannotManageMenus() throws Exception {
        Account student = newStudent();
        Account admin = newAdmin();

        for (Account account : new Account[] {student, admin}) {
            getAs(account, DISHES).andExpect(status().isForbidden());
            postAs(account, DISHES, dishBody("Nope", 1_000)).andExpect(status().isForbidden());
            getAs(account, CATEGORIES).andExpect(status().isForbidden());
            postAs(account, CATEGORIES, Map.of("name", "Nope")).andExpect(status().isForbidden());
        }
    }

    @Test
    void anonymousCallersCannotManageMenus() throws Exception {
        mvc.perform(get(DISHES)).andExpect(status().isUnauthorized());
        mvc.perform(post(DISHES)).andExpect(status().isUnauthorized());
        mvc.perform(get(CATEGORIES)).andExpect(status().isUnauthorized());
    }

    @Test
    void aSuspendedVendorLosesAccessImmediately() throws Exception {
        Vendor vendor = newVendor(newAdmin());
        UUID dish = id(dish(vendor.account(), "Kesari", 2_000));
        setStatus(vendor.id(), com.campusfoodcourt.campus_foodcourt.entity.AccountStatus.SUSPENDED);

        // Account status is checked on every request (M1), so the still-unexpired access token no longer works.
        getAs(vendor.account(), DISH, dish).andExpect(status().isUnauthorized());
    }
}
