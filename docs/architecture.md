# Architecture

## Purpose

A reference application for entity-metamodel. Each part either exercises the library in a realistic
setting or is something an application of this kind needs. Parts that show nothing of the library
stay small and optional.

## Building blocks

| Block | Technology | Notes |
|---|---|---|
| API | OpenAPI 3.1 → generated Spring WebFlux interfaces | contract first; served as written at `/openapi/workspace.yaml`, Swagger UI at `/docs/index.html`; ids are opaque strings |
| Application | Spring Boot 4.2, WebFlux, Java 25 | reactive end to end |
| Queries | entity-metamodel 2.0.0-RC1 from Maven Central | typed `FluentSelect` over generated metamodels |
| Persistence | PostgreSQL 19, Spring Data R2DBC; Flyway over JDBC for migrations only | one `node` table for folders and files |
| File bytes | S3-compatible store (Versity Gateway locally) | metadata in PostgreSQL, bytes in S3 |
| Identity | Keycloak (OIDC); the application is an OAuth 2 resource server | tokens checked for issuer, audience and authorized party |
| Observability | Micrometer → Prometheus → Grafana; ECS logs | `/actuator/prometheus`, series tagged `application`, latency as a histogram; see `docs/logging.md` |

## Modules

```
workspace-contract  →  workspace-app  ←  workspace-domain
   (generated API)      (Spring Boot)      (entities + generated metamodels)
```

`workspace-domain` depends on nothing web. `workspace-contract` holds nothing hand-written.

## Data model

| Table | Holds | Written by |
|---|---|---|
| `company` | one row per Keycloak organization, found by alias; inserting one creates its root folder | the seed |
| `node` | folders and files in one table, so a listing is one index-ordered query; each company has one nameless root holding folders only; names are unique among a folder's live children | the seed |
| `app_user` | one row per token `sub`, created on a caller's first request with an API role | the application |
| `acl.access_policy` | an access level on one item for callers whose attributes contain the policy's; the company default sits on the root | the seed |
| `version` | one immutable content state of a file; the newest sets the file's size and last modification through a trigger | the seed |
| `blob` | one stored object's key, written once | the seed |

Every table carries `company_id` and every foreign key includes it, so no row can point into another
company. Trashing sets `deleted_at`; nothing is deleted. Items under a trashed folder get no access.

**Row security** on `node`, `acl.access_policy`, `version` and `blob` shows the application role
only the company its transaction sets, and nothing when none is set. It catches a statement that
forgets the company predicate, though every statement still carries one; it cannot stop code that
runs arbitrary SQL. A missing setting reads as missing data, not an error. `company` and `app_user`
have none, because they are read before the company is known, so a statement on `app_user` carries
the predicate itself.

**Two database roles.** `workspace_migrator` owns the schema and runs Flyway. `workspace_app` reads
`company`, `node`, `acl.access_policy`, `version` and the `acl` views, writes only `app_user`, and
has no grant on `blob`. Neither is a superuser. The root-folder and newest-version triggers run with
the inserting role's rights and write `node`, so until write operations exist only the migration
role creates companies and versions.

## Who sees what

- **Company** comes from the token's organization claim. None, several, or an unknown one: 401.
- **Roles** `list`, `read`, `write`, `delete`, `assign` are client roles of `workspace-api`, each
  including the ones before it. The contract names each operation's role; a caller with none gets
  403 before the application looks them up.
- **Per-item permissions** come from the view `acl.node_permission` for the caller named in the
  transaction. A policy matches a caller whose attributes contain its own. Scopes fold top-down, a
  policy never lowers the owner of its scope or a folder above it, the role caps the level, and an
  owner always sees their own items.
- **The top level** lists the root's folders the caller may see.
- **Shared with me** lists what the caller may see, through the item's own policy or as owner, in a
  folder they may not list. It names no parent. `acl.shared_permission` decides each candidate's
  folder once; joining `acl.node_permission` directly would compute every item of the company. Each
  page computes the whole list: about 60 ms for 10,000 shared of 20,000 items, 290 ms for 50,000 of
  100,000.
