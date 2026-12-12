# Architecture

## Purpose

A reference application for entity-metamodel. Each part either exercises the library in a realistic
setting or is something such an application needs; the rest stays small.

## Building blocks

| Block | Technology | Notes |
|---|---|---|
| API | OpenAPI 3.1 → generated Spring WebFlux interfaces | contract first; served at `/openapi/workspace.yaml`, Swagger UI at `/docs/index.html`; ids are opaque strings |
| Application | Spring Boot 4.2, WebFlux, Java 25 | reactive end to end |
| Queries | entity-metamodel 2.0.0-RC1 from Maven Central | typed `FluentSelect` over generated metamodels |
| Persistence | PostgreSQL 19, Spring Data R2DBC; Flyway over JDBC for migrations only | one `node` table for folders and files |
| File bytes | S3-compatible store (Versity Gateway locally) | metadata in PostgreSQL, bytes in S3 |
| Identity | Keycloak (OIDC); the application is an OAuth 2 resource server | issuer, audience and authorized party checked |
| Observability | Micrometer → Prometheus → Grafana; ECS logs | `/actuator/prometheus`, latency as a histogram; see `docs/logging.md` |

## Modules

```
workspace-contract  →  workspace-app  ←  workspace-domain
   (generated API)      (Spring Boot)      (entities + generated metamodels)
```

`workspace-domain` depends on nothing web; `workspace-contract` holds nothing hand-written.

## Data model

| Table | Holds | Written by |
|---|---|---|
| `company` | one row per Keycloak organization; inserting one creates its root folder | the seed |
| `node` | folders and files, so a listing is one index-ordered query; one nameless root per company, holding folders only; names unique among a folder's live children | the seed |
| `app_user` | one row per token `sub`, created on a caller's first request with an API role | the application |
| `acl.access_policy` | an access level on one item for callers whose attributes contain the policy's; the company default sits on the root | the seed |
| `version` | one immutable content state of a file; the newest sets the file's size and last change by trigger | the seed |
| `blob` | one stored object's key, written once | the seed |

Every table and foreign key carries `company_id`, so no row can point into another company. Trashing
sets `deleted_at`; nothing is deleted, and items under a trashed folder get no access.

**Row security** on `node`, `acl.access_policy`, `version` and `blob` shows the application role
only the company its transaction sets, and nothing when none is set. It backs up the company
predicate every statement still carries; it cannot stop code that runs arbitrary SQL. `company` and
`app_user` are read before the company is known, so they have none.

**Two database roles.** `workspace_migrator` owns the schema and runs Flyway. `workspace_app` reads
`company`, `node`, `acl.access_policy`, `version` and the `acl` views, and writes only `app_user`.
It cannot create companies or versions, whose triggers write `node`.

## Who sees what

- **Company** comes from the token's organization claim; none, several or an unknown one is 401.
- **Roles** `list`, `read`, `write`, `delete`, `assign` are client roles of `workspace-api`, each
  including the ones before it. Each operation names its role; a caller without one gets 403 before
  any lookup.
- **Item permissions** come from the view `acl.node_permission` for the transaction's caller. A
  policy matches a caller whose attributes contain its own. Scopes fold top-down; a policy never
  lowers the owner of its scope or a folder above it; the role caps the level; an owner always sees
  their own items. The view is joined into each listing, so hidden rows never shorten a page.
- **Shared with me** lists what the caller may see, by the item's own policy or as owner, in a
  folder they may not list, without a parent. `acl.shared_permission` decides each candidate's
  folder once, but every page computes the whole list: about 60 ms for 10,000 shared of 20,000
  items, 290 ms for 50,000 of 100,000.
- **An item by id** answers what a listing would, names its parent only when the caller may list it,
  and adds the current version for a readable file outside the `BASIC` view. Its ETag hashes the
  JSON the caller receives, permissions included; a matching `If-None-Match` saves the transfer, not
  the query.
- **A file's versions** come a page at a time, newest first, with the total. A folder is not found;
  a file the caller may see but not read gets 403.
- **Not found and not allowed look alike:** an absent, trashed or foreign item, the wrong kind, and
  a folder the caller may not list all get 404 `item-not-found`.

The application reads no groups and calls no Keycloak Admin API.

## Listings

### Order and paging

Listings page by keyset, folders first, by name, size, modified or media kind, either way,
optionally followed by name; one key breaks ties by name. Each of the fourteen orders is a
`ListingOrder` with its own index; anything else is 400 `unsupported-sort`.

Each order's columns run one way, so a page resumes after its anchor with one row comparison
(`ListingKeyset`). A name cannot be reversed, so `node` stores reversed copies of the other keys
(`*_reversed`). They are stored columns, not index expressions: under row security PostgreSQL gives
an index only leakproof conditions, and negation is not one. The plan tests therefore run as the
application role.

`nextCursor` is 76 URL-safe characters: a format version, the last item's id, and an HMAC-SHA256 of
caller, company, folder, order and filters. It grants nothing: each page checks access again, and
the cursor's item must still be visible there.

