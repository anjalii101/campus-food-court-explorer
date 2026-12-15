package com.campusfoodcourt.campus_foodcourt.menu;

import com.campusfoodcourt.campus_foodcourt.common.Preconditions;
import com.campusfoodcourt.campus_foodcourt.common.Timestamps;
import com.campusfoodcourt.campus_foodcourt.outlets.Outlet;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A dish on an outlet's menu (table dishes, migrations V5 and V11). */
@Entity
@Table(name = "dishes")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Dish {

    /**
     * Highest accepted price: Rs 10,000 (API validation, and CHECK ck_dishes_price_max in V11 for every dish that is not
     * soft-deleted). A dish stored above it before V11 can still be read and soft-deleted, but not otherwise changed
     * until it is repriced.
     */
    public static final long MAX_PRICE_PAISE = 1_000_000L;
    /** Highest stock quantity the API accepts; the column itself only forbids negative values. */
    public static final int MAX_STOCK_QUANTITY = 100_000;
    public static final int MAX_NAME_LENGTH = 120;
    public static final int MAX_DESCRIPTION_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** Lazy: loading a dish never loads its outlet unless the outlet is actually used. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "outlet_id", nullable = false, updatable = false)
    private Outlet outlet;

    /**
     * Menu category of the same outlet, or {@code null} when uncategorised. A plain id: the composite foreign key
     * {@code (outlet_id, category_id)} (V11) shares {@code outlet_id} with the outlet association, which a second JPA
     * association could not map cleanly. The database guarantees the category belongs to this dish's outlet.
     */
    @Column(name = "category_id")
    private UUID categoryId;

    @Column(name = "name", nullable = false, length = MAX_NAME_LENGTH)
    private String name;

    @Column(name = "description", length = MAX_DESCRIPTION_LENGTH)
    private String description;

    /** Exact price in paise (Rs 1 = 100 paise). Between 1 and {@link #MAX_PRICE_PAISE}. */
    @Column(name = "price_paise", nullable = false)
    private long pricePaise;

    @Enumerated(EnumType.STRING)
    @Column(name = "dietary_type", nullable = false, length = 10)
    private DietaryType dietaryType;

    @Column(name = "available", nullable = false)
    private boolean available;

    /** NULL means stock is not tracked for this dish; 0 means tracked and sold out. */
    @Column(name = "stock_quantity")
    private Integer stockQuantity;

    /** Storage key of the dish image, not a public URL. */
    @Column(name = "image_ref", length = 500)
    private String imageRef;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Dish(Outlet outlet, String name, long pricePaise, DietaryType dietaryType, Clock clock) {
        this.outlet = Objects.requireNonNull(outlet, "outlet");
        this.name = Preconditions.requireNonBlank(name, "name");
        this.pricePaise = requireValidPrice(pricePaise);
        this.dietaryType = Objects.requireNonNull(dietaryType, "dietaryType");
        this.available = true;
        this.createdAt = Timestamps.now(clock);
        this.updatedAt = this.createdAt;
    }

    /** Id of the owning outlet, readable without initialising the lazy outlet proxy. */
    public UUID getOutletId() {
        return outlet.getId();
    }

    public boolean isDeleted() {
        return deletedAt != null;
    }

    /**
     * Whether students can currently get this dish: not deleted, switched on by the vendor, and either stock is not
     * tracked or at least one unit is left. This is the only availability the public ever sees; the exact stock
     * quantity stays private to the vendor. {@code DishSpecifications.availableForOrdering} is the same rule in SQL.
     * Whether the outlet is open right now is a separate question (ordering, a later milestone).
     */
    public boolean isAvailableForOrdering() {
        return !isDeleted() && available && (stockQuantity == null || stockQuantity > 0);
    }

    /** Moves the dish into a category of its outlet, or out of every category with {@code null}. */
    public void assignCategory(UUID newCategoryId, Clock clock) {
        requireNotDeleted();
        this.categoryId = newCategoryId;
        touch(clock);
    }

    public void rename(String newName, Clock clock) {
        requireNotDeleted();
        this.name = Preconditions.requireNonBlank(newName, "name");
        touch(clock);
    }

    public void describe(String newDescription, Clock clock) {
        requireNotDeleted();
        this.description = Preconditions.blankToNull(newDescription);
        touch(clock);
    }

    public void changePrice(long newPricePaise, Clock clock) {
        requireNotDeleted();
        this.pricePaise = requireValidPrice(newPricePaise);
        touch(clock);
    }

    public void changeDietaryType(DietaryType newDietaryType, Clock clock) {
        requireNotDeleted();
        this.dietaryType = Objects.requireNonNull(newDietaryType, "dietaryType");
        touch(clock);
    }

    public void markAvailable(Clock clock) {
        requireNotDeleted();
        this.available = true;
        touch(clock);
    }

    public void markUnavailable(Clock clock) {
        requireNotDeleted();
        this.available = false;
        touch(clock);
    }

    /** Starts (or updates) stock tracking with the given quantity. */
    public void trackStock(int quantity, Clock clock) {
        requireNotDeleted();
        if (quantity < 0) {
            throw new IllegalArgumentException("stock quantity must not be negative: " + quantity);
        }
        this.stockQuantity = quantity;
        touch(clock);
    }

    /** Stops tracking stock (stored as NULL, which is different from 0). */
    public void stopTrackingStock(Clock clock) {
        requireNotDeleted();
        this.stockQuantity = null;
        touch(clock);
    }

    public void changeImageRef(String newImageRef, Clock clock) {
        requireNotDeleted();
        this.imageRef = Preconditions.blankToNull(newImageRef);
        touch(clock);
    }

    /** Soft deletion: the row stays (reviews keep pointing at it) and its name becomes free for reuse. */
    public void softDelete(Clock clock) {
        if (isDeleted()) {
            return;
        }
        this.deletedAt = Timestamps.now(clock);
        this.updatedAt = this.deletedAt;
    }

    private static long requireValidPrice(long paise) {
        if (paise <= 0) {
            throw new IllegalArgumentException("price must be greater than zero paise: " + paise);
        }
        if (paise > MAX_PRICE_PAISE) {
            throw new IllegalArgumentException("price must be at most " + MAX_PRICE_PAISE + " paise: " + paise);
        }
        return paise;
    }

    private void requireNotDeleted() {
        if (isDeleted()) {
            throw new IllegalStateException("dish " + id + " is deleted");
        }
    }

    private void touch(Clock clock) {
        this.updatedAt = Timestamps.now(clock);
    }
}
