package com.campusfoodcourt.campus_foodcourt.auth;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.entity.User;
import com.campusfoodcourt.campus_foodcourt.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Issues and rotates opaque refresh tokens.
 * <ul>
 *   <li>Each login starts a new token family.</li>
 *   <li>Every refresh revokes the presented token (ROTATED) and issues a successor in the same family that is
 *       valid for a full refresh-token TTL from now (rolling inactivity expiry). There is no absolute session
 *       lifetime: a session lasts as long as it is refreshed within the TTL.</li>
 *   <li>Presenting a ROTATED token again is treated as theft: the whole family is revoked (REUSE_DETECTED)
 *       and a warning is logged. Presenting a token revoked by LOGOUT or ACCOUNT_DEACTIVATED is simply rejected,
 *       without an alert.</li>
 *   <li>Only ACTIVE users get a successor. A SUSPENDED user's token is left untouched and the refusal is a
 *       {@link SuspendedAccountRefreshException}, so neither the session nor the browser's cookie is lost and the
 *       session can resume after reactivation; deactivation revokes the tokens themselves (AccountStatusService).
 *       The token's own checks (unknown, revoked, replayed, expired) come first, so a suspension never masks them.</li>
 * </ul>
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    private static final int TOKEN_BYTES = 32;

    private final RefreshTokenRepository repository;
    private final UserRepository userRepository;
    private final AuthProperties authProperties;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    public RefreshTokenService(RefreshTokenRepository repository, UserRepository userRepository,
                               AuthProperties authProperties, Clock clock) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.authProperties = authProperties;
        this.clock = clock;
    }

    /** A newly issued raw token. The raw value is returned to the client once and never persisted. */
    public record IssuedToken(String rawToken, Instant expiresAt) {
    }

    /**
     * Result of a successful rotation: who the token belonged to, the user's current access-token version (read
     * under the owner's share lock) and the successor.
     */
    public record Rotation(Long userId, String email, long tokenVersion, IssuedToken next) {
    }

    @Transactional
    public IssuedToken issueForNewSession(User user) {
        return issue(user, UUID.randomUUID()).issued();
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public Rotation rotate(String rawToken) {
        RefreshToken current = findLockedAfterOwner(rawToken);
        Instant now = clock.instant();

        if (current.isRevoked()) {
            if (current.getRevokedReason() == RevocationReason.ROTATED) {
                int revoked = repository.revokeFamily(current.getFamilyId(), now, RevocationReason.REUSE_DETECTED);
                log.warn("Refresh token reuse detected for user id {} (family {}); revoked {} active token(s)",
                        current.getUser().getId(), current.getFamilyId(), revoked);
            } else {
                log.debug("Rejected refresh token already revoked ({}) for family {}",
                        current.getRevokedReason(), current.getFamilyId());
            }
            throw new InvalidRefreshTokenException("Refresh token is no longer valid");
        }
        if (current.isExpired(now)) {
            throw new InvalidRefreshTokenException("Refresh token has expired");
        }

        User user = current.getUser();
        // Read from the database while the owner's row is share-locked (no status change can be in flight), never
        // from entity state, which a calling transaction could hold from before the lock.
        AccountStatus status = userRepository.findAccountStatusById(user.getId()).orElse(null);
        if (status != AccountStatus.ACTIVE) {
            // Checked before anything is written: the presented token is left exactly as it was (not rotated,
            // not revoked) and no successor exists. The client gets the same 401 status and body as for any invalid
            // token; only the cookies differ (GlobalExceptionHandler): SUSPENDED keeps them, any other status clears
            // them.
            log.debug("Rejected refresh for inactive user id {} (family {})", user.getId(), current.getFamilyId());
            if (status == AccountStatus.SUSPENDED) {
                // The session is preserved for reactivation, so the browser must keep its cookie too.
                throw new SuspendedAccountRefreshException();
            }
            throw new InvalidRefreshTokenException("Refresh token is no longer valid");
        }
        long tokenVersion = userRepository.findTokenVersionById(user.getId())
                .orElseThrow(() -> new InvalidRefreshTokenException("Refresh token is no longer valid"));
        Issued next = issue(user, current.getFamilyId());
        current.markRotated(now, next.entity().getId());
        return new Rotation(user.getId(), user.getEmail(), tokenVersion, next.issued());
    }

    /** Logout: revokes every still-active token in the presented token's family. Unknown tokens are ignored. */
    @Transactional
    public void revokeSession(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        String hash = hash(rawToken);
        lockOwner(hash);
        repository.findByTokenHashForUpdate(hash)
                .ifPresent(token -> repository.revokeFamily(token.getFamilyId(), clock.instant(),
                        RevocationReason.LOGOUT));
    }

    /** The family a raw token belongs to; empty for an unknown token. Never changes for a given token. */
    @Transactional(readOnly = true)
    public Optional<UUID> familyOf(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return repository.findFamilyIdByTokenHash(hash(rawToken));
    }

    /**
     * Ends a session the client holds but must not keep: a pending (migrated) session that lost to a valid primary v1
     * session. Unlike {@link #revokeSession} (logout), this applies the refresh rules to the presented token:
     * <ul>
     *   <li>valid (not revoked, not expired) and its owner is SUSPENDED: <b>kept</b>. Nothing is written (no
     *       rotation, no revocation) and {@code false} is returned, so the caller keeps the pending cookie and the
     *       session can still be used after reactivation. Suspension never ends a session, not even one that lost
     *       to a primary session;</li>
     *   <li>still active otherwise (owner ACTIVE, or the token has expired): every active token of its family is
     *       revoked (LOGOUT, the reason for a session ended at the client's side);</li>
     *   <li>already ROTATED: it is a replay of a token someone else has already used, so the family is revoked with
     *       REUSE_DETECTED and a warning is logged, exactly as on refresh, whatever the owner's status;</li>
     *   <li>unknown or already revoked for another reason: nothing to do.</li>
     * </ul>
     * Same lock order as every session operation: owner row FOR SHARE, then the token row. The owner's status is read
     * while that lock is held, so a concurrent status change cannot slip between the check and the decision.
     *
     * @return {@code false} only when the session was kept because its owner is SUSPENDED (the client must keep its
     *         cookie); {@code true} when it was discarded or there was nothing left to keep (the cookie can go)
     */
    @Transactional
    public boolean discardSession(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return true;
        }
        String hash = hash(rawToken);
        lockOwner(hash);
        Optional<RefreshToken> found = repository.findByTokenHashForUpdate(hash);
        if (found.isEmpty()) {
            return true;
        }
        RefreshToken token = found.get();
        Instant now = clock.instant();
        if (!token.isRevoked()) {
            // Status only matters for a token that would otherwise still be usable, so it is read only then.
            if (!token.isExpired(now) && userRepository.findAccountStatusById(token.getUser().getId())
                    .orElse(null) == AccountStatus.SUSPENDED) {
                log.debug("Kept pending session of suspended user id {} (family {}) beside a refreshed primary",
                        token.getUser().getId(), token.getFamilyId());
                return false;
            }
            repository.revokeFamily(token.getFamilyId(), now, RevocationReason.LOGOUT);
        } else if (token.getRevokedReason() == RevocationReason.ROTATED) {
            int revoked = repository.revokeFamily(token.getFamilyId(), now, RevocationReason.REUSE_DETECTED);
            log.warn("Refresh token reuse detected for user id {} (family {}) while discarding a pending session;"
                    + " revoked {} active token(s)", token.getUser().getId(), token.getFamilyId(), revoked);
        }
        return true;
    }

    private RefreshToken findLockedAfterOwner(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new InvalidRefreshTokenException("Refresh token is missing");
        }
        String hash = hash(rawToken);
        lockOwner(hash);
        return repository.findByTokenHashForUpdate(hash)
                .orElseThrow(() -> new InvalidRefreshTokenException("Refresh token is not recognised"));
    }

    /**
     * Share-locks the token owner's user row before the token row is locked (lock order: user, then tokens; see
     * UserRepository). A concurrent account-status change therefore completes either entirely before this
     * transaction, whose status check then sees it, or entirely after it, and then also revokes any successor
     * issued here. The locked User entity is used only to issue the successor; status and token version are read
     * separately from the database ({@code findAccountStatusById}, {@code findTokenVersionById}) while the lock is
     * held.
     */
    private void lockOwner(String tokenHash) {
        repository.findUserIdByTokenHash(tokenHash).ifPresent(userRepository::findByIdForShare);
    }

    private record Issued(RefreshToken entity, IssuedToken issued) {
    }

    private Issued issue(User user, UUID familyId) {
        byte[] bytes = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        Instant now = clock.instant();
        Instant expiresAt = now.plus(authProperties.refreshTokenTtl());
        RefreshToken saved = repository.save(new RefreshToken(user, hash(raw), familyId, now, expiresAt));
        return new Issued(saved, new IssuedToken(raw, expiresAt));
    }

    static String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
