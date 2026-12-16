# URL Shortener on Google Cloud (GCP) — Implementation, Throughput & CI/CD Guide

This guide translates the **URL Shortener on Google Cloud — Final Architecture & Cost Summary** (`URL_Shortener_GCP_Architecture_Summary.pdf`) into a concrete engineering blueprint for upgrading and deploying the current `d:\URL-Shortner` Spring Boot application onto 100% Google Cloud Platform (GCP).

**Target Scale:** 1–2M requests/month baseline, burst-capable to **2,000–5,000+ req/sec** (`p95 < 50 ms`, `< 0.5%` error rate).

---

## 1. Architecture Overview & Codebase Mapping

### 1.1 Target Zero-SPOF GCP Architecture

```text
                       +-------------------+
                       |     Cloud DNS     |
                       | Anycast 100% SLA  |
                       +---------+---------+
                                 |
                                 v
               +-----------------------------------+
               | Global External Application LB    |
               | + Cloud CDN (Multi-PoP Edge)      |
               |   99.99% SLA | Auto Zone Failover |
               +----+-------------------------+----+
                    |                         |
        Cache HIT   |                         | Cache MISS (GET /{code}, POST /api/urls, /)
    (302 / Static)  v                         v
                 Client        +------------------------------+
                               |   Multi-Zone Cloud Run       |
                               |   (Stateless Spring Boot)    |
                               |   Zone A & Zone B (Active)   |
                               |   + Caffeine L1 (<0.1 ms)    |
                               +-------+--------------+-------+
                                       |              |
                          L1 Miss      |              | Writes / L2 Miss
                                       v              v
                     +-------------------+     +------------------------------+
                     |  Memorystore      |     |   Cloud SQL (PostgreSQL 16)  |
                     |  Redis Standard   |     |   Regional HA                |
                     |  HA (~1 ms)       |     |   Primary (Writes)           |
                     +-------------------+     |     +--> Read Replicas (~2ms)|
                                               +------------------------------+
```

### 1.2 Mapping Current Local Stack to GCP Production Stack

| Layer | Current Local (`d:\URL-Shortner`) | Target GCP Architecture | Key Change Required |
|---|---|---|---|
| **Runtime** | Java 17 | **Java 21+ with Virtual Threads** | `spring.threads.virtual.enabled=true` |
| **Compute** | Single local JVM (`8080`) | **Cloud Run** (Multi-Zone Active-Active) | Containerize via multi-stage `Dockerfile` |
| **Edge & CDN** | None (direct to Tomcat) | **Cloud DNS + Global ALB + Cloud CDN** | Add `Cache-Control` headers for `302` & static assets |
| **L1 Cache** | Caffeine (`10,000` keys, 10 min) | **Caffeine L1** (`<0.1 ms`, 60s TTL) | Shorten TTL so multi-instance deletes converge fast |
| **L2 Cache** | None | **Redis L2** (`~1 ms`, Memorystore HA or `e2-micro`) | Add `spring-boot-starter-data-redis` lookup & invalidation |
| **Database** | Local MySQL 8 | **Cloud SQL PostgreSQL 16** (Primary + Read Replicas) | Swap driver, add `AbstractRoutingDataSource` for R/W split |
| **Rate Limiter** | In-JVM `ConcurrentHashMap` | **Redis Distributed Sliding Window** | Move `SlidingWindowRateLimiter` state to Redis Lua/Sorted Set |
| **Click Tracking** | `@Async` SQL `UPDATE` per click | **Redis `HINCRBY` + Scheduled Batch Flush** | Avoid write lock contention on PostgreSQL at 5,000 req/sec |

---

## 2. Throughput & Latency Analysis (Frontend, Backend, Cache, Database)

### 2.1 Layer-by-Layer Capacity & Latency

