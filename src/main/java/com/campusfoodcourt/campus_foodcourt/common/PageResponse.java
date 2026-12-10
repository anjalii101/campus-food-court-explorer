package com.campusfoodcourt.campus_foodcourt.common;

import org.springframework.data.domain.Page;

import java.util.List;
import java.util.function.Function;

/**
 * Stable JSON shape for one page of results. Spring Data's {@code PageImpl} is deliberately not serialised directly:
 * its JSON structure is an implementation detail that is not guaranteed to stay the same.
 *
 * @param page       zero-based page number
 * @param size       requested page size
 * @param totalItems number of items on all pages
 * @param totalPages number of pages
 */
public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages) {

    /** Maximum page size accepted by list endpoints. */
    public static final int MAX_SIZE = 50;
    public static final String DEFAULT_SIZE = "20";
    /**
     * Highest zero-based page number accepted by list endpoints (42,949,672). The row offset of a page
     * ({@code page * size}) must fit into an {@code int}, which the JPA query API requires; for every allowed size up to
     * {@link #MAX_SIZE} it does up to this page. A larger page is rejected with 400 instead of failing with a server
     * error. It is far beyond any real list, so no legitimate request is refused.
     */
    public static final int MAX_PAGE = Integer.MAX_VALUE / MAX_SIZE;

    public static <E, T> PageResponse<T> of(Page<E> page, Function<? super E, ? extends T> mapper) {
        return new PageResponse<>(page.getContent().stream().<T>map(mapper).toList(), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
