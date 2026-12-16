# URL Shortener — API & Architecture Documentation

## 1. Endpoints Reference

All endpoints are public (no authentication required). Errors return a consistent JSON `ErrorResponse` payload.

---

### 1.1 Shorten a Long URL
- **Method & Path:** `POST /api/urls`
- **Rate Limited:** Yes (per client IP via `RateLimitInterceptor` + `SlidingWindowRateLimiter`, default 20 requests / 60 seconds).
- **Request Body (`ShortenRequest`):**
  ```json
  {
    "originalUrl": "https://example.com/very/long/path?param=value",
    "customAlias": "my-link-2026",
    "expiryDays": 7
  }
  ```
  - `originalUrl` (required): `http://` or `https://`, max 2048 characters, no whitespace/control characters, and cannot point to this service's own origin (`app.base-url`) to prevent redirect chains/loops.
  - `customAlias` (optional): 4–20 characters (`[a-zA-Z0-9-]`), cannot start/end with `-`, cannot be a reserved route (`api`, `error`, `actuator`, `health`, `static`, `favicon`, `index`).
  - `expiryDays` (optional): integer `1..3650` (mutually exclusive with `expiresAt`).
  - `expiresAt` (optional): ISO-8601 `LocalDateTime` in the future, e.g. `"2027-01-15T12:00:00"` (mutually exclusive with `expiryDays`).
- **Response Body (`ShortenResponse`):**
  ```json
  {
    "shortCode": "21",
    "shortUrl": "http://localhost:8080/21",
    "originalUrl": "https://example.com/very/long/path?param=value",
    "createdAt": "2026-12-12T15:30:00.123456",
    "expiresAt": "2026-12-19T15:30:00.123456",
    "clickCount": 0,
    "reused": false
  }
  ```
- **Status Codes:**
  - `201 Created` — New short URL created.
  - `200 OK` — Existing non-expired short URL reused (`reused: true`).
  - `400 Bad Request` — Invalid URL, invalid custom alias, or invalid expiry.
  - `409 Conflict` — Requested `customAlias` already exists.
  - `429 Too Many Requests` — Rate limit exceeded (includes `Retry-After` header).
- **Example `curl`:**
  ```bash
  curl -X POST http://localhost:8080/api/urls \
    -H "Content-Type: application/json" \
    -d '{"originalUrl":"https://spring.io/projects/spring-boot","expiryDays":30}'
  ```
- **Data Structures & Algorithms Used:**
  - `ConcurrentHashMap<String, Deque<Long>>` (`ArrayDeque<Long>`) for per-IP sliding window rate limiting (`O(1)` amortized).
  - `char[62]` lookup array in `Base62Encoder` (`O(log_62(id))`).
  - MySQL B-Tree unique index `uk_url_mapping_short_code` (`O(log N)`).
  - Caffeine `Cache<String, CachedUrl>` (W-TinyLFU + `ConcurrentHashMap`) populated on write (`O(1)`).
- **Internal Step-by-Step Flow:**
  1. `RateLimitInterceptor` extracts client IP (`X-Forwarded-For` or `remoteAddr`) and checks `SlidingWindowRateLimiter.isAllowed(ip)`.
  2. `UrlValidator` validates URL length (`<= 2048`), `http`/`https` scheme, host presence, and optional `customAlias` format.
  3. `UrlServiceImpl.resolveExpiry` validates that at most one of `expiryDays` / `expiresAt` is set and that `expiresAt` is in the future.
  4. If neither `customAlias` nor expiry is specified, checks `findFirstByOriginalUrlOrderByCreatedAtDesc(normalizedUrl)`. If a non-expired mapping exists, caches it and returns `200 OK` with `reused=true`.
  5. If `customAlias` is specified, checks `existsByShortCode(customAlias)` and persists directly (throwing `409 Conflict` on duplicate).
  6. Otherwise, generates a random 5-character Base62 code via `Base62Encoder.randomCode(5)`, verifies uniqueness via `existsByShortCode` (retrying up to 10 times on collision or `DataIntegrityViolationException`), and inserts the row.
  7. Writes `(shortCode -> CachedUrl)` into the Caffeine cache and returns `201 Created`.

---

### 1.2 Redirect to Original URL
- **Method & Path:** `GET /{shortCode}` (regex constrained to `[a-zA-Z0-9-]+` so static files like `/index.html` are unaffected)
- **Request Params:** Path variable `shortCode`.
- **Response:** Empty body with `Location: <originalUrl>` header.
- **Status Codes:**
  - `302 Found` — Redirects to original URL.
  - `404 Not Found` — `shortCode` does not exist.
  - `410 Gone` — Link has expired (`expiresAt` is in the past).
- **Example `curl`:**
  ```bash
  curl -i http://localhost:8080/21
  ```
- **Data Structures & Algorithms Used:**
  - Caffeine `Cache<String, CachedUrl>` (`O(1)` average lookup, W-TinyLFU eviction).
  - MySQL unique B-Tree index `uk_url_mapping_short_code` on cache miss (`O(log N)`).
  - Bounded `ThreadPoolTaskExecutor` (`clickTrackingExecutor`) for async click-count updates so redirects never block on DB writes.
