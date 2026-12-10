package com.campusfoodcourt.campus_foodcourt.common;

import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Audit item F3: a page number whose row offset ({@code page * size}) does not fit into an {@code int} used to fail
 * inside Spring Data with HTTP 500. Every list endpoint now accepts pages 0 to {@link PageResponse#MAX_PAGE} and
 * answers larger ones with 400.
 */
class PaginationBoundsTest extends AbstractVendorApiTest {

    private static final String PUBLIC_OUTLETS = "/api/v1/outlets";
    private static final String[] ADMIN_LISTS = {"/api/v1/admin/outlets", "/api/v1/admin/vendor-applications"};

    @ParameterizedTest
    @ValueSource(ints = {1, 50})
    void highestAllowedPageIsAnEmptyPage(int size) throws Exception {
        assertThat((long) PageResponse.MAX_PAGE * PageResponse.MAX_SIZE).isLessThanOrEqualTo(Integer.MAX_VALUE);

        String query = "?page=" + PageResponse.MAX_PAGE + "&size=" + size;
        mvc.perform(get(PUBLIC_OUTLETS + query)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.page").value(PageResponse.MAX_PAGE));
        Account admin = newAdmin();
        for (String list : ADMIN_LISTS) {
            getAs(admin, list + query).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        }
    }

    /** MAX_PAGE + 1, the old failure (offset just above Integer.MAX_VALUE), Integer.MAX_VALUE, and beyond int. */
    @ParameterizedTest
    @ValueSource(strings = {"42949673", "42949673&size=50", "107374183", "2147483647", "99999999999"})
    void pageAboveTheLimitIsABadRequest(String page) throws Exception {
        assertThat(PageResponse.MAX_PAGE).isEqualTo(42_949_672);

        mvc.perform(get(PUBLIC_OUTLETS + "?page=" + page)).andExpect(status().isBadRequest());
        Account admin = newAdmin();
        for (String list : ADMIN_LISTS) {
            getAs(admin, list + "?page=" + page).andExpect(status().isBadRequest());
        }
    }
}
