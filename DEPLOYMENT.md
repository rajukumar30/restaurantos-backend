# Backend deployment

The API is a Java 21 / Spring Boot service. It can be deployed to any Docker-capable host (for example Render, Railway, Fly.io, or a small VPS).

## Required environment variables

| Variable | Required | Notes |
|---|---:|---|
| `DATABASE_URL` | Yes | PostgreSQL JDBC URL. For Neon, use the certificate-verifying connection settings below. |
| `DATABASE_USERNAME` | Yes | PostgreSQL application user |
| `DATABASE_PASSWORD` | Yes | PostgreSQL application password |
| `JWT_SECRET` | Yes | Random secret of at least 32 bytes, for example from `openssl rand -base64 48`. The application refuses to start when it is missing, short, or a documented placeholder. |
| `CORS_ALLOWED_ORIGINS` | Yes | Exact deployed frontend origin, e.g. `https://your-frontend.example` |
| `PLATFORM_ADMIN_EMAIL` | First deployment | Initial platform administrator email |
| `PLATFORM_ADMIN_PASSWORD` | First deployment | Initial password; at least 12 characters |
| `PLATFORM_ADMIN_NAME` | No | Defaults to Platform Administrator |
| `PORT` | Host-provided | Defaults to 8080 |
| `JWT_EXPIRATION_MINUTES` | No | Defaults to 60 |
| `JWT_ISSUER` | No | Defaults to `orvilo` |
| `JWT_AUDIENCE` | No | Defaults to `orvilo-workspace` |
| `PLATFORM_ADMIN_MFA_SEEDS` | For platform admin login | Secret JSON object mapping each platform admin’s user UUID to their unique Base32 authenticator seed |
| `PLATFORM_ADMIN_MFA_REQUIRED` | No | Defaults to `true`. Set to `false` temporarily for password-only platform administrator sign-in. Restoring `true` rejects sessions issued during this temporary mode. |
| `GUEST_DEMO_OTP_ENABLED` | No | Defaults to false. Only for an isolated local development environment. Keep false on hosted deployments. |
| `PICKUP_CONTACT_KEYS` | Before encrypted pickup writes | Secret JSON object mapping key IDs to Base64-encoded 32-byte AES keys. Supply all keys needed to read existing ciphertext. |
| `PICKUP_CONTACT_WRITE_KEY` | To enable encrypted pickup writes | Key ID present in `PICKUP_CONTACT_KEYS`. Leave blank during the initial compatibility deployment. |
| `PICKUP_CONTACT_BACKFILL_CRON` | To migrate historical contacts | Spring cron in UTC. Defaults to disabled. Enable only when every instance can read ciphertext and has the active write key. |
| `PICKUP_CONTACT_ROTATE_FROM_KEY` | To migrate encrypted contacts to a new key | ID of a previous read key. It must differ from the active write key. |
| `PICKUP_CONTACT_ROTATION_CRON` | To run the key migration | Spring cron in UTC. Defaults to disabled. Enable after all writers have switched to the new key. |

Workspace tokens issued before the issuer, audience and session ID rollout require a fresh login. Keep the signing secret, issuer and audience consistent across instances of the same environment. Deploy the backend migration and logout endpoint before the workspace frontend.

Sign-in, coupon, pickup and SMS limits are counted per client address. `server.forward-headers-strategy=native` lets Tomcat read that address from `X-Forwarded-For` when the request arrives from a private proxy address, as on Azure App Service. Behind a proxy with a public address, set `SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` to match it, otherwise all of its visitors share one limit. Counters are kept in memory, separately on each instance.

Do not commit production secrets or place them in frontend environment variables.

## Guest demo verification and password hashing

- Guest demo OTP issuance, verification and history access require the `local` profile and `GUEST_DEMO_OTP_ENABLED=true`. They are disabled by default and blocked when any of `prod`, `production`, or `staging` is active. Keep the flag off for hosted deployments. Guest history needs a real verification provider before it is offered to live users.
- Local demo challenges expire after five minutes. A wrong code consumes an attempt, up to five attempts per challenge. Issuance is limited to three challenges per phone number and tenant per hour. A verified challenge is consumed once. PostgreSQL stores the SHA-256 verifier of the random guest session token, scoped to the tenant and subject to expiry.
- Staff and administrator password storage uses bcrypt cost 10. A single-thread Java 21 run with six warm-up pairs and 25 measured pairs gave hash p50/p95 of 90.8/114.9 ms and verify p50/p95 of 94.9/106.9 ms. These timings are from the development runner. Measure login latency under representative load on the release environment before increasing the work factor.