| Layer | Typical Latency | Sustained Throughput | Primary Bottleneck | Scaling Lever |
|---|---|---|---|---|
| **Cloud DNS + Global ALB + Cloud CDN** | 5–15 ms (edge PoP) | **100,000+ req/sec** | Cache-Control headers & TTL | Increase `s-maxage` on hot `302` redirects & static assets |
| **Frontend Static UI** (`/`, `/styles.css`, `/app.js`) | < 10 ms (CDN hit) | **100,000+ req/sec** (CDN) / ~3,000 req/sec (Cloud Run) | Egress & cold starts | Serve via Cloud CDN (or offload to Cloud Storage bucket) |
| **Backend: Cloud Run (Spring Boot Java 21)** | 1–4 ms (compute) | **~500–1,200 req/sec per 1 vCPU instance**; **5,000+ req/sec** across 6–10 instances | CPU (JSON/TLS) & DB pool connections | Auto-scale `min-instances=1..2`, `max-instances=20`, `concurrency=250` |
| **L1 Cache: Caffeine (in-JVM)** | **< 0.1 ms** | **1,000,000+ ops/sec per instance** | JVM heap (`512 MB–1 GB`) | Tune `maximumSize` (e.g., `50,000` entries) |
| **L2 Cache: Redis (Memorystore / VM)** | **~1 ms** (VPC) | **50,000–100,000+ ops/sec** (Memorystore HA) / **~15,000–25,000 ops/sec** (`e2-micro`) | Network I/O & single-threaded Redis CPU | Use pipelining, connection pooling (Lettuce), or Memorystore tier |
| **Database: Cloud SQL PostgreSQL** | **~1–2 ms** (B-tree index) | **~1,500–4,000 reads/sec** per Read Replica; **~300–1,000 writes/sec** on Primary (`db-f1-micro` is lower: ~100–300 writes/sec) | Disk IOPS, `max_connections`, row locks on `click_count` | Read/write splitting + batch click flushing + HikariCP tuning |

### 2.2 Traffic Math at 5,000 req/sec (100:1 Read/Write Ratio)

Assuming **4,950 redirects/sec** (`GET /{shortCode}`) and **50 shorten writes/sec** (`POST /api/urls`):

1. **Cloud CDN (Edge):** Absorbs ~60–80% of repeat hot redirects (`~3,000–3,960 req/sec`) before they ever reach Cloud Run.
   - *Note:* If exact real-time click counts are required for every redirect, disable CDN caching on `GET /{shortCode}` (`Cache-Control: no-store`) and let **Caffeine L1 + Redis L2** handle the full 4,950 req/sec at `< 1.5 ms` backend latency.
2. **Caffeine L1 (In-JVM):** Handles ~70–85% of the remaining backend reads in `< 0.1 ms` with zero network hops.
3. **Redis L2:** Handles ~90% of L1 misses (~150–450 req/sec) in `~1 ms`.
4. **PostgreSQL Read Replicas:** Receive only **cold cache misses** (~15–50 reads/sec), well within even a small instance's capacity (`~2 ms` B-tree lookup on `uk_url_mapping_short_code`).
5. **PostgreSQL Primary:** Receives **50 `INSERT`s/sec** plus **1 batch `UPDATE` every 10 seconds** for aggregated click counts instead of 4,950 individual `UPDATE` statements/sec.

### 2.3 Frontend Throughput & Payload Profile

The existing static UI in `src/main/resources/static/` (`index.html`, `styles.css`, `app.js`) has:
- **Zero framework bundle overhead** (~15 KB uncompressed, ~5 KB gzipped total across all 3 files).
- **100% cacheable at Cloud CDN** when served with `Cache-Control: public, max-age=3600` (or `immutable` with content-hashed filenames).
- **API calls from UI:** `GET /api/urls?page=0&size=8` hits the PostgreSQL Read Replica (via `@Transactional(readOnly = true)`), keeping the Primary free for writes.

### 2.4 Budget Tiers vs. Throughput (from Architecture Summary PDF)

| Tier | Est. Monthly Cost | Compute / LB | Cache & DB | Expected Throughput | Best For |
|---|---|---|---|---|---|
| **$10/mo Always-Free Ultra-Lean** | **~$1–$5/mo** (max $10 cap) | Always-Free Cloud Run (2M req/mo, built-in HTTPS LB) + Cloud DNS (~$1) | Caffeine L1 + Redis & PostgreSQL on 1 Always-Free `e2-micro` VM ($0) | **1–2M req/mo** (~100–300 sustained RPS; bursts to ~1,000 RPS on L1 hits) | Post-trial production under $10/mo (single-node DB, no multi-zone HA) |
| **Lean 100% GCP** | **~$42–$58/mo** | Cloud DNS (~$2) + Global LB & CDN (~$20) + Cloud Run (~$5–15) | Redis on `e2-micro` (~$7) + Caffeine L1 + Cloud SQL `db-f1-micro` Primary (~$12) | **2,000–5,000 req/sec** (with CDN + L1/L2 caching) | $300 90-day free trial load testing |
| **Zero-SPOF Regional HA** | **~$130–$190/mo** | Cloud DNS (~$2) + Global LB & CDN (~$20) + Multi-Zone Cloud Run (~$15–25) | Memorystore Redis Standard HA (~$55–70) + Cloud SQL Regional HA Primary + Standby + 1–2 Read Replicas (~$40–70) | **5,000+ req/sec** with automatic zone failover | Full production HA (fits in $300 trial) |

