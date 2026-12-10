package com.campusfoodcourt.campus_foodcourt.security;

import com.campusfoodcourt.campus_foodcourt.entity.AccountStatus;
import com.campusfoodcourt.campus_foodcourt.exception.OperationNotPermittedException;
import com.campusfoodcourt.campus_foodcourt.outlets.OutletService;
import com.campusfoodcourt.campus_foodcourt.support.AbstractVendorApiTest;
import com.campusfoodcourt.campus_foodcourt.vendors.VendorApplicationService;
import com.campusfoodcourt.campus_foodcourt.vendors.dto.VendorApplicationRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collection;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ROLE_VENDOR > ROLE_USER}; {@code ROLE_ADMIN} inherits nothing. Checked on the hierarchy itself, on URL rules
 * (HTTP) and on method security, plus the rule that eligibility to apply depends on the <b>stored</b> role.
 */
class RoleHierarchyTest extends AbstractVendorApiTest {

    @Autowired
    private RoleHierarchy roleHierarchy;
    @Autowired
    private VendorApplicationService vendorApplications;
    @Autowired
    private OutletService outlets;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    // ---------------------------------------------------------------- the hierarchy

    @Test
    void vendorReachesUserButNotAdmin() {
        assertThat(reachable(Roles.VENDOR)).containsExactlyInAnyOrder(Roles.VENDOR, Roles.USER);
    }

    @Test
    void adminDoesNotInheritStudentCapabilities() {
        assertThat(reachable(Roles.ADMIN)).containsExactly(Roles.ADMIN);
    }

    @Test
    void userReachesOnlyItself() {
        assertThat(reachable(Roles.USER)).containsExactly(Roles.USER);
    }

    // ---------------------------------------------------------------- URL rules

    @Test
    void vendorKeepsStudentAccessAndAdminDoesNotGetIt() throws Exception {
        Account admin = newAdmin();
        Vendor vendor = newVendor(admin);
        Account student = newStudent();

        // A ROLE_USER endpoint.
        getAs(student, "/api/v1/vendor-applications/me").andExpect(status().isOk());
        getAs(vendor.account(), "/api/v1/vendor-applications/me").andExpect(status().isOk());
        getAs(admin, "/api/v1/vendor-applications/me").andExpect(status().isForbidden());

        // A ROLE_VENDOR endpoint: the hierarchy does not work downwards.
        getAs(vendor.account(), "/api/v1/vendor/outlet").andExpect(status().isOk());
        getAs(student, "/api/v1/vendor/outlet").andExpect(status().isForbidden());
        getAs(admin, "/api/v1/vendor/outlet").andExpect(status().isForbidden());

        // A ROLE_ADMIN endpoint: nobody inherits it.
        getAs(admin, "/api/v1/admin/outlets").andExpect(status().isOk());
        getAs(vendor.account(), "/api/v1/admin/outlets").andExpect(status().isForbidden());
        getAs(student, "/api/v1/admin/outlets").andExpect(status().isForbidden());

        // Any authenticated user, whatever the role.
        for (Account any : java.util.List.of(student, vendor.account(), admin)) {
            getAs(any, "/api/v1/auth/me").andExpect(status().isOk());
        }
    }

    @Test
    void suspendedAndDeactivatedUsersAreTreatedAsAnonymous() throws Exception {
        Account admin = newAdmin();
        Vendor suspendedVendor = newVendor(admin);
        Vendor deactivatedVendor = newVendor(admin);
        setStatus(suspendedVendor.id(), AccountStatus.SUSPENDED);
        setStatus(deactivatedVendor.id(), AccountStatus.DEACTIVATED);
        Account suspendedAdmin = newAdmin();
        setStatus(suspendedAdmin.id(), AccountStatus.SUSPENDED);

        getAs(suspendedVendor.account(), "/api/v1/vendor/outlet").andExpect(status().isUnauthorized());
        getAs(deactivatedVendor.account(), "/api/v1/vendor/outlet").andExpect(status().isUnauthorized());
        getAs(suspendedAdmin, "/api/v1/admin/vendor-applications").andExpect(status().isUnauthorized());
        postAs(suspendedAdmin, "/api/v1/admin/outlets/{id}/suspend", java.util.Map.of("version", 0),
                suspendedVendor.outletId()).andExpect(status().isUnauthorized());
        assertThat(auditEvents(suspendedVendor.outletId())).isEmpty();
    }