## Roll out pickup contact encryption

1. Deploy the compatible backend and Flyway migration V1033 with the active write key blank and backfill disabled. Existing orders remain readable to owners and branch managers with the contact permission.
2. Supply staging-only keys through the backend secret manager. For production, use an approved managed secret store. Load the full read key set on all instances before setting an active write key. Verify checkout, order tracking and authorized contact reads in staging.
3. Set the active write key after replacing every old instance. Encrypted writes clear the legacy contact columns on that row. Enable the backfill only once every writer uses the active key. It migrates up to 100 orders per scheduled transaction and can resume after a restart.
4. Verify the remaining legacy count without printing contact values. Stop the backfill after the count reaches zero and verify that new and retried checkouts do not increase it.

   ```sql
   SELECT COUNT(*) FROM pickup_orders
   WHERE guest_contact_ciphertext IS NULL AND guest_name IS NOT NULL;
   ```

Keep all keys required for decryption available to the running backend. Once any row has ciphertext, roll back only to a version that can read it. Removing the legacy columns is a separate release step.

## Rotate and recover pickup contact keys

Store the `PICKUP_CONTACT_KEYS` JSON in a managed secret store. In Azure, resolve it through an App Service Key Vault reference. Give the backend managed identity permission to read the required secret values and keep vault administration with the deployment operator. Use separate staging and production vaults or managed secret stores, distinct keys, and slot-specific settings where applicable. Keep key IDs stable and never replace key material under an existing ID.

1. Generate a fresh 32-byte key for the target environment and give it a new ID. Add it to the read set alongside the previous key. Keep the current write key during this deployment. Verify that all backend instances have loaded the expanded set before the next step. Pin a specific Key Vault secret version during a coordinated rollout so instances load the same configuration.
2. Set the new `PICKUP_CONTACT_WRITE_KEY` on all backend instances. Verify that new orders use the new key and that authorized reads still work for both versions. Keep rollback builds able to read both keys.
3. Set `PICKUP_CONTACT_ROTATE_FROM_KEY` to the old ID and enable `PICKUP_CONTACT_ROTATION_CRON`. The job rewrites at most 100 orders per transaction and can resume after a restart. Use the count by key ID below to verify progress. A failed batch rolls back. Investigate repeated failures in staging using sanitized diagnostics.

   ```sql
   SELECT split_part(guest_contact_ciphertext, ':', 2) AS key_id, COUNT(*)
   FROM pickup_orders
   WHERE guest_contact_ciphertext IS NOT NULL
   GROUP BY 1;
   ```

4. Confirm the source key count reaches zero, review unexpected key IDs, then disable the rotation schedule. Keep the previous key recoverable for as long as a retained backup or recovery copy can still contain ciphertext written with it.
5. Rehearse recovery using an isolated database restore and the matching key IDs from the managed store. Verify both authorized reads and rejection when a required historical key is unavailable. Keep the recovered key available only to the authorized recovery environment. Record the result with the data and backup owners before retiring a previous key or managed secret version.

## Password change and recovery

- Every signed-in person can use **Change password** in their workspace menu. A change or reset signs that person out on every device.
- An owner can set a new temporary password for staff under **Team & access > Edit > Reset password**.
- A platform administrator can create a one-time owner reset link, valid for 24 hours, on the restaurant's profile page. The action is recorded in the platform audit log. Confirm who is asking before sharing it.
- **Forgot your password?** sends a one-time link valid for 30 minutes. It stays unavailable, with a clear message, until all of these are set on the backend: `PASSWORD_RESET_EMAIL_ENABLED=true`, `PASSWORD_RESET_EMAIL_FROM`, `SPRING_MAIL_HOST`, `SPRING_MAIL_USERNAME` and `SPRING_MAIL_PASSWORD`. `SMTP_PORT` defaults to 587 with STARTTLS required.
- Links open `https://<RESTAURANTOS_TENANT_BASE_DOMAIN>/reset-password`. Set `PASSWORD_RESET_LINK_ORIGIN` if the public site is served elsewhere.
- Platform administrators can change their password while signed in, but cannot recover it by email or link. Use the organization's recovery procedure.

## Verify sign-in abuse controls

