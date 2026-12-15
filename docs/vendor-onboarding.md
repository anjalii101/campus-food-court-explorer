# Vendor onboarding and outlet management (Milestone 3)

How a student becomes a vendor, how vendors manage their outlet, how administrators review applications and
moderate outlets, and how anyone can browse outlets. The code lives in the feature packages
`com.campusfoodcourt.campus_foodcourt.{vendors,outlets,audit}`. Authentication is described in `docs/authentication.md`,
and creating the first administrator in `docs/admin-bootstrap.md`.

## Roles

Every user has exactly **one** stored role in `users.role`. No multi-role table and no extra role column was added.

| Stored role | Who | Effective authorities |
|---|---|---|
| `ROLE_USER` | student (every new registration) | `ROLE_USER` |
| `ROLE_VENDOR` | student whose application was approved | `ROLE_VENDOR`, `ROLE_USER` |
| `ROLE_ADMIN` | promoted by an operator, see `docs/admin-bootstrap.md` | `ROLE_ADMIN` only |

Effective authorities come from a Spring Security `RoleHierarchy`, `ROLE_VENDOR > ROLE_USER` (`SecurityConfig`,
`security/Roles`). It is used by both the URL rules and `@PreAuthorize` method security.

- **Vendors keep every student capability.** Anything that requires `ROLE_USER` (for example reading their own
  application history, and ordering or reviewing in later milestones) also works for vendors.
- **Administrators do not inherit `ROLE_USER`.** An administrator account has administrative permissions only.
- **The hierarchy only widens permissions; it never decides eligibility.** Applying to become a vendor requires the
  *stored* role to be exactly `ROLE_USER`. The service reads `users.role` from the database (under a row lock) and
  compares it exactly. A vendor passes `hasRole('USER')` but is still refused with 403.

Roles are loaded from the database on every request, so a role change (approval, admin bootstrap) takes effect on
the user's next request with their existing access token.

## Vendor application lifecycle

```
            submit                 approve (admin)
 ROLE_USER ───────▶ PENDING ─────────────────────────▶ APPROVED   (outlet created, ROLE_USER → ROLE_VENDOR)
                       │
                       └──── reject (admin, reason) ──▶ REJECTED   (role stays ROLE_USER; may apply again at once)
```

- Exactly three statuses. There is no withdrawal.
- **Submitting does not change the role.** Only an approval does (`ROLE_USER → ROLE_VENDOR`). A rejection leaves the
  applicant a plain `ROLE_USER`, who may submit a new application immediately.
- At most **one PENDING** and at most **one APPROVED** application per user. Any number of REJECTED applications may
  exist. An approved vendor cannot apply again (403, because the stored role is no longer `ROLE_USER`).
- Applications are **never deleted**. They are the applicant's history and the record of every decision: reviewer,
  decision time, outcome and rejection reason.
- An application contains the **proposed outlet details**: name, description, location, optional business phone and
  email. Approval **copies** them into a new outlet. Later outlet edits never change the application, so it always
  shows what was originally submitted. Operating hours are not part of an application; the vendor sets them after
  approval. Until then the outlet is closed.
- Only `ACTIVE` accounts can apply. Inactive accounts cannot authenticate at all, and the service re-checks the status
  under the row lock.
- A `SUSPENDED` or `DEACTIVATED` applicant **cannot be approved** (409 `APPLICANT_NOT_ACTIVE`). Their application stays
  `PENDING`, so it can be approved after a reactivation, or rejected now. Rejection is allowed whatever the account
  status.

### Approval: one transaction, in a fixed order

`VendorApplicationService.approve` runs in one transaction. If any step fails, everything rolls back: the application
stays `PENDING`, no outlet exists, the role is unchanged, and no audit event is written.

