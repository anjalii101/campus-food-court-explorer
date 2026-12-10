# Administrator bootstrap

There is deliberately **no** way to become an administrator through the API: no admin registration endpoint, no
seeded administrator, no default credentials, and no Flyway migration that creates or promotes one. The first
administrator is an ordinary registered account that an operator promotes **once**, by hand, with the SQL below.
Further administrators are promoted the same way.

> This document is a procedure for a human operator. Nothing in the application or its build runs it.
> Never put a real email address into a migration or into the repository.

## How roles take effect

Every user has exactly one stored role (`users.role`): `ROLE_USER`, `ROLE_VENDOR` or `ROLE_ADMIN`. Roles are **not**
stored in access tokens: the user is loaded from the database on every request (see `docs/authentication.md`). A
promotion or demotion therefore takes effect on the user's **next request**, with their existing access token. Nobody
has to log out or receive a new token.

`ROLE_ADMIN` grants administrative permissions only. It does not include student (`ROLE_USER`) capabilities, so an
administrator cannot apply to become a vendor, and a student account that will be used for ordering should not be
promoted. See `docs/vendor-onboarding.md`.

## Preconditions

1. The person has registered normally (`POST /api/v1/auth/register`) and you know their account email.
2. The account is `ACTIVE`, has role `ROLE_USER`, has no `PENDING` or `APPROVED` vendor application, and owns no outlet.
3. You have been explicitly authorised to change the target database, and you are connected to the **intended**
   database (check `select current_database();`).

## Promotion (one transaction, self-checking)

Run with `psql`, passing the email as a variable so it never ends up in a file:

```
psql "<connection string>" -v ON_ERROR_STOP=1 -v email='person@example.edu'
```

Then:

```sql
BEGIN;

-- The email is kept in a transaction-local setting so the checks below can use it.
-- Emails are stored lower-cased and are unique ignoring case.
SELECT set_config('bootstrap.email', lower(:'email'), true);

-- Review: exactly one row, role ROLE_USER, account_status ACTIVE.
SELECT id, name, email, role, account_status FROM users WHERE lower(email) = current_setting('bootstrap.email');

DO $$
DECLARE
    target    users%ROWTYPE;
    matches   integer;
    promoted  integer;
BEGIN
    SELECT count(*) INTO matches FROM users WHERE lower(email) = current_setting('bootstrap.email');
    IF matches <> 1 THEN
        RAISE EXCEPTION 'Expected exactly one user with this email, found %', matches;
    END IF;

    -- Lock the row (the same user-row-first order the application uses), then check it.
    SELECT * INTO target FROM users WHERE lower(email) = current_setting('bootstrap.email') FOR UPDATE;
    IF target.role <> 'ROLE_USER' THEN
        RAISE EXCEPTION 'User % has role %, expected ROLE_USER', target.id, target.role;
    END IF;
    IF target.account_status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'User % is %, expected ACTIVE', target.id, target.account_status;
    END IF;
    IF EXISTS (SELECT 1 FROM vendor_applications
               WHERE applicant_user_id = target.id AND status IN ('PENDING', 'APPROVED')) THEN
        RAISE EXCEPTION 'User % has a pending or approved vendor application', target.id;
    END IF;
    IF EXISTS (SELECT 1 FROM outlets WHERE vendor_user_id = target.id) THEN
        RAISE EXCEPTION 'User % owns an outlet', target.id;
    END IF;

    UPDATE users SET role = 'ROLE_ADMIN'
     WHERE id = target.id AND role = 'ROLE_USER' AND account_status = 'ACTIVE';
    GET DIAGNOSTICS promoted = ROW_COUNT;
    IF promoted <> 1 THEN
        RAISE EXCEPTION 'Expected to update exactly one row, updated %', promoted;
    END IF;
    RAISE NOTICE 'User % promoted to ROLE_ADMIN', target.id;
END $$;

-- Review the result: role is now ROLE_ADMIN for exactly this one user.
SELECT id, email, role, account_status FROM users WHERE lower(email) = current_setting('bootstrap.email');

COMMIT;   -- only if everything above is as expected; otherwise: ROLLBACK;
```

If any check fails, the `DO` block raises an error and the transaction is aborted. With `ON_ERROR_STOP` psql stops,
and nothing is changed (`COMMIT` on an aborted transaction also only rolls back).

Record who was promoted, by whom and when in your operations log. Promotions are not written to `admin_audit_events`,
which records actions taken **by** administrators through the application.

## Demotion (back to ROLE_USER)

Use this to remove administrative rights. It refuses to remove the last active administrator, so the platform is
never left without one.

```sql
BEGIN;
SELECT set_config('bootstrap.email', lower(:'email'), true);

DO $$
DECLARE
    target   users%ROWTYPE;
    matches  integer;
    others   integer;
    demoted  integer;
BEGIN
    SELECT count(*) INTO matches FROM users WHERE lower(email) = current_setting('bootstrap.email');
    IF matches <> 1 THEN
        RAISE EXCEPTION 'Expected exactly one user with this email, found %', matches;
    END IF;
    SELECT * INTO target FROM users WHERE lower(email) = current_setting('bootstrap.email') FOR UPDATE;
    IF target.role <> 'ROLE_ADMIN' THEN
        RAISE EXCEPTION 'User % has role %, expected ROLE_ADMIN', target.id, target.role;
    END IF;
    SELECT count(*) INTO others FROM users
     WHERE role = 'ROLE_ADMIN' AND account_status = 'ACTIVE' AND id <> target.id;
    IF others = 0 THEN
        RAISE EXCEPTION 'Refusing to demote the last active administrator';
    END IF;

    UPDATE users SET role = 'ROLE_USER' WHERE id = target.id AND role = 'ROLE_ADMIN';
    GET DIAGNOSTICS demoted = ROW_COUNT;
    IF demoted <> 1 THEN
        RAISE EXCEPTION 'Expected to update exactly one row, updated %', demoted;
    END IF;
    RAISE NOTICE 'User % demoted to ROLE_USER', target.id;
END $$;

SELECT id, email, role, account_status FROM users WHERE lower(email) = current_setting('bootstrap.email');
COMMIT;   -- or ROLLBACK;
```

The demoted user loses administrative access on their next request. Their past actions stay in `admin_audit_events`
and in the `reviewed_by_user_id` of the applications they decided. Those references (`ON DELETE RESTRICT`) also
prevent the account from being deleted.

To lock an administrator out immediately and end every session instead, deactivate the account
(`AccountStatusService.changeStatus(id, DEACTIVATED)`; there is no HTTP endpoint for that yet).