---

## 3. Backend Implementation Guide (Upgrading `d:\URL-Shortner`)

### 3.1 Upgrade to Java 21 + Virtual Threads & PostgreSQL + Redis

Update `pom.xml`:
- Set `<java.version>21</java.version>`.
- Replace `com.mysql:mysql-connector-j` with `org.postgresql:postgresql`.
- Add `org.springframework.boot:spring-boot-starter-data-redis` and `org.flywaydb:flyway-core` + `org.flywaydb:flyway-database-postgresql`.

Enable virtual threads in `application-gcp.properties`:
```properties
spring.threads.virtual.enabled=true
spring.jpa.open-in-view=false
spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect
```

### 3.2 PostgreSQL Schema (`V1__init.sql` for Flyway)

PostgreSQL replaces `BIGINT AUTO_INCREMENT` with `BIGINT GENERATED ALWAYS AS IDENTITY` and uses standard B-tree indexes (with `varchar_pattern_ops` or hash/B-tree on `original_url` for exact matches):

```sql
CREATE TABLE IF NOT EXISTS url_mapping (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    original_url VARCHAR(2048) NOT NULL,
    short_code VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at TIMESTAMPTZ NULL,
    click_count BIGINT NOT NULL DEFAULT 0,
    last_accessed_at TIMESTAMPTZ NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_url_mapping_short_code ON url_mapping (short_code);
CREATE INDEX IF NOT EXISTS idx_url_mapping_expires_at ON url_mapping (expires_at);
CREATE INDEX IF NOT EXISTS idx_url_mapping_created_at ON url_mapping (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_url_mapping_original_url ON url_mapping (original_url);
```

### 3.3 Read/Write Splitting via `AbstractRoutingDataSource`

To route `@Transactional(readOnly = true)` methods (`resolveUrl`, `getStats`, `listRecentUrls`) to Cloud SQL Read Replicas and write methods (`shortenUrl`, `deleteUrl`, click batch flush) to the Primary:

```java
public enum DataSourceType {
    PRIMARY, REPLICA
}

public class ReadWriteRoutingDataSource extends AbstractRoutingDataSource {
    @Override
    protected Object determineCurrentLookupKey() {
        return TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            ? DataSourceType.REPLICA
            : DataSourceType.PRIMARY;
    }
}
```

Configure `LazyConnectionDataSourceProxy` as the primary `@Bean DataSource` wrapping `ReadWriteRoutingDataSource` so Spring resolves the transaction `readOnly` flag *before* acquiring a HikariCP connection.

### 3.4 Implementing 3-Tier Caching (Edge + Caffeine L1 + Redis L2)

1. **L1 (Caffeine):** Keep `CacheConfig` with a short `expireAfterWrite(60, TimeUnit.SECONDS)` so deletes/expiries propagate across all Cloud Run instances within 1 minute.
2. **L2 (Redis):** Serialize `CachedUrl` (`originalUrl`, `expiresAt`) as JSON under key `url:{shortCode}` with TTL = `min(linkRemainingTtl, 24h)`.
   - On `resolveUrl(shortCode)`:
     1. Check **Caffeine L1** (`<0.1 ms`).
     2. On miss, check **Redis L2** (`~1 ms`); if hit, populate Caffeine L1.
     3. On L2 miss, query **PostgreSQL Read Replica** (`~2 ms`); populate both Redis L2 and Caffeine L1.
   - On `deleteUrl(shortCode)`: delete from PostgreSQL Primary, call `redisTemplate.delete("url:" + shortCode)`, and call `urlCache.invalidate(shortCode)`.