1. Read the applicant id from the application. That column never changes, so no lock is needed yet.
2. Lock the applicant's **user row** (`SELECT … FOR UPDATE`).
3. Check that the account is `ACTIVE`, reading the database under the lock.
4. Check that the stored role is exactly `ROLE_USER`.
5. Lock the **application row** (`SELECT … FOR UPDATE`).
6. Check that it is `PENDING`.
7. Check that its version equals the version the administrator reviewed (sent in the request body).
8. Create the outlet from the proposed details (status `ACTIVE`, not manually closed, no hours) ...
9. ... and flush the `INSERT`. An outlet name already in use (unique ignoring case, `uk_outlets_name_lower`) or an
   outlet the user already owns (`uk_outlets_vendor_user_id`) is answered with 409.
10. Set `status = 'APPROVED'`, `outlet_id`, reviewer and decision time. Hibernate writes these in **one** `UPDATE`
    that also increments the version (`… where id = ? and version = ?`).
11. Change the role with a compare-and-set, `UPDATE users SET role = 'ROLE_VENDOR' WHERE id = ? AND role = 'ROLE_USER'`.
    It must affect exactly one row.
12. Write the audit event, then commit.

**No constraint is ever violated, not even for a moment.** The outlet exists before the application references it, so
the foreign key holds. Status and `outlet_id` change in the same statement, so
`ck_vendor_applications_approved_has_outlet` holds after every statement. No constraint has to be `DEFERRABLE`. An
approved application without an outlet, or a vendor role without an approval, can never be committed: all three
writes share one transaction.

### Rejection

`reject` locks only the application row. It then checks `PENDING` and the version, sets `REJECTED` with the trimmed
reason, the reviewer and the decision time (one `UPDATE`, version incremented), writes the audit event and commits. The
reason must contain at least 10 characters after leading and trailing Unicode whitespace is removed, and at most
1000. The applicant can read it.

### Concurrency

**Lock order** is always users → vendor_applications → outlets. It extends the "user row first" order that login,
refresh, logout and account-status changes already use, so none of these can deadlock with each other.

| Race | What happens |
|---|---|
| Two submissions by the same user | Both may pass the service check; the partial unique index `uk_vendor_applications_one_pending_per_applicant` makes the later `INSERT` fail and it is answered with 409 `DUPLICATE_APPLICATION`. |
| Two admins approve the same application | The second waits on the applicant's user row, then finds the role is already `ROLE_VENDOR` and gets 409. One outlet, one audit event. |
| Approve vs. reject | Serialised on the application row lock; the second finds the application decided (409 `INVALID_STATE`). If the rejection wins, the approval rolls back completely. |
| Approve vs. suspension/deactivation | Serialised on the user row. If the status change commits first, the approval sees it and is refused (409 `APPLICANT_NOT_ACTIVE`). If the approval commits first, the status change applies afterwards: the user is a suspended vendor and the outlet is hidden from the public (see below). |
| Submit vs. approval of the same user | The submission's `FOR SHARE` waits for the approval's `FOR UPDATE`, then sees `ROLE_VENDOR` and is refused (403). |
| Two outlets with the same name | `uk_outlets_name_lower` decides. If the competing `INSERT` is not committed yet, PostgreSQL makes the approval wait and fails it only if the competitor commits. The losing approval rolls back (409 `OUTLET_NAME_TAKEN`) and its application stays `PENDING`. |
| Stale version | 409 `STALE_VERSION` before anything is written. A change that commits between the check and the `UPDATE` is caught by JPA `@Version` and answered with the same 409. |

Each interleaving is tested deterministically in `VendorApplicationConcurrencyTest`: a paused thread holds its locks,
and the test waits until PostgreSQL reports the competitor as blocked, instead of relying on timing.

## Outlets

The outlets table (V4) was not changed. One outlet per vendor (`uk_outlets_vendor_user_id`); names unique ignoring
case.

**Ownership.** A vendor's outlet is always resolved from the authenticated principal's user id
(`AccountUserDetails.userId()` → `outlets.vendor_user_id`). No vendor endpoint has an outlet id or owner id in its path
or body, so a vendor cannot address another vendor's outlet at all.

**What a vendor may change:** name, description, location, business phone and email (PUT, full replacement), the
weekly hours, and the manual-closure flag. The owner, the administrative status, ids and timestamps cannot be set by
the vendor; unknown JSON fields are ignored.