| Misuse | Answer |
|---|---|
| tampered, not a cursor, another key, or its item trashed, moved or hidden | 400 `invalid-cursor` |
| another caller, folder or filter set, or a folder's cursor at the top level | 400 `cursor-of-another-query` |

Paging takes no snapshot: an item renamed or moved between pages may be skipped or listed twice. An
unfiltered cursor stays valid when the API gains a filter.

### Query parameters

An undeclared parameter is 400 `invalid-request`, named in the `parameter` member, so a misspelt
filter never acts as no filter. The actuator keeps its own parameters.

### Filters

Named filters joined by `and`: `sizeGte`, `sizeLte`, `createdFrom`/`modifiedFrom` (inclusive),
`createdBefore`/`modifiedBefore` (exclusive), `mediaKind`, `contentType`, `contentTypePrefix`.
Values of one list filter match any; `metadata` pairs must all hold. A folder has times but no size,
kind or content type, so only the date filters match it.

Content types follow RFC 6838, are stored lower case and compare in either case. A filtered page
seeks on its order's index, except under a content-type prefix, which scans and sorts the folder
(`ListingPlanIT`).

### Name search

`q` matches names by pg_trgm word similarity, threshold 0.4 per connection, so a misspelling still
finds its file; up to about three characters it acts as a word-prefix match. Without a sort the
closest match comes first, folders still first; with one, `q` only filters.

No trigram index: its operators are not leakproof, so the application role could not use it, and it
would slow every write. A search costs at most its folder's children.

### User metadata

Up to 20 string pairs per item, keys of 1–128 characters without a colon, values up to 256, enforced
by the database. `metadata=key:value`, up to five times, lists items holding every pair, matched by
jsonb containment without an index. Pairs travel in the URL, so metadata is not for confidential
data. Metadata needs `read`; creator and modifier need only `list`.

## The subtree and the tree

`GET /folders/{id}/descendants` pages through everything below a folder; `GET /folders/{id}/tree`
returns its folders as a bounded tree. Both hold exactly what browsing reaches, checked against a
folder-by-folder walk in the tests.

### The walk

`acl.listable_folders` reads each listable folder's path once and passes access down; the permission
view would read it per item, ten times slower. A folder cannot be made its own ancestor, but the
schema allows it, so the walk up stops after 1,000 folders and the walk down refuses past 1,000
levels.

### The subtree

It takes the same `sort`, filters, `q` and `metadata` as a children listing, and each item carries
its `parentId`. A later page checks its cursor's item by id only; checking membership would walk the
subtree again.

No index orders across folders, so every page reads and sorts the whole subtree: about 140 ms over
22,000 items, 1.4 s over 222,000.

**Read limits.** All companies share a pool of ten connections. `SubtreeReadLimits` admits one
subtree read per caller and three per instance and refuses the next before it takes a connection:
429 `too-many-subtree-reads` or 503 `subtree-reads-at-capacity`, with `Retry-After: 2`. Behind ten
concurrent subtree reads a 14 ms listing took 2.0 s without the limits and 21 ms with them. The
shared list has its own budget (`SharedItemReadLimits`), so slow subtree reads cannot take its
slots.

**Statement timeout.** Every connection starts with `statement_timeout=20s`, ten times the slowest
measured read; a stuck read is cancelled with 500 and frees its connection and slot. A pooler such
as PgBouncer must track this startup parameter.

**Cancellation.** A read keeps its slot until it ends, not until its client leaves, because
PostgreSQL finishes an abandoned statement; freeing slots on cancellation let one caller fill the
pool by aborting requests.

**Read timeout.** The driver has none, so a connection that goes silent, as after a failover, would
hold its slot forever. `workspace.subtree.read-timeout`, 70 s, is the last bound.

### The tree

Folders only, nearest level first and each level by name, to a `depth` of 1–10 (default 2) and at
most `workspace.tree.folder-limit` folders (1,000). A level that would pass the limit is left out
and `truncated` is true; page a folder with more subfolders through its children. The walk goes one
level at a time, about 150 ms at the limit. Each folder says whether it has listable subfolders
(`acl.folder_branch`), so a client shows an expander only where needed.

## Operating notes

**Migrations.** The index migrations rewrite `node` in one transaction, fine for a small database;
before upgrading a populated one, build indexes `concurrently` and run migrations outside start-up.
There is no `lock_timeout`: a read waits for a migration up to the statement timeout.

**Index cost.** Every index slows writes, so each order must earn its own. Drop one only when
`workspace_listings_total{order="…"}` and `pg_stat_user_indexes.idx_scan` both show it unused over a
meaningful period. The four indexes that enforce a rule (`node_pkey`, `node_live_name`,
`node_one_root`, `node_company_id_node_id_key`) stay.

**Prepared statements.** Listings rely on the driver's statement cache and PostgreSQL's generic
plans; forcing fresh plans halved throughput. A disabled cache, a pooler that drops prepared
statements, or very short-lived connections cost the same.