- **An item by id** answers what a listing would, names its parent only when the caller may list it,
  and adds the current version when the caller may read the file and the view is not `BASIC`. Its
  ETag hashes the JSON the caller receives, permissions included; a matching `If-None-Match` gets
  304, which saves the transfer, not the query.
- **A file's versions** come a page at a time, newest first, with the total. A folder is not found;
  a file the caller may see but not read gets 403.
- **Not found and not allowed look the same:** an absent, trashed or foreign item, a file where a
  folder is expected, and a folder the caller may not list all get 404 `item-not-found`.

The permission view is joined into each listing statement, so hidden rows never shorten a page. The
application reads no groups and calls no Keycloak Admin API.

## Listings

### Order and paging

Listings page by keyset, folders first, by name, size, modified or media kind, either way,
optionally followed by name. A single key breaks ties by name. Each of the fourteen orders is a
`ListingOrder` with its own index; anything else gets 400 `unsupported-sort`.

Every column of an order runs one way, so a page resumes after its anchor with one row comparison
(`ListingKeyset`). Names cannot be reversed, so `node` stores reversed copies of the other columns
as generated columns (`kind_rank_reversed`, `size_bytes_reversed`, `modified_at_reversed`,
`media_kind_reversed`). They are stored, not index expressions, because under row security
PostgreSQL gives an index only leakproof conditions: comparing columns is leakproof, negating one is
not, and an expression index would read the folder from its start on every page. The plan tests
therefore run as the application role, never the owner.

`nextCursor` is 76 URL-safe characters: a format version, the last item's id, and an HMAC-SHA256 of
caller, company, folder, order and the filters that are set. It identifies no caller and grants
nothing: each page checks access again, and the cursor's item must still be visible in that folder.

| Misuse | Answer |
|---|---|
| tampered, not a cursor, signed with another key, or its item trashed, moved or hidden | 400 `invalid-cursor` |
| another caller, folder or filter set, or a folder's cursor at the top level | 400 `cursor-of-another-query` |

Paging takes no snapshot: an item renamed or moved between pages may be skipped or listed twice.

### Query parameters

An undeclared parameter gets 400 `invalid-request` naming it in the problem's `parameter` member, so
a misspelt filter never acts as no filter. The rule covers only the application's controllers; the
actuator keeps its own parameters. The error handler is unscoped on purpose: it only shapes error
bodies, and actuator errors never reach it.

### Filters

Flat named filters, joined by `and`: `sizeGte`, `sizeLte`, `createdFrom`/`modifiedFrom` (inclusive),
`createdBefore`/`modifiedBefore` (exclusive), `mediaKind`, `contentType`, `contentTypePrefix`.
Several values of one list filter match any; several `metadata` pairs must all hold. A folder has
times but no size, media kind or content type, so only the date filters can match it. Bounds that
exclude each other give an empty page.

Content types follow RFC 6838, are stored lower case and compare in either case; `_` in a prefix
matches only itself. A filtered page seeks on its order's index, except under a content-type prefix,
which scans the folder's rows and sorts them (`ListingPlanIT`). An unfiltered cursor stays valid
when the API gains a filter.

### Name search

`q` matches names by pg_trgm word similarity, threshold 0.4 set per connection
(`spring.r2dbc.properties.options`), so a misspelling still finds its file; up to about three
characters it acts as a word-prefix match. Without a sort the closest match comes first, folders
still first; with a sort, `q` only filters. The text is bound, never part of the SQL.

There is no trigram index: the operators are not leakproof, so the application role could not use
one, and it would slow every write. A search costs at most its folder's children.

### User metadata

At most 20 string pairs per item, keys of 1–128 characters without a colon, values up to 256; the
database enforces it. `metadata=key:value`, up to five times, lists items holding every pair. Each
pair is bound whole, so a value may contain commas, and matched by jsonb containment built by the
database. No index serves it, for the same reason as search. Pairs travel in the URL, so metadata is
not for confidential data.

Metadata needs `read`: a caller who may only list an item sees an empty map, and a metadata search
finds only readable items. Creator and modifier need only `list`.

## The subtree and the tree