- In a five-minute window, sign-in allows 12 attempts per network and account, 100 per network, and 100 per account across all networks. Password change, reset requests and reset links use the same limits. Excess requests receive HTTP 429 and a `Retry-After` header before password verification. The process keeps short-lived keyed digests in memory. Rate-limit events contain only the action, rule, and window, with one event per rule per window.
- Monitor `action=LOGIN_THROTTLED` in the release log collector. Verify log routing in the deployed environment. The limits apply per process. For a multi-instance rollout, verify a shared ingress or application limit before relying on consistent cross-instance enforcement.
- Workspace authentication uses an Authorization bearer header. Guest sessions supplied as credentials also use explicit headers. Review CSRF protection and add tests if a flow starts using browser cookies for authentication.
- Both application pipelines scan tracked files in the checked-out revision with redacted output. This check covers the files eligible for deployment. Review historical exposures separately and rotate any affected credentials.

## Protect logs, exports and recovery copies

- Log timing, status, route templates and fixed error categories. Keep raw request paths, contact details, payment references, authorization headers, bodies and exception messages out of platform collectors. Review Azure, Vercel and database collectors before release because repository tests verify application logging.
- Staff can issue receipt PDF links only for paid bills in a branch they can access with `payments:read`. The platform audit CSV uses the platform-admin API and exports the current restaurant filter and page. It contains restaurant-level events. Treat downloaded receipts and audit CSVs as restricted files and remove temporary copies after use.
- The manual database migration keeps its temporary dump in a private directory inside the container, removes it on exit and avoids uploading it as an artifact. Limit access to migration secrets and provider backups to authorized recovery operators. Record the provider's backup retention, access grants and expiry behavior before rollout. Older snapshots may contain contact data from before encryption was enabled.
- Backend CI rehearses dump permissions, restore and deletion replay with synthetic records in disposable databases. For a managed recovery, restore to an isolated target with access restricted to recovery operators, confirm roles and any historical encryption keys, and reapply deletions recorded after the snapshot before reconnecting traffic. Remove temporary dumps and targets after verification. Record the managed restore time, the latest restored transaction and the deletion and expiry checks.

## Verify transport settings before a release

- Open the deployed frontend and API health route over HTTPS. Verify the frontend sends API traffic to the intended environment over HTTPS. Confirm the Azure backend has **HTTPS Only** on and a minimum inbound TLS version of 1.2 or higher.
- Confirm `CORS_ALLOWED_ORIGINS` contains only the exact HTTPS frontend origins approved for that environment. Verify ordinary requests from the approved frontend work and that an unlisted origin does not receive an allow-origin header.
- For Neon, use the actual endpoint hostname and enable certificate-chain and hostname verification through pgJDBC. This example uses the JVM's trusted certificate authorities:

  ```text
  jdbc:postgresql://<neon-host>/<database>?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory
  ```

  Preserve any other required JDBC options. Verify a staging connection with this configuration and a normal API request that reads the database. A healthy HTTP response alone does not establish how the database certificate was verified.
- Confirm each enabled outbound provider uses HTTPS with the JVM's normal certificate and hostname verification. Record the environment, checks, and service owner without copying secrets or a full connection string.

## Platform administrator enrollment and recovery

Use an authorized deployment operator with access to the secret manager and a verified channel to reach each administrator.

1. Confirm the admin’s user UUID from the platform admin account record using authorized database access. Generate a unique seed from 20 bytes of cryptographically secure random data and encode it as 32 uppercase Base32 characters. Configure the authenticator account as time-based with SHA-1, six digits and a 30-second period. Transfer the enrollment seed only through the approved confidential channel.
2. Save the UUID-to-seed JSON object as `PLATFORM_ADMIN_MFA_SEEDS` in the backend secret manager. On Azure, use an App Service Key Vault reference and managed identity. Keep the same enrollment configuration across instances of the same environment and use different seeds in staging and production. Never record the seed or its provisioning QR in Jira or build logs.
3. Deploy the updated sign-in frontend before enabling backend enforcement. Apply the backend migration and bring all API instances onto the new configuration before directing administrators to sign in. If the first admin is still being bootstrapped, get its generated UUID through authorized database access before enrolling it. When MFA is required, an admin without a configured seed cannot sign in.
4. With a staging admin, verify that the password alone prompts for a code, a valid code opens the platform workspace, replay of that code fails, and routine restaurant staff sign in as before. Record sanitized results and confirm an enrolled backup admin can sign in.
5. If an administrator loses their authenticator, verify their identity using the organization’s recovery procedure. Keep privileged access suspended during recovery. Have the deployment operator replace the seed with a fresh unique one and bring all instances onto the replacement. The new enrollment invalidates previous privileged JWTs. Verify the replacement code, reinstate access, and audit the reset without recording credential values. If the admin password may also be compromised, reset it during the same recovery.

