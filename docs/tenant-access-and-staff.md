# Sprint 2: tenant access and staff

## Tenant isolation approach

- Every restaurant-owned resource is scoped by `tenant_id`.
- Branch-level access is represented by `user_roles.branch_id`; a NULL branch scope is tenant-wide.
- Staff endpoints resolve the authenticated user from the verified JWT and check active tenant membership, tenant status, role assignment, and the requested permission in the database on every request.
- Branch IDs are validated against the tenant in the route before staff are created.
- The API does not trust a tenant ID or branch ID from the browser without checking the user's membership and role grants.

## Permission keys

The V2 migration seeds the initial permission catalog. Owner roles receive tenant-wide access to all current permissions. The first staff roles are provisioned lazily when a team member is created:

| Role | Initial access |
|---|---|
| MANAGER | Staff read, branch read, menu read/manage, orders read/manage, kitchen, payments read, reports read |
| KITCHEN | Orders read, kitchen operations |
| CASHIER | Orders read, payments read |
| WAITER | Orders read/manage |
| STAFF | Orders read |

These are starter defaults. A role editor and custom permission assignment UI are not part of this milestone.

## API

### List branches visible to the current user

`GET /api/v1/tenants/{tenantId}/branches`

Requires `branch:read`. Tenant-wide owners see all active branches; branch-scoped users see only branches assigned to their role.

### List staff

`GET /api/v1/tenants/{tenantId}/staff?branchId={branchId}`

Requires `staff:read`. Branch-scoped users must supply a branch ID within their assigned scope. Tenant-wide owners can query without a branch ID.

### Create staff account

`POST /api/v1/tenants/{tenantId}/staff`

Requires `staff:manage` for the requested branch.

```json
{
  "name": "Sam Staff",
  "email": "sam@example.com",
  "phone": "+91 9000000000",
  "temporaryPassword": "change-this-password",
  "branchId": "00000000-0000-0000-0000-000000000000",
  "roleKey": "WAITER"
}
```

Allowed initial roles: `MANAGER`, `KITCHEN`, `CASHIER`, `WAITER`, and `STAFF`.

## Known limitations

- Staff account creation currently provisions a temporary password directly; email invitations, first-login password setup, reset, MFA, lockout and revocation are future work.
- One email can only be used for one app account at this stage; attaching an existing user to another restaurant is not yet exposed.
- Staff creation is branch-scoped to one branch per request.
- The frontend team page is a first operational screen, not the final role administration experience.

## Pickup contact encryption design

OR-13 starts with the guest name and phone number on self-service pickup orders
(`pickup_orders.guest_name` and `pickup_orders.guest_phone`). Checkout writes
these values and can update them while payment is pending. Active and collected
order lists can show them. The pickup order itself is already located by tenant,
branch, order ID, or the guest tracking token. These two fields do not need a
new search index to preserve the current checkout and pickup flow.

### Read and write boundaries

- Keep the public tracking endpoint, kitchen queue, and public pickup board
  free of decrypted contact details.
- Keep `orders:read` as the order-list permission. For an authorized contact
  view, require a separate branch-scoped permission in addition to `orders:read`.
  Start with restaurant owners and the branch manager role. Confirm which
  other roles need this business capability before granting it.
- Resolve the record and active membership within the authorized tenant and
  branch before decryption. Audit contact disclosure with the actor, tenant,
  branch, action, and order IDs or a bounded batch identifier. Never log the
  contact values, ciphertext, or key material.
- Keep checkout idempotency, pickup numbering, payment capture, and order
  status independent of contact decryption. Guest notes are a separate
  free-text field visible to kitchen staff. Table-service contacts, receipt
  destinations, and customer search remain separate work because they have
  different read and lookup requirements.

### Storage and rollout

- Use authenticated AES-GCM with a fresh 96-bit nonce per write and versioned
  ciphertext carrying the key ID. Bind the ciphertext to the tenant, branch,
  order ID, and field or contact payload type as authenticated data. Keep
  production key material in an approved managed keystore. OR-14 covers
  rotation and recovery.
- Expand the schema first with nullable ciphertext storage. Use synthetic
  staging data to verify old rows, new rows, and retries before enabling
  ciphertext writes. Keep migration progress separate from application logs.
- Backfill existing contact rows in bounded, restartable batches. Make
  encryption and the corresponding source-row update atomic so concurrent
  checkout updates do not leave stale contacts in ciphertext. During the
  bridge, read legacy values only when the ciphertext is genuinely absent.
  A present but invalid ciphertext, a wrong scope, or an unavailable key may
  not fall back to plaintext.
- After every writer can read ciphertext, verify backfill completion and
  recovery in staging, then remove the legacy plaintext values in a separate
  rollout. Coordinate old backups and exports with OR-16. Once plaintext writes
  are retired, use a ciphertext-compatible backend for rollback.

### Acceptance evidence

Test new, legacy, and missing contacts, idempotent checkout updates, branch and
tenant access, and both active and collected pickup views. Verify that kitchen
and tracking responses still omit contact, audit records omit contact values,
and altered ciphertext or ciphertext copied to another row cannot be read.
Verify unavailable keys fail safely and rehearsal results include concurrent
writes, interrupted backfill, and application rollback.
