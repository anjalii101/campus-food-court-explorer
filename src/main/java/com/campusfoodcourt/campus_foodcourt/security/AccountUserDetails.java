package com.campusfoodcourt.campus_foodcourt.security;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;
import java.util.Collection;
import java.util.Objects;

/**
 * Spring Security user that also carries the account's database id (users.id) and its current access-token version
 * (users.token_version).
 * <p>
 * The id is what feature code uses to resolve "my" resources (my applications, my outlet), so ownership is always
 * derived from the authenticated principal and never from a client-supplied id.
 */
public final class AccountUserDetails extends User {

    @Serial
    private static final long serialVersionUID = 2L;

    private final long userId;
    private final long tokenVersion;

    public AccountUserDetails(Long userId, String email, String password, boolean enabled, boolean accountNonLocked,
                              Collection<? extends GrantedAuthority> authorities, long tokenVersion) {
        super(email, password, enabled, true, true, accountNonLocked, authorities);
        this.userId = Objects.requireNonNull(userId, "userId");
        this.tokenVersion = tokenVersion;
    }

    public long userId() {
        return userId;
    }

    public long tokenVersion() {
        return tokenVersion;
    }
}