## Render deployment (Neon PostgreSQL)

A Render Blueprint is included at the repository root in `render.yaml`. In Render, create a new Blueprint and connect this repository. Select the `chore/bootstrap` branch for the initial preview deployment. The Blueprint builds the existing Java 21 Dockerfile, uses the Singapore region, and checks `/actuator/health`.

When prompted, provide these values in Render's secure environment-variable form:

- `DATABASE_URL`: JDBC URL for the existing Neon database. Use the Neon host and database name with the certificate-verifying settings above.
- `DATABASE_USERNAME` and `DATABASE_PASSWORD`: Neon database credentials. Do not paste them into GitHub or this file.
- `CORS_ALLOWED_ORIGINS`: exact HTTPS origin of the deployed frontend (origin only; no trailing slash or path).
- `PLATFORM_ADMIN_EMAIL`: email for the initial platform administrator.
- `PLATFORM_ADMIN_PASSWORD`: a unique password of at least 12 characters. Store it only in Render's secret environment settings.

Render generates `JWT_SECRET` automatically. The Blueprint uses the free instance plan for an initial test; free services can spin down when idle, so expect cold starts and do not treat this as production-grade availability. Upgrade the instance before onboarding real restaurants.

After deployment, verify `/actuator/health` and `/api/v1/health`, then test login, tenant onboarding, branch permissions, menu, QR lookup, order placement, and staff order updates. Do not point the live frontend at this API until those checks pass.

## Deploy steps

1. Provision a managed PostgreSQL database.
2. Create a database user with permission to create the schema objects and the `pgcrypto` extension used by the initial migration.
3. Create a Docker web service from this repository and select the `chore/bootstrap` branch for preview deployment.
4. Set the environment variables above in the hosting dashboard.
5. Set `PLATFORM_ADMIN_EMAIL` and a strong `PLATFORM_ADMIN_PASSWORD` (12+ characters) for the first deployment so the startup bootstrap creates the first platform administrator. Keep these secrets in the host's secret manager; never commit them.
6. Deploy and wait for Flyway migrations to complete during application startup.
7. Check `/actuator/health` and `/api/v1/health`.
8. Set the frontend's `NEXT_PUBLIC_API_BASE_URL` to the deployed API origin and set backend `CORS_ALLOWED_ORIGINS` to the frontend origin.
9. Test login, tenant/branch permissions, menu, QR lookup, order submission and staff order updates before using real restaurant data.

## Important before production

- Use a strong unique JWT secret and managed PostgreSQL backups.
- Restrict database network access to the application host where supported.
- Configure HTTPS and a custom API domain.
- Confirm that the initial platform administrator and first restaurant onboarding process are provisioned securely before inviting real users.
- Review database migration privileges and retention/backups.
- The QR ordering flow currently supports dine-in table orders. Payment gateway integration, refunds, tax/invoice rules, and live push notifications are not included yet.

## Local Docker build

```bash
docker build -t restaurantos-backend .
docker run --rm -p 8080:8080 \
  -e DATABASE_URL='jdbc:postgresql://host.docker.internal:5432/restaurantos' \
  -e DATABASE_USERNAME='restaurantos' \
  -e DATABASE_PASSWORD='replace-me' \
  -e JWT_SECRET='replace-with-a-random-secret-of-at-least-32-bytes' \
  -e CORS_ALLOWED_ORIGINS='http://localhost:3000' \
  restaurantos-backend
```

## Counter pickup payments

Existing restaurants default to Table Service. In Super Admin, select Self-Service Dine-In during onboarding or under **Service workflows** for an existing restaurant. The selection applies to every branch. Changes are blocked while table visits or self-service orders are unfinished, including pending self-service payments. Ordering starts paused at each self-service branch. Configure Razorpay credentials per branch in the backend’s secret environment variable `ORVILO_PICKUP_MERCHANTS`. Use test credentials for staging. The value is a JSON object keyed by branch UUID, with `keyId`, `keySecret`, and `webhookSecret` for each branch. A branch must be configured with its own merchant account or the merchant account used for that restaurant’s settlements.