3. **Edge (Cloud CDN):**
   - If using CDN redirect caching, add `Cache-Control: public, s-maxage=300` (capped to remaining expiry) in `RedirectController`:
     ```java
     return ResponseEntity.status(HttpStatus.FOUND)
         .cacheControl(CacheControl.maxAge(Duration.ofSeconds(300)).cachePublic())
         .location(URI.create(originalUrl))
         .build();
     ```
   - *Trade-off:* Edge-cached `302` responses do not reach Cloud Run, so per-click counts on CDN hits are not incremented unless you use Cloud Logging/Monitoring analytics or set `Cache-Control: no-store`.

### 3.5 Distributed Click Tracking & Rate Limiting (Redis)

- **Click Tracking at 5,000 req/sec:** Replace direct SQL `UPDATE` per redirect in `ClickTrackingService` with:
  1. `redisTemplate.opsForHash().increment("clicks:pending", shortCode, 1L)` and `redisTemplate.opsForHash().put("clicks:last_seen", shortCode, Instant.now().toString())`.
  2. A `@Scheduled(fixedDelay = 10_000)` job atomically renames/drains `clicks:pending` and executes a JDBC `batchUpdate` against the PostgreSQL Primary.
- **Distributed Rate Limiting:** Replace `ConcurrentHashMap` in `SlidingWindowRateLimiter` with a Redis Lua script (`ZREMRANGEBYSCORE` + `ZCARD` + `ZADD` + `PEXPIRE` on key `ratelimit:{ip}`) so the 20 req/min limit is enforced globally across all Cloud Run instances.

### 3.6 Production Multi-Stage `Dockerfile`

Place `d:\URL-Shortner\Dockerfile`:

```dockerfile
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline -B
COPY src ./src
RUN mvn clean package -DskipTests -B

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S appgroup && adduser -S appuser -G appgroup
USER appuser
COPY --from=build /app/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-XX:+UseZGC", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
```

---

## 4. Frontend Implementation & Serving Strategy

