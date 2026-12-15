package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.Preconditions;
import com.campusfoodcourt.campus_foodcourt.common.Timestamps;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A section of one outlet's menu, such as "Beverages" (table menu_categories, migration V11). Categories are
 * outlet-specific and managed by the outlet's vendor.
 * <p>
 * The outlet is a plain id, not an association: nothing about a category needs the outlet loaded. Which dishes belong
 * to a category is stored on the dish ({@code dishes.category_id}); the composite foreign key
 * {@code (outlet_id, category_id)} guarantees a dish can only use a category of its own outlet.
 */
@Entity
@Table(name = "menu_categories")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MenuCategory {

    /** Maximum number of categories per outlet, so a menu's category list never needs paging. */
    public static final int MAX_PER_OUTLET = 50;
    public static final int MAX_NAME_LENGTH = 60;
    /** Display order range, matching CHECK ck_menu_categories_display_order. Lower values are shown first. */
    public static final int MAX_DISPLAY_ORDER = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "outlet_id", nullable = false, updatable = false)
    private UUID outletId;

    @Column(name = "name", nullable = false, length = MAX_NAME_LENGTH)
    private String name;

    @Column(name = "display_order", nullable = false)
    private int displayOrder;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public MenuCategory(UUID outletId, String name, int displayOrder, Clock clock) {
        this.outletId = Objects.requireNonNull(outletId, "outletId");
        this.name = Preconditions.requireNonBlank(name, "name");
        this.displayOrder = requireDisplayOrder(displayOrder);
        this.createdAt = Timestamps.now(clock);
        this.updatedAt = this.createdAt;
    }

    public void rename(String newName, Clock clock) {
        this.name = Preconditions.requireNonBlank(newName, "name");
        touch(clock);
    }

    public void changeDisplayOrder(int newDisplayOrder, Clock clock) {
        this.displayOrder = requireDisplayOrder(newDisplayOrder);
        touch(clock);
    }

    private static int requireDisplayOrder(int displayOrder) {
        if (displayOrder < 0 || displayOrder > MAX_DISPLAY_ORDER) {
            throw new IllegalArgumentException("display order must be between 0 and " + MAX_DISPLAY_ORDER + ": "
                    + displayOrder);
        }
        return displayOrder;
    }

    private void touch(Clock clock) {
        this.updatedAt = Timestamps.now(clock);
    }
}