`GET /folders/{id}/descendants` pages through everything below a folder; `GET /folders/{id}/tree`
returns its folders as a bounded tree. Both hold exactly what browsing reaches, and the tests check
them against a folder-by-folder walk of children listings.

### The walk

`acl.listable_folders` sits next to the permission view it must agree with. It reads each listable
folder's path once and passes access down; the view would read the path per item, ten times slower.
`acl.subtree_permission` offers every folder as `root_id`, and a query naming one root runs the walk
once. A folder that is its own ancestor cannot be created, but the schema allows it, so the walk up
stops after 1,000 folders and the walk down refuses beyond 1,000 levels.

### The subtree

The subtree takes the same `sort`, filters, `q` and `metadata` as a children listing, and each item
carries its `parentId`. A later page checks its cursor's item by id only, since checking subtree
membership would walk the subtree again.

No index orders across folders, so every page reads and sorts the whole subtree: about 140 ms over
22,000 items and 1.4 s over 222,000. Nothing caps a subtree's size; if larger ones are needed, store
each item's deciding scope.

**Read limits.** All companies share a pool of ten connections. `SubtreeReadLimits` admits one
subtree read per caller and three per instance, refusing the next before it takes a connection: 429
`too-many-subtree-reads` or 503 `subtree-reads-at-capacity`, with `Retry-After: 2`, the slowest
measured read rounded up (`workspace.subtree.*`). Behind ten concurrent subtree reads a 14 ms
listing took 2.0 s without the limits and 21 ms with them; a statement timeout would not have
helped, since each read ends within 1.4 s.

The shared list has its own budget (`SharedItemReadLimits`, `workspace.shared-items.*`, 429
`too-many-shared-item-reads`, 503 `shared-item-reads-at-capacity`), so slow subtree reads cannot
take its slots. Forty of one caller's shared-list reads in flight slowed another caller's top-level
listing from about 17 ms to 131 ms on 20,201 items.

**Statement timeout.** Every connection starts with `statement_timeout=20s`, ten times the slowest
measured read; a stuck read is cancelled and its connection and slot come back. The request gets
500, since code 57014 does not say whether a retry helps. A pooler such as PgBouncer must be told to
track this startup parameter.

**Cancellation.** A read keeps its slot until it ends, not until its client leaves, because
PostgreSQL runs an abandoned statement to the end. Freeing slots on cancellation let one caller fill
the pool by aborting requests. The cost: a caller who abandons a subtree read waits for it before
the next.

**Read timeout.** A connection that goes silent, as after a failover, would hold its slot forever,
and the driver has no read timeout. `workspace.subtree.read-timeout`, 70 s, is the last bound:
longer than a page's three statements can take.

### The tree

Folders only, nearest level first and each level by name, to a `depth` of 1–10 (default 2) and at
most `workspace.tree.folder-limit` folders (1,000). It holds whole levels: a level that would pass
the limit is left out and `truncated` is true, so a folder with more subfolders than the limit has
an empty, truncated tree and its children listing pages through them. The walk goes one level at a
time, which a recursive query would not guarantee; about 150 ms at the limit. Each folder says
whether it has listable subfolders (`acl.folder_branch`), so a client shows an expander only where
needed.

## Operating notes

**Migrations.** The index migrations rewrite `node` in one transaction, which is fine for a small
database. Before upgrading a populated one, move index builds to `create index concurrently`. There
is no `lock_timeout`: only a migration locks `node`, and a read waits for it up to the statement
timeout, then gets 500. On a real-sized table, run migrations outside application start-up; they use
their own connection and have no timeout.

**Index cost.** Every index slows writes, so each order must earn its index. Drop one only when both
`workspace_listings_total{order="…"}` (a key alone and the key followed by `name` count as one) and
`pg_stat_user_indexes.idx_scan` (counted since the last statistics reset) show it unused over a
meaningful period. The four indexes that enforce a rule (`node_pkey`, `node_live_name`,
`node_one_root`, `node_company_id_node_id_key`) stay.

**Prepared statements.** Listings rely on the driver's per-connection statement cache and
PostgreSQL's generic plans; forcing fresh plans halved throughput. A disabled cache, a pooler that
drops prepared statements, or very short-lived connections cost the same.