- **Internal Step-by-Step Flow:**
  1. `RedirectController` passes `shortCode` to `UrlServiceImpl.resolveUrl(shortCode)`.
  2. Checks `urlCache.getIfPresent(shortCode)`.
  3. On **cache hit**: if `cached.isExpired()`, invalidates the cache entry and throws `UrlExpiredException` (`410 Gone`). Otherwise triggers `clickTrackingService.recordClick(shortCode)` asynchronously and returns `cached.originalUrl()`.
  4. On **cache miss**: queries `repository.findByShortCode(shortCode)`. Throws `UrlNotFoundException` (`404`) if absent, or `UrlExpiredException` (`410`) if expired.
  5. Stores `CachedUrl` in Caffeine, triggers async `recordClick(shortCode)`, and returns `302 Found`.

---

### 1.3 Get Link Statistics
- **Method & Path:** `GET /api/urls/{shortCode}/stats`
- **Request Params:** Path variable `shortCode`.
- **Response Body (`UrlStatsResponse`):**
  ```json
  {
    "shortCode": "21",
    "shortUrl": "http://localhost:8080/21",
    "originalUrl": "https://spring.io/projects/spring-boot",
    "clickCount": 42,
    "createdAt": "2026-12-12T15:30:00.123456",
    "expiresAt": "2027-01-11T15:30:00.123456",
    "lastAccessedAt": "2026-12-12T16:05:12.000000",
    "expired": false
  }
  ```
- **Status Codes:**
  - `200 OK`
  - `404 Not Found`
- **Example `curl`:**
  ```bash
  curl http://localhost:8080/api/urls/21/stats
  ```
- **Data Structures & Algorithms Used:** MySQL B-Tree lookup on `uk_url_mapping_short_code` (`O(log N)`).
- **Internal Step-by-Step Flow:** Reads the authoritative `UrlMapping` row from MySQL (bypassing the redirect cache so `clickCount` and `lastAccessedAt` are always fresh) and maps to `UrlStatsResponse`.

---

### 1.4 List Recent Links (Paginated)
- **Method & Path:** `GET /api/urls?page=0&size=10`
- **Query Params:** `page` (default `0`, clamped `>= 0`), `size` (default `10`, clamped `1..100`).
- **Response Body (`PagedUrlResponse`):**
  ```json
  {
    "content": [
      {
        "shortCode": "21",
        "shortUrl": "http://localhost:8080/21",
        "originalUrl": "https://spring.io/projects/spring-boot",
        "createdAt": "2026-12-12T15:30:00.123456",
        "expiresAt": null,
        "clickCount": 42,
        "reused": false
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 1,
    "totalPages": 1,
    "last": true
  }
  ```
- **Status Codes:** `200 OK`
- **Example `curl`:**
  ```bash
  curl "http://localhost:8080/api/urls?page=0&size=10"
  ```
- **Data Structures & Algorithms Used:** MySQL B-Tree index `idx_url_mapping_created_at` with `LIMIT/OFFSET` pagination (`O(log N + size)`).
- **Internal Step-by-Step Flow:** Clamps `page` and `size`, queries `findAllByOrderByCreatedAtDesc(PageRequest.of(safePage, safeSize))`, and maps entities to `PagedUrlResponse`.

---

### 1.5 Delete a Short Link
- **Method & Path:** `DELETE /api/urls/{shortCode}`
- **Request Params:** Path variable `shortCode`.
- **Response:** Empty body.
- **Status Codes:**
  - `204 No Content`
  - `404 Not Found`
- **Example `curl`:**
  ```bash
  curl -X DELETE http://localhost:8080/api/urls/21
  ```
- **Data Structures & Algorithms Used:** MySQL B-Tree lookup + delete (`O(log N)`) and Caffeine `cache.invalidate(shortCode)` (`O(1)`).
- **Internal Step-by-Step Flow:** Finds the entity by `shortCode` (throws `404` if missing), deletes the row from MySQL, and invalidates `shortCode` in Caffeine so subsequent redirects immediately return `404`.

---

## 2. End-to-End Flows (ASCII Diagrams)

### 2.1 Shorten Flow (`POST /api/urls`)
```
Client
  |
  | POST /api/urls { originalUrl, customAlias?, expiry? }
  v
RateLimitInterceptor (ConcurrentHashMap<IP, ArrayDeque<Timestamp>>)
  |-- [exceeded] --> 429 Too Many Requests + Retry-After
  v
UrlValidator (scheme http/https, len <= 2048, alias regex)
  |-- [invalid] ---> 400 Bad Request
  v
UrlServiceImpl.shortenUrl()
  |-- [no alias & no expiry & active existing row] --> Caffeine.put() --> 200 OK (reused=true)
  |-- [customAlias taken] ---------------------------> 409 Conflict
  |-- [customAlias free] ----------------------------> INSERT MySQL --> Caffeine.put() --> 201 Created
  |-- [auto-generate] -------------------------------> Base62Encoder.randomCode(5)
                                                       -> uniqueness check & INSERT --> Caffeine.put() --> 201 Created
```