Pickup checkout persists the cart snapshot, amount in paise, currency and payment attempt before calling Razorpay. The receipt is the Orvilo order UUID. A retry with the same checkout token only retrieves the previously submitted order when the original result is uncertain. If Razorpay has no matching receipt yet, leave the checkout pending and reconcile it in the approved branch merchant account. A changed cart starts a new quote. Confirm the purchase status of the original receipt before advising a guest to pay again.

Before rollout, use the approved Razorpay test merchant to verify one successful attempt, one lost-response retry, and a changed cart. Compare the receipt and amount in Razorpay with Orvilo, then confirm one pickup number and one kitchen ticket after payment verification.

The guest’s saved pickup token can check payment status after a refresh or reconnect. Server-side recovery looks up payments for the bound Razorpay order and checks the stored amount and currency before marking it paid. PostgreSQL limits provider lookups without a payment ID to one per checkout every 30 seconds. The standard tracking poll reads local state.

In Self-service setup, users with branch payment-read permission can review the latest 50 unmatched captured payments. Compare the two references in the configured branch merchant account. A later matching capture clears the review entry. If a capture remains unmatched, hand it to the approved finance owner under PAY-01 and retain only reference, amount, currency and outcome in support records. Before rollout, verify webhook delivery and replay on the test merchant, then disconnect the guest device after payment and confirm that reopening the page recovers the original pickup number.


Enable automatic payment capture and subscribe the merchant webhook to `payment.captured` at `https://<backend>/api/v1/public/pickup/<branch-uuid>/webhook`. When multiple branches use the same merchant account, register each branch endpoint with its configured signing secret. The API matches each captured payment to its checkout branch, merchant, gateway order, currency, and amount.

From **Owner → Self-service setup**, select the branch, start branch ordering, and download the QR code. Staff use **Pickup orders** to mark items ready and collected. The pickup display shows numbers with ready items and omits order details. Keep the original credentials and webhook working until existing checkouts have been reconciled before rotating a merchant account.


## Verify refunds and shift closeout

Open **Refunds and shift closeout** in Guest bills & payments or Self-service setup. Choose the branch and shift using the same time zone and window as the merchant report. Compare electronic amounts before fees, along with the branch till totals and completed refunds. The shift includes transactions at the start time and excludes the end time. Paid sales include the redeemed discount in gross and show it separately.

Record a refund request against a confirmed payment. The approved operator issues the refund through the original merchant channel or till. Record its reference in Orvilo and confirm completion after checking that source. Enter the merchant or till completion time for a refund that was completed earlier. A failed request releases the reserved amount for a new request. Open refund requests and unmatched pickup captures are listed for review. A fresh comparison uses the currently recorded Orvilo totals, so late activity can change the result of a previously saved comparison.

Before rollout, rehearse a partial refund using the approved test merchant, check the refund reference against the provider report, and save a shift comparison with both matching totals and an intentional discrepancy. Confirm cashier branch access and hand unresolved entries to the approved finance owner.


## Verify shared table bills and receipts

Use two guest devices with valid dining sessions for the same table visit. Add a round on each device, serve both rounds, and compare the combined due across both guests, the branch cashier and the owner. Confirm cash or a verified merchant UPI/card transaction through the branch cashier. Replay the confirmation with its original key and check that the payable balance remains zero with one consolidated payment and one receipt total. Table service records payment after staff verification of the merchant transaction.

Issue a paid PDF using an authorized cashier, manager or owner account. The PDF requires the current 48-hour share link. Issuing a replacement invalidates the previous link. Check guest access with an expired or previous-visit session, staff access from another branch, and PDF access after replacement. Use the approved test restaurant and payment records for rollout verification.


## Verify guest QR checkout recovery

On a phone, scan an active table QR and an active pickup QR. Add two dishes, use search, and reload. Temporarily disconnect and reconnect with the cart open. Check that eligible items and notes survive, and that menu retry, cart actions and categories are above the phone’s safe area. Repeat with an inactive table QR and a paused pickup branch, then re-enable pickup and use Retry.

Change one cart price and mark another dish sold out before confirming a fresh order. Verify that the old displayed total cannot submit a new quote, current prices appear after refresh, and the available items remain. A previously issued pickup payment quote keeps its original amount for recovery. Check the shown amount before resuming payment or edit the cart to request a new quote.

### Guest service-mode smoke test