**Optimistic concurrency.** Every change carries the `version` the client last read. If it is not the current version
the answer is 409 `STALE_VERSION`, and the client should reload. An administrative suspension also increments the
version, so a vendor's edit that started before it is refused rather than silently applied.

### Operating hours

Unchanged design (V4): at most **one** interval per ISO weekday (Monday = 1 … Sunday = 7). A day without an interval is
closed. Times are Asia/Kolkata wall-clock times. `closesAt` must be after `opensAt` on the same day: no overnight
intervals, no split shifts. `PUT /api/v1/vendor/outlet/hours` replaces the whole week; an empty list closes every day.
Times are whole seconds: a fraction of a second (for example `09:00:00.5`) is rejected, because `TIME` values are
stored at millisecond precision and finer values would be rounded on save. Invalid schedules (duplicate day, day
outside 1–7, closing not after opening, fraction of a second, unparsable time) are answered with 400.

### Manual closure vs. suspension

Two independent concepts:

| | Changed by | Effect |
|---|---|---|
| `manuallyClosed` | the vendor (`/close`, `/reopen`) | The outlet stays listed but `openNow` is false |
| `status` `ACTIVE`/`SUSPENDED` | administrators (`/suspend`, `/reinstate`, audited) | A suspended outlet is hidden from the public |

Neither operation touches the other field. Repeating a transition (closing a closed outlet, suspending a suspended
one) is answered with 409 `INVALID_STATE`.

### Public discovery and `openNow`

`GET /api/v1/outlets` and `GET /api/v1/outlets/{id}` need no authentication. An outlet is publicly visible only if
**its status is `ACTIVE` and its owner's account is `ACTIVE`**. Account status and outlet status stay independent:
suspending a vendor's account does not change the outlet row, it only hides it. A hidden outlet returns exactly the
same 404 as an unknown id (the problem bodies differ only in `instance`, which echoes the requested path).

The public response is an allow-list: `id, name, description, location, contactPhone, contactEmail, manuallyClosed,
openNow, operatingHours`. It never contains the owner's user id, name or account email, the administrative status,
the version, timestamps or application data. The contact fields are the outlet's business contact details, as entered
on the application or by the vendor.

Lists are sorted by name ignoring case (then by id, so pages are stable). They are paginated with `page` (0–42,949,672) and
`size` (1–50, default 20); values outside these ranges are rejected with 400. The page limit, which applies to every
list endpoint, keeps the row offset (`page × size`) within the range the database query API accepts. A page loads the hours of all its outlets in batched
queries, not one query per outlet.

`openNow` = outlet `ACTIVE` ∧ not manually closed ∧ today has an interval ∧ `opensAt ≤ now < closesAt`. "Today" and
"now" come from the injected `Clock`, converted to Asia/Kolkata (never the JVM default zone). The opening time is
inclusive and the closing time exclusive. No hours means closed.

## API endpoints

All new endpoints are under `/api/v1`. Errors are RFC 9457 problem responses. 409 responses carry a stable `code`:
`STALE_VERSION`, `INVALID_STATE`, `DUPLICATE_APPLICATION`, `APPLICANT_NOT_ACTIVE`, `APPLICANT_NOT_ELIGIBLE`,
`OUTLET_NAME_TAKEN`, `VENDOR_ALREADY_HAS_OUTLET`. Validation errors (400) list the offending fields under `errors`.
Leading and trailing Unicode whitespace (including no-break and ideographic spaces) is removed from text fields before
they are validated, so a name, location or rejection reason made only of whitespace is a 400.
SQL, constraint names and stack traces are never returned.

