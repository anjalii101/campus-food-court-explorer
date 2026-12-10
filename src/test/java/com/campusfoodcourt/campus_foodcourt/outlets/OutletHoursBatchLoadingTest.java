package com.campusfoodcourt.campus_foodcourt.outlets;

import com.campusfoodcourt.campus_foodcourt.common.PageResponse;
import com.campusfoodcourt.campus_foodcourt.outlets.dto.PublicOutletResponse;
import com.campusfoodcourt.campus_foodcourt.support.AbstractCatalogIntegrationTest;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A public page of outlets loads the operating hours of all its outlets with one batched query
 * ({@code @BatchSize(size = 50)} on {@code Outlet.operatingHours}), not one query per outlet (N+1). Verified with
 * Hibernate's statement statistics, which are switched on only for this test. Embedded PostgreSQL only.
 */
class OutletHoursBatchLoadingTest extends AbstractCatalogIntegrationTest {

    private static final int OUTLETS = 15;

    @Autowired
    private OutletDiscoveryService discovery;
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
    void hoursOfAWholePageAreLoadedInOneBatchedQuery() {
        List<UUID> mine = new ArrayList<>();
        for (int i = 0; i < OUTLETS; i++) {
            UUID outlet = insertOutlet(insertUser(), unique("Batch"));
            jdbc.update("insert into outlet_operating_hours (outlet_id, day_of_week, opens_at, closes_at)"
                    + " values (?, 1, '09:00', '17:00'), (?, 3, '10:00', '14:00')", outlet, outlet);
            mine.add(outlet);
        }
        statistics.clear();

        PageResponse<PublicOutletResponse> page = discovery.list(0, PageResponse.MAX_SIZE);

        int outletsOnPage = page.items().size();
        assertThat(outletsOnPage).as("the page holds many outlets").isGreaterThanOrEqualTo(OUTLETS);
        // Hours were really read: every outlet's collection was initialised, and this test's outlets carry their hours.
        assertThat(statistics.getCollectionLoadCount()).isEqualTo(outletsOnPage);
        assertThat(page.items()).filteredOn(o -> mine.contains(o.id()))
                .allSatisfy(o -> assertThat(o.operatingHours()).hasSize(2));
        // Page query + (count query when the page is full) + ONE batched hours query, independent of the page size.
        // Without batch fetching this would be at least 1 + outletsOnPage statements.
        assertThat(statistics.getPrepareStatementCount())
                .as("statements for a page of %d outlets", outletsOnPage).isLessThanOrEqualTo(3);
        assertThat(statistics.getCollectionFetchCount()).as("hours fetched in one batch").isOne();
    }

    @Test
    void negativeControlEachCollectionWithoutBatchingWouldCostAQuery() {
        // Loading a single outlet's hours costs exactly one collection fetch, so the bound above is meaningful.
        UUID outlet = insertOutlet(insertUser(), unique("Single"));
        jdbc.update("insert into outlet_operating_hours (outlet_id, day_of_week, opens_at, closes_at)"
                + " values (?, 2, '09:00', '12:00')", outlet);
        statistics.clear();

        assertThat(discovery.get(outlet).operatingHours()).hasSize(1);
        assertThat(statistics.getCollectionFetchCount()).isOne();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2); // outlet + its hours
    }
}
