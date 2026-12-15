package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.menu.dto.DishSearchParameters;
import com.campusfoodcourt.campus_foodcourt.menu.dto.PublicDishResponse;
import com.campusfoodcourt.campus_foodcourt.support.AbstractCatalogIntegrationTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A public page of dishes from many outlets and categories is built with a fixed number of SQL statements (no N+1):
 * the page query (outlets fetched in it), the count query, and one query for the category names. Verified with
 * Hibernate's statement statistics, switched on only for this test. Embedded PostgreSQL only.
 */
class MenuQueryCountTest extends AbstractCatalogIntegrationTest {

    private static final int OUTLETS = 6;
    private static final int DISHES_PER_OUTLET = 4;

    @Autowired
    private MenuBrowsingService browsing;
    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private Statistics statistics;

    @BeforeEach
    void enableStatistics() {
        statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
    }

    @AfterEach
    void disableStatistics() {
        statistics.setStatisticsEnabled(false);
        statistics.clear();
    }

    @Test
    void aPageOfDishesCostsAFixedNumberOfStatements() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        for (int o = 0; o < OUTLETS; o++) {
            UUID outlet = insertOutlet(insertUser(), unique("Counted"));
            UUID category = jdbc.queryForObject("insert into menu_categories (id, outlet_id, name, created_at,"
                    + " updated_at) values (gen_random_uuid(), ?, ?, now(), now()) returning id", UUID.class, outlet,
                    "Section " + o);
            for (int d = 0; d < DISHES_PER_OUTLET; d++) {
                UUID dish = insertDish(outlet, "Item " + tag + " " + o + "-" + d);
                jdbc.update("update dishes set category_id = ? where id = ?", category, dish);
            }
        }
        statistics.clear();

        PageResponse<PublicDishResponse> page = browsing.search(
                new DishSearchParameters(null, null, tag, null, null, null, null, null), 0, PageResponse.MAX_SIZE);

        assertThat(page.items()).hasSize(OUTLETS * DISHES_PER_OUTLET);
        assertThat(page.items()).allSatisfy(d -> {
            assertThat(d.outletName()).startsWith("Counted");
            assertThat(d.categoryName()).startsWith("Section");
        });
        // page (with outlets) + one category-name query; the count query is skipped by Spring Data when the first page
        // is not full. Without the fetch join and the batched names this would be 1 + 2 x 24 statements.
        assertThat(statistics.getPrepareStatementCount()).as("statements for a page of %d dishes from %d outlets",
                page.items().size(), OUTLETS).isLessThanOrEqualTo(3);
        assertThat(statistics.getEntityFetchCount()).as("no outlet loaded on its own").isZero();
    }
}