| Method & path | Access | Notes |
|---|---|---|
| `POST /api/v1/vendor-applications` | `ROLE_USER` and stored role exactly `ROLE_USER` | 201 + `Location`; 403 for vendors/admins; 409 if one is pending |
| `GET /api/v1/vendor-applications/me` | `ROLE_USER` (vendors included) | own history, newest first |
| `GET /api/v1/vendor-applications/me/{id}` | `ROLE_USER` | own application; another user's id → 404 |
| `GET /api/v1/admin/vendor-applications?status=&page=&size=` | `ROLE_ADMIN` | queue, oldest first |
| `GET /api/v1/admin/vendor-applications/{id}` | `ROLE_ADMIN` | includes applicant name, email, account status, `version` |
| `POST /api/v1/admin/vendor-applications/{id}/approve` `{"version"}` | `ROLE_ADMIN` | audited |
| `POST /api/v1/admin/vendor-applications/{id}/reject` `{"version","reason"}` | `ROLE_ADMIN` | audited |
| `GET /api/v1/vendor/outlet` | `ROLE_VENDOR` | own outlet incl. status, `openNow`, `version` |
| `PUT /api/v1/vendor/outlet` `{"version","name","description","location","contactPhone","contactEmail"}` | `ROLE_VENDOR` | |
| `GET /api/v1/vendor/outlet/hours` | `ROLE_VENDOR` | `{"version","hours":[…]}` |
| `PUT /api/v1/vendor/outlet/hours` `{"version","hours":[{"dayOfWeek","opensAt","closesAt"}]}` | `ROLE_VENDOR` | replaces the week |
| `POST /api/v1/vendor/outlet/close` / `reopen` `{"version"}` | `ROLE_VENDOR` | manual closure only |
| `GET /api/v1/admin/outlets?status=&page=&size=` | `ROLE_ADMIN` | includes `vendorUserId` |
| `POST /api/v1/admin/outlets/{id}/suspend` / `reinstate` `{"version"}` | `ROLE_ADMIN` | audited |
| `GET /api/v1/outlets?page=&size=` | public | |
| `GET /api/v1/outlets/{id}` | public | hidden or unknown → 404 |

**Authorization in two layers.** URL rules in `SecurityConfig` (`/api/v1/admin/**` → `ROLE_ADMIN`,
`/api/v1/vendor/**` → `ROLE_VENDOR`, `/api/v1/vendor-applications/**` → `ROLE_USER`, public `GET /api/v1/outlets/**`,
everything else authenticated). The same requirement is repeated with `@PreAuthorize` on every service method, so a
future controller cannot bypass it. Suspended and deactivated users cannot authenticate (401) and therefore cannot
perform any of these operations.

## Audit

Privileged actions are recorded in `admin_audit_events` (V10): who (`actor_user_id`), what (`action`), which target
(`target_type`, `target_id`) and when (`occurred_at`).

| Action | Target |
|---|---|
| `VENDOR_APPLICATION_APPROVED`, `VENDOR_APPLICATION_REJECTED` | the application |
| `OUTLET_SUSPENDED`, `OUTLET_REINSTATED` | the outlet |

- The event is written **in the same transaction** as the action (`AdminAuditService`, `Propagation.MANDATORY`).
  An action is never committed without its event, and a failed or refused action leaves no event.
- Applications additionally keep the reviewer, decision time, outcome and rejection reason on the row itself.
- There is no HTTP endpoint for reading the audit trail yet; it is queried with SQL.

### Append-only protection

Audit events can be inserted and read, but not changed or removed. This is enforced in two independent layers.

**Application.** `AdminAuditEventRepository` extends Spring Data's marker `Repository`, not `JpaRepository`. It
declares exactly two operations:
- `saveAndFlush(event)`, which inserts a new event;
- `findByTargetTypeAndTargetIdOrderByOccurredAtAscIdAsc(...)`, the finder.

No delete, deleteAll, batch or update method exists for application code to call. The entity is also `@Immutable`, so
Hibernate never writes an UPDATE for a loaded event.

**Database.** Triggers created by V10 reject, for every database role, any:
- `UPDATE` statement on `admin_audit_events` (`trg_admin_audit_events_reject_update_delete`);
- `DELETE` statement on `admin_audit_events` (same trigger);
- `TRUNCATE admin_audit_events` (`trg_admin_audit_events_reject_truncate`).

The triggers are statement-level, so even a statement that would match no rows fails, before any row is touched. The
statement fails with SQLSTATE `P0001` and the message `admin_audit_events is append-only: <operation> is not allowed`,
and its transaction rolls back. `INSERT` has no trigger and works normally. The actor's user row also cannot be deleted
while events reference it (`ON DELETE RESTRICT`).