### 2.2 Redirect Flow (`GET /{shortCode}`)
```
Client
  |
  | GET /{shortCode}
  v
RedirectController -> UrlServiceImpl.resolveUrl(shortCode)
  |
  +--> Caffeine Cache.getIfPresent(shortCode)
        |-- [HIT & not expired] --> @Async ClickTrackingService.recordClick() --> 302 Found (Location)
        |-- [HIT & expired] ------> Caffeine.invalidate() ----------------------> 410 Gone
        |
        |-- [MISS] --> MySQL findByShortCode(shortCode)
                         |-- [not found] --> 404 Not Found
                         |-- [expired] ----> 410 Gone
                         |-- [valid] ------> Caffeine.put()
                                             --> @Async ClickTrackingService.recordClick()
                                             --> 302 Found (Location)
```

---

## 3. Short Code Generation & Duplicate Handling

### 3.1 Base62 Random Short Code Generation (`Base62Encoder`)
- **Alphabet (`char[62]`):** `0-9` (0–9), `A-Z` (10–35), `a-z` (36–61).
- **Auto-Generated Codes (when Custom Alias is blank):**
  - Uses `SecureRandom` via `Base62Encoder.randomCode(5)` to produce a 5-character alphanumeric string (`62^5 = 916,132,832` possible codes) instead of sequential numbers (`1`, `2`, `3`, ...).
  - Unpredictable and uniform in length, while remaining compact and URL-safe.
- **Collision Handling:**
  - `UrlServiceImpl.saveWithRandomCode` checks `existsByShortCode(candidate)` and also catches `DataIntegrityViolationException` from the unique DB constraint, retrying up to 10 times.
- **Base62 ID Encoding Helper (`Base62Encoder.encode`):**
  - `Base62Encoder` also provides deterministic `encode(long)` / `decode(String)` in `O(log_62(id))` time (for example, `125 -> "21"` since `2 * 62^1 + 1 * 62^0 = 125`).

### 3.2 Duplicate Long URL Handling
- **Choice:** When a client submits an `originalUrl` **without** a `customAlias` and **without** an expiry, and an active (non-expired) mapping already exists for that exact URL, the service **reuses** the existing `shortCode` and returns `200 OK` with `"reused": true`.
- **Rationale:** Prevents unbounded duplicate rows for popular links while still allowing callers who explicitly ask for a `customAlias` or custom `expiresAt`/`expiryDays` to get a dedicated short link.

---

## 4. Data Structures, Caching, Rate Limiting & Complexity

| Component | Data Structure | Time Complexity | Purpose |
|---|---|---|---|
| `Base62Encoder` | `char[62]` array + `StringBuilder` | `O(log_62(id))` | Fast, allocation-light ID-to-code conversion |
| `UrlValidator.RESERVED_ALIASES` | `Set.of(...)` (immutable hash set) | `O(1)` | Rejects aliases that shadow `/api`, `/error`, etc. |
| `CacheConfig` (Caffeine) | `Cache<String, CachedUrl>` (W-TinyLFU) | `O(1)` average | Hot `shortCode -> originalUrl` lookup avoiding DB reads on redirect |
| `SlidingWindowRateLimiter` | `ConcurrentHashMap<String, Deque<Long>>` (`ArrayDeque`) | `O(1)` amortized | Per-IP sliding window enforcement + scheduled idle-key cleanup |
| `ClickTrackingService` | `ThreadPoolTaskExecutor` (bounded queue) | `O(1)` enqueue | Asynchronous click count & `last_accessed_at` update off the redirect path |
| MySQL `url_mapping` | B-Tree indexes | `O(log N)` | Fast unique lookup (`short_code`), expiry filtering (`expires_at`), and recent-links sorting (`created_at`) |

---

## 5. Database Schema & Indexes

Defined in [schema.sql](src/main/resources/schema.sql):
- `uk_url_mapping_short_code` (`UNIQUE KEY` on `short_code`): enforces uniqueness at the DB level and provides `O(log N)` lookups on cache miss, stats, and delete.
- `idx_url_mapping_expires_at` (`KEY` on `expires_at`): supports fast filtering or batch cleanup of expired links.
- `idx_url_mapping_created_at` (`KEY` on `created_at`): accelerates `ORDER BY created_at DESC` for paginated recent-links queries.
- `idx_url_mapping_original_url` (`KEY` on `original_url(255)`): accelerates duplicate-URL checks without indexing the full 2048-char column.

---

## 6. Running the Project

1. **Create the MySQL database** (or let `createDatabaseIfNotExist=true` create it automatically):
   ```sql
   SOURCE src/main/resources/schema.sql;
   ```
2. **Set environment variables** (PowerShell example):
   ```powershell
   $env:DB_URL = "jdbc:mysql://localhost:3306/url_shortener?createDatabaseIfNotExist=true&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
   $env:DB_USERNAME = "root"
   $env:DB_PASSWORD = "your_mysql_password"
   ```
3. **Run the application:**
   ```powershell
   mvn spring-boot:run
   ```
4. **Open the UI:** Navigate to `http://localhost:8080`.
