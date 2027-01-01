# Deploying the NeoWatch backend to AWS

The frontend is already live on AWS Amplify (see
[frontend/README.md](frontend/README.md#deploying-to-aws-amplify)) — this doc only covers
getting the Spring Boot backend running on AWS and wiring it up to that existing frontend.

## Target architecture

```
Browser ──▶ Amplify Hosting (ca-central-1, already deployed)
   │
   └──────▶ App Runner (us-east-2) ──▶ RDS Postgres (ca-central-1, existing, public endpoint)
                                    └─▶ Redis Cloud (existing, external — unchanged)
```

- **Backend**: containerized (see `Dockerfile`), pushed to ECR **in `us-east-2`**, run on
  App Runner — fully managed, no servers/cluster to operate.
- **Region split**: your RDS instance lives in `ca-central-1`, but **App Runner is not
  offered there** — it's only available in us-east-1/2, us-west-2, eu-west-1/2/3,
  eu-central-1, ap-northeast-1, ap-south-1, ap-southeast-1/2. `us-east-2` (Ohio) is the
  closest of those to Canada. ECR repos are regional and App Runner can only pull from one
  in its own region, hence the backend and its image repo both sit in `us-east-2` while the
  database stays put in `ca-central-1`. The RDS endpoint is already internet-reachable (that's
  how local dev connects), so the cross-region hop just adds a few ms of latency. Redis Cloud
  is external and unaffected by any of this.

**Known gate on new accounts:** App Runner may return `SubscriptionRequiredException` on a
freshly created AWS account even in a supported region — this is a temporary fraud-prevention
hold, not a config problem, and clears on its own within a day or two (faster after opening a
support case if you have a paid Support plan). ECR, IAM, ECS, and Lambda are unaffected by
this gate; only App Runner service creation is blocked until it clears. If step 3 fails with
that error, everything through step 1 (image in ECR) is still done — just retry step 3 later.

This assumes AWS CLI v2 installed and `aws configure`'d, and Docker installed and running.

## 0. One-time variables

```bash
export BACKEND_REGION=us-east-2       # App Runner + its ECR repo (App Runner: no ca-central-1)
export AWS_ACCOUNT_ID=$(aws sts get-caller-identity --query Account --output text)
export ECR_REPO=neowatch-backend
export APPRUNNER_SERVICE=neowatch-backend
```

## 1. Build and push the image

```bash
aws ecr create-repository --repository-name $ECR_REPO --region $BACKEND_REGION

aws ecr get-login-password --region $BACKEND_REGION \
  | docker login --username AWS --password-stdin $AWS_ACCOUNT_ID.dkr.ecr.$BACKEND_REGION.amazonaws.com

# --platform linux/amd64 is required if you're building on Apple Silicon (or any arm64
# machine) — App Runner runs amd64. An arm64 image pulls fine but the container never
# executes: no application logs at all, health check just times out, and the deployment
# fails with no clear error pointing at the real cause. buildx also pushes more reliably
# for large images than a separate `docker push` (fewer "connection reset by peer" retries
# on some networks).
docker buildx build --platform linux/amd64 \
  -t $AWS_ACCOUNT_ID.dkr.ecr.$BACKEND_REGION.amazonaws.com/$ECR_REPO:latest \
  --push .
```

## 2. Let App Runner pull from ECR

One-time IAM role so App Runner is allowed to pull the private image:

```bash
aws iam create-role --role-name AppRunnerECRAccessRole \
  --assume-role-policy-document '{
    "Version": "2012-10-17",
    "Statement": [{
      "Effect": "Allow",
      "Principal": {"Service": "build.apprunner.amazonaws.com"},
      "Action": "sts:AssumeRole"
    }]
  }'

aws iam attach-role-policy --role-name AppRunnerECRAccessRole \
  --policy-arn arn:aws:iam::aws:policy/service-role/AWSAppRunnerServicePolicyForECRAccess
```

## 3. Create the App Runner service

Fill in the real values below (from `.env`) and save as a local, **gitignored** file —
`deploy.local.json` is already covered by `.gitignore`, don't rename it:

```bash
cat > deploy.local.json <<EOF
{
  "ServiceName": "$APPRUNNER_SERVICE",
  "SourceConfiguration": {
    "ImageRepository": {
      "ImageIdentifier": "$AWS_ACCOUNT_ID.dkr.ecr.$BACKEND_REGION.amazonaws.com/$ECR_REPO:latest",
      "ImageRepositoryType": "ECR",
      "ImageConfiguration": {
        "Port": "8080",
        "RuntimeEnvironmentVariables": {
          "NASA_API_KEY": "<from .env>",
          "DB_URL": "<from .env>",
          "DB_USERNAME": "<from .env>",
          "DB_PASSWORD": "<from .env>",
          "REDIS_HOST": "<from .env>",
          "REDIS_PORT": "<from .env>",
          "REDIS_PASSWORD": "<from .env>",
          "ALLOWED_ORIGINS": "https://main.d2m0an0vcg1iwk.amplifyapp.com",
          "INGEST_KEY": "<pick a strong secret — this becomes the password for triggering ingestion>",
          "TRUST_PROXY_HEADERS": "true"
        }
      }
    },
    "AutoDeploymentsEnabled": false,
    "AuthenticationConfiguration": {
      "AccessRoleArn": "arn:aws:iam::$AWS_ACCOUNT_ID:role/AppRunnerECRAccessRole"
    }
  },
  "InstanceConfiguration": {
    "Cpu": "0.5 vCPU",
    "Memory": "1 GB"
  },
  "HealthCheckConfiguration": {
    "Protocol": "HTTP",
    "Path": "/actuator/health",
    "Interval": 10,
    "Timeout": 5,
    "HealthyThreshold": 1,
    "UnhealthyThreshold": 5
  }
}
EOF

aws apprunner create-service --cli-input-json file://deploy.local.json --region $BACKEND_REGION
```

`ALLOWED_ORIGINS` is set above to the live Amplify URL directly, since it's already known
(`https://main.d2m0an0vcg1iwk.amplifyapp.com`) — no need for a placeholder/come-back-later step.

**`TRUST_PROXY_HEADERS=true` is correct here specifically because App Runner's own load
balancer sets `X-Forwarded-For` itself** — this is the one deployment target where enabling
that flag doesn't open up IP spoofing (see the comment in `RateLimitFilter.java`).

Note the values above go into the App Runner service definition as plain environment
variables (visible to anyone with IAM access to describe the service, encrypted at rest).
Fine for a solo project matching the local `.env` risk posture already in use; if you want
tighter isolation later, swap `RuntimeEnvironmentVariables` for `RuntimeEnvironmentSecrets`
referencing AWS Secrets Manager ARNs — same JSON shape, different field name.

Check status and grab the service URL once it's running:

```bash
aws apprunner describe-service --region $BACKEND_REGION \
  --service-arn $(aws apprunner list-services --region $BACKEND_REGION --query "ServiceSummaryList[?ServiceName=='$APPRUNNER_SERVICE'].ServiceArn" --output text) \
  --query "Service.{Status:Status,Url:ServiceUrl}"
```

Status goes `OPERATION_IN_PROGRESS` → `RUNNING` (a few minutes). Once running:

```bash
curl https://<ServiceUrl-from-above>/actuator/health
```

## 4. Point the frontend at the new backend

In the Amplify Console (Amplify was connected via GitHub, not CLI zip upload — see
[frontend/README.md](frontend/README.md#deploying-to-aws-amplify)), go to your app →
**Environment variables** and set:

```text
VITE_API_BASE_URL=https://<your-apprunner-service-url>
```

Then trigger a redeploy (Console → your app → "Redeploy this version", or push a commit —
Amplify redeploys on every push to the connected branch).

Visit `https://main.d2m0an0vcg1iwk.amplifyapp.com` and confirm the dashboard loads real data.

## Redeploying the backend after a code change

```bash
docker buildx build --platform linux/amd64 \
  -t $AWS_ACCOUNT_ID.dkr.ecr.$BACKEND_REGION.amazonaws.com/$ECR_REPO:latest \
  --push .
aws apprunner start-deployment --region $BACKEND_REGION \
  --service-arn $(aws apprunner list-services --region $BACKEND_REGION --query "ServiceSummaryList[?ServiceName=='$APPRUNNER_SERVICE'].ServiceArn" --output text)
```

## Triggering an ingest by hand

`/ingest` accepts `POST` only (it used to be `GET`; any external scheduler calling it must be
changed too):

```bash
curl -X POST -H "X-Ingest-Key: $INGEST_KEY" https://<your-apprunner-service-url>/ingest
```

## Database migrations

Flyway applies `src/main/resources/db/migration` on boot, then Hibernate checks the result
against the entities (`ddl-auto=validate`) and stops the app if they don't match.

The production database was built by `ddl-auto=update`, before Flyway. On the first boot with
Flyway, `baseline-on-migrate` sees a non-empty schema with no history, creates one table
(`flyway_schema_history`) with a single "version 1" baseline row, and does **not** run
`V1__baseline.sql`. No existing table or row is changed. Running the app locally with a `.env`
that points at production does the same thing, so do the checks below before that too.

### Before the first Flyway deploy

1. Compare the production schema. The session is read-only; run it with the same user the app
   uses. Connection values come from `.env`, and `psql` prompts for the password:

   ```bash
   PGOPTIONS='-c default_transaction_read_only=on' psql -h <host> -U <DB_USERNAME> -d <dbname>
   ```

   ```sql
   -- Expect: version 10 to 18, schema "public", can_create = t, flyway_history empty
   select current_setting('server_version') as version, current_schema() as schema,
          has_schema_privilege(current_schema(), 'CREATE') as can_create,
          to_regclass('flyway_schema_history') as flyway_history;

   select table_name, column_name, data_type, is_nullable, is_identity
   from information_schema.columns
   where table_schema = current_schema()
     and table_name in ('asteroid', 'close_approach', 'risk_snapshot')
   order by table_name, column_name;

   select conrelid::regclass as table_name, conname, pg_get_constraintdef(oid)
   from pg_constraint
   where connamespace = current_schema()::regnamespace and contype in ('p', 'f')
   order by 1, 2;

   -- Keep these to compare after the deploy
   select (select count(*) from asteroid) as asteroids,
          (select count(*) from close_approach) as approaches,
          (select count(*) from risk_snapshot) as snapshots;
   ```

   Every column below must be there with this type. All are nullable except the three `id`s,
   which are also the only identity columns:

   | Table | Columns |
   |---|---|
   | `asteroid` | `id` bigint, `nasa_id` character varying, `name` character varying, `estimated_diameter_min_km` double precision, `estimated_diameter_max_km` double precision, `is_potentially_hazardous` boolean |
   | `close_approach` | `id` bigint, `asteroid_id` bigint, `approach_date` date, `miss_distance_km` double precision, `relative_velocity_kmh` double precision, `orbiting_body` character varying |
   | `risk_snapshot` | `id` bigint, `asteroid_id` bigint, `close_approach_id` bigint, `impact_energy_mt` double precision, `calculated_at` timestamp without time zone |

   Constraints: a primary key on each `id`, and the foreign keys
   `fke0syye82cy6mc8s3cs3mlja5u` (`close_approach.asteroid_id`),
   `fki62ll3ydu0ydp0558gd4r9gjk` (`risk_snapshot.asteroid_id`) and
   `fkd95jiojxqjbejminqyjnrt2xu` (`risk_snapshot.close_approach_id`).

   An extra nullable `risk_snapshot.risk_score` is expected: it predates `impact_energy_mt`, and
   `update` never drops columns. Extra columns don't stop the app. A missing column or a
   different type does, so stop and fix that first.

2. Take an RDS snapshot, and keep the current image under a second tag, because deploying
   overwrites `latest`:

   ```bash
   aws rds create-db-snapshot --region ca-central-1 \
     --db-instance-identifier <your-db-instance> --db-snapshot-identifier neowatch-pre-flyway

   REPO=$AWS_ACCOUNT_ID.dkr.ecr.$BACKEND_REGION.amazonaws.com/$ECR_REPO
   docker buildx imagetools create -t $REPO:pre-flyway $REPO:latest
   ```

After the deploy, the logs should say `Successfully baselined schema with version: 1`, and the
row counts should match step 1 (unless an ingest ran in between).

### Rolling back

If the new version fails to start, App Runner keeps serving the old one. To go back after a
successful deploy, point `latest` at the old image and redeploy:

```bash
docker buildx imagetools create -t $REPO:latest $REPO:pre-flyway
aws apprunner start-deployment ...   # as in "Redeploying the backend" above
```

The database needs no change: the old version ignores `flyway_schema_history`. Leave that table
in place, so a later Flyway deploy carries on from it. Restoring the RDS snapshot is only for
actual data damage.

## Before this is truly public

- [ ] `INGEST_KEY` set to a real secret (not left blank)
- [ ] `ALLOWED_ORIGINS` set to the real Amplify domain, not `localhost` or `*`
- [ ] `TRUST_PROXY_HEADERS=true` (App Runner sets `X-Forwarded-For` itself — this is safe here)
- [ ] RDS security group: confirm it isn't wide open to `0.0.0.0/0` on 5432 — it's currently
      internet-reachable (that's how local dev connects to it), which is how App Runner's
      default networking reaches it too, but the security group should still scope to known
      ranges where practical
- [ ] A custom domain via Route 53 (+ Amplify's built-in ACM cert management) instead of the
      raw `amplifyapp.com` / App Runner URLs (optional, not required for any of the above to work)

## Rough cost

App Runner's 0.5 vCPU / 1 GB instance bills per second while running, roughly $10-20/month
at low, steady traffic — it does not scale to zero. (App Runner's smallest tier, 0.25 vCPU /
0.5 GB, isn't enough for this app: under that CPU quota, JVM + Hibernate + Tomcat startup
took over a minute in testing, long enough to blow past App Runner's health-check grace
window and fail the deployment — 0.5 vCPU is the practical minimum here.) RDS and Redis
costs are whatever you're already paying for those; Amplify Hosting is unaffected since
it's already deployed.