**What this does not guarantee.** The triggers stop ordinary SQL from changing the audit trail. They do not stop the
table owner or a superuser from deliberately disabling or dropping them (`ALTER TABLE … DISABLE TRIGGER`,
`DROP TRIGGER`). Nor do they stop a superuser session with `session_replication_role = replica`, which skips triggers.
By default Flyway uses the application's own datasource account, because no separate `spring.flyway.user` is
configured. The runtime account therefore owns the table. Protecting the trail against someone holding those
credentials would need a separate, less privileged runtime database role, which is not configured yet. A `DROP TABLE` or Flyway `clean` (which is disabled, `spring.flyway.clean-disabled=true`) would also
remove the table.

## Database migration V10

`V10__create_vendor_applications.sql` creates two tables, plus the trigger function
`admin_audit_events_reject_modification()` and its two triggers (see "Append-only protection"). No existing table or
migration was changed.

**`vendor_applications`**: columns as in the entity `VendorApplication`; all foreign keys `ON DELETE RESTRICT`
(history never disappears by cascade).

| Constraint | Rule |
|---|---|
| `ck_vendor_applications_status` | status ∈ {PENDING, APPROVED, REJECTED} |
| `ck_vendor_applications_approved_has_outlet` | APPROVED ⇔ `outlet_id IS NOT NULL` |
| `ck_vendor_applications_pending_undecided` | PENDING ⇔ `reviewed_at IS NULL` |
| `ck_vendor_applications_review_consistent` | `reviewed_at` and `reviewed_by_user_id` both set or both null |
| `ck_vendor_applications_rejection_reason` | REJECTED ⇔ `rejection_reason IS NOT NULL` |
| `ck_vendor_applications_rejection_reason_not_blank` | the reason contains a non-space character |
| `ck_vendor_applications_proposed_{name,location}_not_blank` | non-blank |
| `ck_vendor_applications_version_non_negative` | `version >= 0` |
| `ck_vendor_applications_updated_after_created` | `updated_at >= created_at` |
| `uk_vendor_applications_outlet_id` | one application per outlet |
| `uk_vendor_applications_one_pending_per_applicant` | partial unique index `WHERE status = 'PENDING'` |
| `uk_vendor_applications_one_approved_per_applicant` | partial unique index `WHERE status = 'APPROVED'` |
| `idx_vendor_applications_status_created_at` | admin queue |
| `idx_vendor_applications_applicant_created_at` | applicant history |
| `idx_vendor_applications_reviewed_by` | supports the reviewer foreign key |

**`admin_audit_events`**: `action` and `target_type` CHECKs, a CHECK that each action has its own target type, the
actor foreign key, and indexes on (target_type, target_id, occurred_at) and (actor_user_id, occurred_at).

### Deferred: a CHECK on `users.role` (a future migration)

`users.role` has no CHECK constraint yet. Adding one would make a migration fail if any persistent database contains
an unexpected value, and those values have not been inspected. V11 was used by menu management (Milestone 4,
docs/menu-management.md), so this check will take the next free version number. It will be designed only after a
separately approved,
**read-only** check of each database, run by the owner:

```sql
BEGIN READ ONLY;
SELECT role, count(*) FROM users GROUP BY role ORDER BY role;
ROLLBACK;
```

It returns counts only, no personal data. If it shows only the three known roles, that migration can add
`CHECK (role IN ('ROLE_USER','ROLE_VENDOR','ROLE_ADMIN'))`. Otherwise the fallback is `ADD CONSTRAINT … NOT VALID`
(which enforces new writes only), a reviewed clean-up, then `VALIDATE CONSTRAINT`.

## Not part of Milestone 3

- Withdrawing an application.
- An HTTP API for account status (suspend/deactivate users) and for reading the audit trail.
- Menus, ordering and reviews (later milestones). The `ROLE_USER` capabilities that vendors inherit are therefore
  mostly future ones.
- The `users.role` CHECK (a future migration, see above).