    // ---------------------------------------------------------------- method security

    @Test
    void methodSecurityHonoursTheHierarchy() {
        long vendorId = insertUser("ROLE_VENDOR");

        authenticate(Roles.VENDOR);
        // Passes @PreAuthorize("hasRole('USER')") through the hierarchy ...
        assertThat(vendorApplications.history(vendorId)).isEmpty();
        // ... but the stored role decides eligibility to apply.
        assertThatThrownBy(() -> vendorApplications.submit(vendorId, request()))
                .isInstanceOf(OperationNotPermittedException.class);

        authenticate(Roles.ADMIN);
        assertThatThrownBy(() -> vendorApplications.history(vendorId)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> vendorApplications.submit(vendorId, request()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> outlets.getOwn(vendorId)).isInstanceOf(AccessDeniedException.class);

        authenticate(Roles.USER);
        assertThatThrownBy(() -> outlets.getOwn(vendorId)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> vendorApplications.approve(vendorId, UUID.randomUUID(), 0))
                .isInstanceOf(AccessDeniedException.class);

        authenticate(Roles.VENDOR);
        assertThatThrownBy(() -> vendorApplications.reject(vendorId, UUID.randomUUID(), 0, "Not allowed at all"))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> outlets.suspend(vendorId, UUID.randomUUID(), 0))
                .isInstanceOf(AccessDeniedException.class);

        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> vendorApplications.history(vendorId))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }

    @Test
    void storedAdminRoleCannotApplyEvenWithAForgedUserAuthority() {
        long adminId = insertUser("ROLE_ADMIN");
        authenticate(Roles.USER);
        assertThatThrownBy(() -> vendorApplications.submit(adminId, request()))
                .isInstanceOf(OperationNotPermittedException.class)
                .hasMessage("Only student accounts can apply to become a vendor");
    }

    @Test
    void inactiveAccountCannotApplyEvenIfAuthenticatedBeforeTheStatusChange() {
        long studentId = insertUser("ROLE_USER");
        jdbc.update("update users set account_status = 'SUSPENDED' where id = ?", studentId);
        authenticate(Roles.USER);
        assertThatThrownBy(() -> vendorApplications.submit(studentId, request()))
                .isInstanceOf(OperationNotPermittedException.class)
                .hasMessage("Only active accounts can apply to become a vendor");
        assertThat(jdbc.queryForObject("select count(*) from vendor_applications where applicant_user_id = ?",
                Integer.class, studentId)).isZero();
    }

    // ---------------------------------------------------------------- helpers

    private java.util.List<String> reachable(String role) {
        Collection<? extends GrantedAuthority> authorities =
                roleHierarchy.getReachableGrantedAuthorities(AuthorityUtils.createAuthorityList(role));
        return authorities.stream().map(GrantedAuthority::getAuthority).toList();
    }

    private static void authenticate(String role) {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                "test", null, AuthorityUtils.createAuthorityList(role)));
    }

    private long insertUser(String role) {
        return jdbc.queryForObject("insert into users (name, email, password, role) values ('Hierarchy', ?,"
                + " 'not-a-real-hash', ?) returning id", Long.class, "role-" + UUID.randomUUID() + "@campus.test", role);
    }

    private static VendorApplicationRequest request() {
        return new VendorApplicationRequest("Hierarchy " + UUID.randomUUID().toString().substring(0, 8), null,
                "Gate", null, null);
    }
}
