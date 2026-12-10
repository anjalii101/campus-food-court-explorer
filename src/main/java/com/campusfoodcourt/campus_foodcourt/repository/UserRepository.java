package com.campusfoodcourt.campus_foodcourt.repository;



import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.entity.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;


/**
 * Lock order: every path that changes an <i>existing</i> user's refresh tokens locks that user's row first, then
 * token rows. (Registration is the exception and needs no lock: the new user row is invisible to other
 * transactions until it commits.)
 * <ul>
 *   <li>Session operations (login, refresh, logout) take {@code FOR SHARE} ({@link #findByIdForShare}); they do not
 *       block each other.</li>
 *   <li>A status change takes the row lock of its {@code UPDATE users} statement ({@code FOR NO KEY UPDATE} level),
 *       which conflicts with {@code FOR SHARE}: {@link #updateAccountStatus} always, and
 *       {@link #updateAccountStatusIfDifferent} (used for deactivation) only when the status actually changes; when
 *       it matches no row it takes no lock and has no side effects. A status change and a session operation of the
 *       same user are therefore serialised, and, with this single order, cannot deadlock.</li>
 *   <li>Vendor onboarding follows the same order, extended to users &rarr; vendor_applications &rarr; outlets:
 *       submitting an application takes {@code FOR SHARE} on the applicant ({@link #findByIdForShare}); approving one
 *       takes the exclusive {@link #findByIdForUpdate} before locking the application row, because it changes the
 *       role later in the same transaction (taking a share lock first and upgrading it would let two approvals
 *       deadlock each other).</li>
 * </ul>
 */
public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);

    /** SELECT ... FOR SHARE: waits for (and holds off) a concurrent status change, not other sessions. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForShare(@Param("id") Long id);

    /**
     * SELECT ... FOR UPDATE: exclusive row lock. Conflicts with the share lock of sessions and submissions and with
     * the row lock of a status change, so those run entirely before or entirely after the locking transaction.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    /** Current stored role read from the database (scalar query, never persistence-context state). */
    @Query("select u.role from User u where u.id = :id")
    Optional<String> findRoleById(@Param("id") Long id);

    /**
     * Compare-and-set of the stored role: changes it only if it is still {@code expected}. Returns 0 when the user is
     * unknown or has a different role. Same flush/clear behaviour as {@link #updateAccountStatus}.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.role = :newRole where u.id = :id and u.role = :expected")
    int updateRoleIfCurrent(@Param("id") Long id, @Param("expected") String expected, @Param("newRole") String newRole);

    /** Current status read from the database (a scalar query never returns persistence-context state). */
    @Query("select u.accountStatus from User u where u.id = :id")
    Optional<AccountStatus> findAccountStatusById(@Param("id") Long id);

    /**
     * Sets the status directly in the database, row-locking the user. Pending changes are flushed first and the
     * persistence context is cleared afterwards, so no stale User state survives in the calling transaction.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.accountStatus = :status where u.id = :id")
    int updateAccountStatus(@Param("id") Long id, @Param("status") AccountStatus status);

    /**
     * Like {@link #updateAccountStatus} but only if the status actually changes; returns 0 when the user is unknown
     * or already has that status. Under READ COMMITTED a concurrent identical change waits for the row lock and then
     * re-evaluates the condition against the committed row, so exactly one of them reports the transition.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.accountStatus = :status where u.id = :id and u.accountStatus <> :status")
    int updateAccountStatusIfDifferent(@Param("id") Long id, @Param("status") AccountStatus status);

    /** Current access-token version read from the database (see V9 migration). */
    @Query("select u.tokenVersion from User u where u.id = :id")
    Optional<Long> findTokenVersionById(@Param("id") Long id);

    /** Invalidates every access token issued so far for the user. Same flush/clear behaviour as above. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update User u set u.tokenVersion = u.tokenVersion + 1 where u.id = :id")
    int incrementTokenVersion(@Param("id") Long id);
}
