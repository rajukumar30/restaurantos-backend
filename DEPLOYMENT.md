# Backend deployment

The API is a Java 21 / Spring Boot service. It can be deployed to any Docker-capable host (for example Render, Railway, Fly.io, or a small VPS).

## Required environment variables

| Variable | Required | Notes |
|---|---:|---|
| `DATABASE_URL` | Yes | JDBC URL, e.g. `jdbc:postgresql://HOST:5432/restaurantos?sslmode=require` |
| `DATABASE_USERNAME` | Yes | PostgreSQL application user |
| `DATABASE_PASSWORD` | Yes | PostgreSQL application password |
| `JWT_SECRET` | Yes | Random secret of at least 32 bytes; do not use the development default |
| `CORS_ALLOWED_ORIGINS` | Yes | Exact deployed frontend origin, e.g. `https://your-frontend.example` |
| `PLATFORM_ADMIN_EMAIL` | First deployment | Initial platform administrator email |
| `PLATFORM_ADMIN_PASSWORD` | First deployment | Initial password; at least 12 characters |
| `PLATFORM_ADMIN_NAME` | No | Defaults to Platform Administrator |
| `PORT` | Host-provided | Defaults to 8080 |
| `JWT_EXPIRATION_MINUTES` | No | Defaults to 60 |
| `JWT_ISSUER` | No | Defaults to `orvilo` |
| `JWT_AUDIENCE` | No | Defaults to `orvilo-workspace` |
| `PLATFORM_ADMIN_MFA_SEEDS` | For platform admin login | Secret JSON object mapping each platform admin’s user UUID to their unique Base32 authenticator seed |

Workspace tokens issued before the issuer, audience and session ID rollout require a fresh login. Keep the signing secret, issuer and audience consistent across instances of the same environment. Deploy the backend migration and logout endpoint before the workspace frontend.

Do not commit production secrets or place them in frontend environment variables.

## Platform administrator enrollment and recovery

Use an authorized deployment operator with access to the secret manager and a verified channel to reach each administrator.

1. Confirm the admin’s user UUID from the platform admin account record using authorized database access. Generate a unique seed from 20 bytes of cryptographically secure random data and encode it as 32 uppercase Base32 characters. Configure the authenticator account as time-based with SHA-1, six digits and a 30-second period. Transfer the enrollment seed only through the approved confidential channel.
2. Save the UUID-to-seed JSON object as `PLATFORM_ADMIN_MFA_SEEDS` in the backend secret manager. On Azure, use an App Service Key Vault reference and managed identity. Keep the same enrollment configuration across instances of the same environment and use different seeds in staging and production. Never record the seed or its provisioning QR in Jira or build logs.
3. Deploy the updated sign-in frontend before enabling backend enforcement. Apply the backend migration and bring all API instances onto the new configuration before directing administrators to sign in. If the first admin is still being bootstrapped, get its generated UUID through authorized database access before enrolling it. An admin without a configured seed cannot sign in.
4. With a staging admin, verify that the password alone prompts for a code, a valid code opens the platform workspace, replay of that code fails, and routine restaurant staff sign in as before. Record sanitized results and confirm an enrolled backup admin can sign in.
5. If an administrator loses their authenticator, verify their identity using the organization’s recovery procedure. Keep privileged access suspended during recovery. Have the deployment operator replace the seed with a fresh unique one and bring all instances onto the replacement. The new enrollment invalidates previous privileged JWTs. Verify the replacement code, reinstate access, and audit the reset without recording credential values. If the admin password may also be compromised, reset it during the same recovery.

## Render deployment (Neon PostgreSQL)

A Render Blueprint is included at the repository root in `render.yaml`. In Render, create a new Blueprint and connect this repository. Select the `chore/bootstrap` branch for the initial preview deployment. The Blueprint builds the existing Java 21 Dockerfile, uses the Singapore region, and checks `/actuator/health`.

When prompted, provide these values in Render's secure environment-variable form:

- `DATABASE_URL`: JDBC URL for the existing Neon database, in the form `jdbc:postgresql://<NEON_HOST>/<DATABASE_NAME>?sslmode=require`. Use the actual Neon host and the existing database name.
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

Enable automatic payment capture and subscribe the merchant webhook to `payment.captured` at `https://<backend>/api/v1/public/pickup/<branch-uuid>/webhook`. When multiple branches use the same merchant account, register each branch endpoint with its configured signing secret. The API matches each captured payment to its checkout branch, merchant, gateway order, currency, and amount.

From **Owner → Self-service setup**, select the branch, start branch ordering, and download the QR code. Staff use **Pickup orders** to mark items ready and collected. The pickup display shows numbers with ready items and omits order details. Keep the original credentials and webhook working until existing checkouts have been reconciled before rotating a merchant account.