- Open the public menu for a table-service branch. Scan a table QR and verify the active visit, request water, and accept or complete the request in the staff workspace. Open the current visit bill. After closing the visit, verify a new party does not see the earlier request.
- Open the public menu for an enabled self-service branch. Select **Order and pay**, complete a test-mode payment, and check tracking through counter collection. Confirm the guest navigation has no Service tab.
- Confirm the branch's self-service menu is unavailable in table-service mode. Confirm table assistance and visit billing reject requests for a restaurant in self-service mode.

### Self-service receipt recovery

1. Start a self-service checkout in sandbox mode. Cancel or fail payment, then verify the kitchen queue stays empty and the guest has no pickup number.
2. Confirm a test payment and open the order details from **Orders**. Record the pickup number, item amounts and paid total.
3. Reload the details page in the same browser. Interrupt the network after the details load and reconnect. Check that the page resumes updates and shows the same number and receipt.
4. Mark one item ready and collected while another is preparing. After both are collected, reload and check the final status and receipt total.

### Verified guest order history

Set `GUEST_TWILIO_VERIFY_SERVICE_SID`, `GUEST_TWILIO_API_KEY`, `GUEST_TWILIO_API_SECRET` and `GUEST_HISTORY_LOOKUP_KEY` on the backend before enabling guest history on a shared environment. Use a Verify service with SMS enabled, an API key approved for that service and a six-digit code. Generate the lookup key as 32 bytes of cryptographically random data encoded in Base64. Keep the same lookup key across deployments and instances. A key replacement requires a history data migration. The API returns history only after verification. The local demo flag is for local fixtures.

Place an order without signing in and confirm that saved contact details grant no history access. Then verify the phone on two devices and compare table-service history. For self-service, verify at the branch before starting a new checkout with the same phone, confirm a sandbox payment and check that the order appears on the second device. Older pickup orders without a verified account link remain accessible on their original browser. Sign out on one device and check that the other device remains signed in. Repeat verification when the seven-day session expires.

### Prepaid pickup promo codes

Set up a pickup promo with one use. Apply and remove it before payment, then try that final use from two browsers. Only one checkout should reach the provider at the discounted amount. Verify the receipt shows the original line amounts, the promo discount and the captured total. Verify a failed payment does not reach the kitchen.

A preview uses no coupon capacity. Starting payment reserves a use. A confirmed capture marks it redeemed. Closing the browser or dismissing checkout is not a provider cancellation. An already issued or uncertain provider order retains its reservation so a delayed capture can still honor the quoted discount. Reconcile abandoned provider orders before reissuing equivalent promo capacity. Do not compensate by editing the persisted discounted payment amount.

### Guest receipts and feedback

Use the HTTPS API origin for `restaurantos.receipts.public-base-url`. Optionally set `restaurantos.receipts.ttl-hours` (default 48, supported range 1–168). A receipt link is private and can be opened by anyone it is shared with until it expires. A new staff-issued link replaces existing links for the same table bill.

Verify a paid table visit and a paid pickup order can each create, download and share a receipt. Verify pickup feedback becomes available after collection. Send two reviews using a valid link and confirm only the first appears. Expire the link and confirm both receipt download and feedback are rejected. Exercise the device share menu and WhatsApp with a test recipient before rollout.

### Kitchen queue recovery

Run two kitchen displays for the same branch. Place several table-service tickets with different items and preparation notes. Disconnect the second display while accepting and preparing tickets on the first. Reconnect the second and confirm that both displays show the same tickets, notes and latest statuses.

Repeat a stage update. Confirm the ticket stays at the requested stage and no second update event is emitted. In kitchen-managed mode, repeat the handoff and check that kitchen history retains the items and notes with one handoff event. In waiter-confirmed mode, complete the order from the waiter workspace. Repeat the ready action on a paid pickup item and confirm it remains ready for collection.

### Waiter handoff and table reset

1. Seat a test table and create a guest service request. Verify it appears under **Active orders** for the assigned branch. Accept and complete it, then repeat each request and check that no duplicate update is recorded.
2. Mark the order ready from the kitchen and served from the waiter queue. Verify the Live Floor shows dining and that a simultaneous bill request does not hide ready food.
3. Confirm the test bill with the cashier. After the grace period, start and complete cleaning. Verify the table becomes available and pending service requests are cleared from the waiter queue.
4. Seat the next party at the same table and confirm that earlier requests are absent. Repeat with staff from another branch and confirm that the original table is unavailable to them.
