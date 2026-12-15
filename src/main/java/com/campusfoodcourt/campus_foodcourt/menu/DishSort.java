package com.campusfoodcourt.campus_foodcourt.menu;

/**
 * The orders a dish list can be sorted in. A fixed list instead of a client-supplied property name, so a client can
 * never sort by (and thereby probe) an arbitrary column. Every order ends with the id, so pages are stable.
 */
public enum DishSort {
    /** Name ignoring case, then id. The default. */
    NAME,
    /** Cheapest first, then name ignoring case, then id. */
    PRICE_ASC,
    /** Most expensive first, then name ignoring case, then id. */
    PRICE_DESC
}