The frontend in [src/main/resources/static/](file:///d:/URL-Shortner/src/main/resources/static/index.html) (`index.html`, `styles.css`, `app.js`) is served directly by Spring Boot:

1. **Serving via Cloud Run + Cloud CDN:**
   Add static resource cache headers in `application-gcp.properties`:
   ```properties
   spring.web.resources.cache.cachecontrol.max-age=3600
   spring.web.resources.cache.cachecontrol.cache-public=true
   ```
   Cloud CDN caches `/styles.css` and `/app.js` at edge PoPs globally, reducing Cloud Run traffic to API + dynamic redirect misses only.
2. **Dynamic `APP_BASE_URL`:** Set `APP_BASE_URL=https://sho.rt` (your Cloud DNS domain) on Cloud Run so `UrlServiceImpl` returns `https://sho.rt/{code}` and `UrlValidator` blocks self-shortening against `sho.rt`.
3. **Optional Cloud Storage Offload:** At very high UI traffic, upload `static/*` to a public Cloud Storage bucket behind the same Global ALB URL map (`/`, `/styles.css`, `/app.js` -> GCS backend bucket; `/api/*` and `/{shortCode}` -> Cloud Run Serverless NEG).

---

## 5. CI/CD Pipeline & GCP Deployment

### 5.1 CI/CD Flow

```text
Git Push (main)
  |
  v
[1. Build & Test] ----> mvn test (JUnit + Mockito)
  |
  v
[2. Containerize] ----> docker build & push to Artifact Registry (sha tag)
  |
  v
[3. DB Migrate] ------> Flyway migrate against Cloud SQL Primary (via Cloud SQL Auth Proxy)
  |
  v
[4. Canary Deploy] ---> gcloud run deploy --no-traffic -> 10% -> 50% -> 100% traffic
  |
  v
[5. Smoke Test] ------> Verify /api/urls (200) & POST/GET/DELETE cycle (auto-rollback on fail)
```

### 5.2 GitHub Actions Workflow (`.github/workflows/deploy-gcp.yml`)

Uses **Workload Identity Federation** (no static JSON service-account keys):

```yaml
name: Build, Test & Deploy to GCP Cloud Run

on:
  push:
    branches: [main]

env:
  PROJECT_ID: ${{ secrets.GCP_PROJECT_ID }}
  REGION: us-central1
  SERVICE_NAME: url-shortener
  AR_REPO: url-shortener-repo

jobs:
  test-and-deploy:
    runs-on: ubuntu-latest
    permissions:
      contents: read
      id-token: write

    steps:
      - uses: actions/checkout@v4

      - name: Set up Java 21
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '21'
          cache: maven

      - name: Run Unit Tests
        run: mvn test -B

      - name: Authenticate to Google Cloud
        uses: google-github-actions/auth@v2
        with:
          workload_identity_provider: ${{ secrets.GCP_WIF_PROVIDER }}
          service_account: ${{ secrets.GCP_DEPLOY_SA }}

      - name: Set up Cloud SDK & Docker Auth
        uses: google-github-actions/setup-gcloud@v2
      - run: gcloud auth configure-docker ${{ env.REGION }}-docker.pkg.dev --quiet

      - name: Build & Push Container Image
        run: |
          IMAGE="${{ env.REGION }}-docker.pkg.dev/${{ env.PROJECT_ID }}/${{ env.AR_REPO }}/${{ env.SERVICE_NAME }}:${{ github.sha }}"
          docker build -t "$IMAGE" .
          docker push "$IMAGE"

      - name: Deploy Canary Revision (0% traffic)
        run: |
          IMAGE="${{ env.REGION }}-docker.pkg.dev/${{ env.PROJECT_ID }}/${{ env.AR_REPO }}/${{ env.SERVICE_NAME }}:${{ github.sha }}"
          gcloud run deploy ${{ env.SERVICE_NAME }} \
            --image="$IMAGE" \
            --region=${{ env.REGION }} \
            --platform=managed \
            --allow-unauthenticated \
            --no-traffic \
            --tag=canary \
            --vpc-connector=url-shortener-vpc-conn \
            --add-cloudsql-instances=${{ secrets.CLOUD_SQL_INSTANCE }} \
            --set-env-vars="SPRING_PROFILES_ACTIVE=gcp,APP_BASE_URL=${{ secrets.APP_BASE_URL }}" \
            --set-secrets="DB_PASSWORD=url-shortener-db-pass:latest"

      - name: Smoke Test Canary & Shift 100% Traffic
        run: |
          CANARY_URL=$(gcloud run services describe ${{ env.SERVICE_NAME }} --region=${{ env.REGION }} --format='value(status.traffic[?tag=="canary"].url)')
          curl -sf "${CANARY_URL}/api/urls?page=0&size=1" > /dev/null
          gcloud run services update-traffic ${{ env.SERVICE_NAME }} --region=${{ env.REGION }} --to-latest
```

### 5.3 Alternative: Google Cloud Build (`cloudbuild.yaml`)

```yaml
steps:
  - name: 'maven:3.9.9-eclipse-temurin-21'
    entrypoint: mvn
    args: ['test', '-B']
  - name: 'gcr.io/cloud-builders/docker'
    args: ['build', '-t', '${_REGION}-docker.pkg.dev/$PROJECT_ID/url-shortener-repo/url-shortener:$SHORT_SHA', '.']
  - name: 'gcr.io/cloud-builders/docker'
    args: ['push', '${_REGION}-docker.pkg.dev/$PROJECT_ID/url-shortener-repo/url-shortener:$SHORT_SHA']
  - name: 'gcr.io/google.com/cloudsdktool/cloud-sdk'
    entrypoint: gcloud
    args:
      - 'run'
      - 'deploy'
      - 'url-shortener'
      - '--image=${_REGION}-docker.pkg.dev/$PROJECT_ID/url-shortener-repo/url-shortener:$SHORT_SHA'
      - '--region=${_REGION}'
      - '--allow-unauthenticated'
substitutions:
  _REGION: us-central1
```

### 5.4 GCP Infrastructure Provisioning Commands (`gcloud`)

```bash
export PROJECT_ID="your-gcp-project-id"
export REGION="us-central1"
gcloud config set project $PROJECT_ID

# 1. Enable APIs
gcloud services enable run.googleapis.com sqladmin.googleapis.com redis.googleapis.com \
  artifactregistry.googleapis.com vpcaccess.googleapis.com secretmanager.googleapis.com \
  compute.googleapis.com dns.googleapis.com

# 2. Artifact Registry & Secret Manager
gcloud artifacts repositories create url-shortener-repo \
  --repository-format=docker --location=$REGION
echo -n "YOUR_STRONG_PG_PASSWORD" | gcloud secrets create url-shortener-db-pass --data-file=-

# 3. Serverless VPC Access Connector (required for Cloud Run -> Memorystore Redis)
gcloud compute networks vpc-access connectors create url-shortener-vpc-conn \
  --region=$REGION --network=default --range=10.8.0.0/28

# 4. Cloud SQL PostgreSQL (Lean tier; add --availability-type=REGIONAL for Zero-SPOF HA)
gcloud sql instances create url-shortener-pg \
  --database-version=POSTGRES_16 --tier=db-f1-micro --region=$REGION
gcloud sql databases create url_shortener --instance=url-shortener-pg
# Optional Read Replica for Zero-SPOF HA:
gcloud sql instances create url-shortener-pg-replica \
  --master-instance-name=url-shortener-pg --tier=db-f1-micro --region=$REGION

# 5. Memorystore Redis (Zero-SPOF HA tier; or use e2-micro VM for Lean/$10 mode)
gcloud redis instances create url-shortener-redis \
  --size=1 --region=$REGION --tier=standard --redis-version=redis_7_0

# 6. Global External ALB + Serverless NEG + Cloud CDN
gcloud compute network-endpoint-groups create url-shortener-neg \
  --region=$REGION --network-endpoint-type=serverless --cloud-run-service=url-shortener
gcloud compute backend-services create url-shortener-backend \
  --global --enable-cdn --cache-mode=USE_ORIGIN_HEADERS
gcloud compute backend-services add-backend url-shortener-backend \
  --global --network-endpoint-group=url-shortener-neg --network-endpoint-group-region=$REGION
gcloud compute url-maps create url-shortener-lb --default-service=url-shortener-backend

# 7. Billing Alerts ($50 / $100 / $250 during $300 trial, or $5 / $8 / $10 post-trial)
gcloud billing budgets create --billing-account=$BILLING_ACCOUNT_ID \
  --display-name="URL Shortener Trial Budget" --budget-amount=250USD \
  --threshold-rule=percent=0.2 --threshold-rule=percent=0.4 --threshold-rule=percent=1.0
```

---

## 6. Load Testing (`k6`) & 10-Day Rollout Plan

### 6.1 `k6` Load Test Script (`load-test.js`)

Matches the PDF's `500 -> 2,000 -> 5,000 req/sec` ramp target with `p95 < 50 ms` and `< 0.5%` errors:

```javascript
import http from 'k6/http';
import { check } from 'k6';

export const options = {
  scenarios: {
    redirects: {
      executor: 'ramping-arrival-rate',
      startRate: 500,
      timeUnit: '1s',
      preAllocatedVUs: 200,
      maxVUs: 2000,
      stages: [
        { target: 500, duration: '1m' },
        { target: 2000, duration: '2m' },
        { target: 5000, duration: '2m' },
        { target: 0, duration: '30s' },
      ],
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<50'],
    http_req_failed: ['rate<0.005'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'https://sho.rt';
const HOT_CODES = ['3FX55', 'Delete-BST']; // seed before running

export default function () {
  const code = HOT_CODES[Math.floor(Math.random() * HOT_CODES.length)];
  const res = http.get(`${BASE_URL}/${code}`, { redirects: 0 });
  check(res, {
    'status is 302': (r) => r.status === 302,
  });
}
```

Run: `k6 run -e BASE_URL=https://sho.rt load-test.js`

### 6.2 10-Day Implementation & Rollout Schedule (from PDF)

- **Days 1–3 (Backend & Data Layer):** Upgrade to Java 21 + Virtual Threads, switch to PostgreSQL + Flyway, add `AbstractRoutingDataSource` for read/write splitting, add Redis L2 cache + Redis click batching + Redis rate limiting, and containerize with `Dockerfile`.
- **Days 4–6 (GCP Provisioning & CI/CD):** Provision Cloud SQL, Redis (Memorystore or `e2-micro`), Cloud Run, Global ALB + Cloud CDN, Cloud DNS, configure GitHub Actions WIF deployment, and set billing alerts (`$50 / $100 / $250` or `$5 / $8 / $10` post-trial).
- **Days 7–10 (Load Testing & Observability):** Run `k6` (`500 -> 2,000 -> 5,000 req/sec`), verify `p95 < 50 ms` and `< 0.5%` error rate in Google Cloud Monitoring, and tune Cloud Run `concurrency` / HikariCP pool sizes / CDN `s-maxage`.
