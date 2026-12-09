# Architecture

## Purpose

A reference application for entity-metamodel. Each part either exercises the library in a realistic
setting or is something a realistic application of this kind needs. Parts that show nothing of the
library stay small and optional.

## Building blocks

| Block | Technology | Notes |
|---|---|---|
| API | OpenAPI 3.1 document → generated Spring WebFlux interfaces | contract first; the document is the source |
| Application | Spring Boot 4.2, WebFlux, Java 25 | reactive end to end |
| Queries | entity-metamodel 2.0.0-RC1 from Maven Central | typed `FluentSelect` over generated metamodels |
| Persistence | PostgreSQL 19, Spring Data R2DBC; Flyway over JDBC for migrations only | one `node` table for folders and files |
| File bytes | an S3-compatible store (Versity Gateway locally) | metadata in PostgreSQL, bytes in S3 |
| Identity | Keycloak (OIDC); the application is an OAuth 2 resource server | tokens validated for issuer, audience and authorized party |
| Observability | Micrometer → Prometheus → Grafana; structured (ECS) logs | `/actuator/prometheus` |

## Modules

```
workspace-contract  →  workspace-app  ←  workspace-domain
   (generated API)      (Spring Boot)      (entities + generated metamodels)
```

`workspace-domain` depends on nothing web. `workspace-contract` holds nothing hand-written.

## Data model

| Table | Holds | Written by |
|---|---|---|
| `company` | one row per Keycloak organization, found by its alias; inserting one creates its root folder | the seed (migration role) |
| `node` | folders and files in one table, so a folder's listing is one index-ordered query; a company's items sit under one nameless root, and a name is unique among a folder's live children | the seed, until write operations exist |
| `app_user` | one row per user, keyed by the token's `sub`, created on the first request of a caller with an API role | the application |
| `acl.access_policy` | an access level on one item for callers whose attributes contain the policy's; a company's default sits on its root | the seed, until policy operations exist |

Every table carries `company_id`, and every foreign key includes it, so no row can point into
another company. Trashing a node sets `deleted_at`; nothing is ever deleted. An item under a trashed
folder gets no access, so no read returns it.

**Row security.** On `node` and `acl.access_policy`, the application role sees only the rows of the
company its transaction sets, and nothing when none is set. This catches a statement that forgets
the company predicate; every statement still carries one. It does not stop code that can run
arbitrary SQL, since that code can set the company itself. A missing setting reads as missing data,
not as an error.

`company` and `app_user` have no row security: the caller's company and user are looked up before
the company is known. A statement on `app_user` must carry the company predicate itself. A trigger
inserts a new company's root folder with the inserting role's rights, so today only the migration
role, which the policies do not bind, can create a company.

**Two database roles.** `workspace_migrator` owns the schema and runs Flyway. `workspace_app` serves
requests: it reads `company`, `node`, `acl.access_policy` and the views `acl.caller` and
`acl.node_permission`, and writes only `app_user`. Neither is a superuser.

## Who sees what

- **Company:** from the token's organization claim. A token with no organization, several, or one
  the database does not know gets 401.
- **Roles:** `list`, `read`, `write`, `delete` and `assign`, client roles of `workspace-api`, each
  including the ones before it. The contract names each operation's role and generates the check. A
  caller with no role gets 403 before the application looks them up.
- **Permissions per item** (visible, list, read, write, delete, assign) come from the view
  `acl.node_permission`, for the caller named in the transaction's settings. A policy matches a
  caller whose attributes contain its own. Scopes fold from the top down, and a policy never lowers
  the owner of its scope or of a folder above it. The role caps the level; an owner always sees
  their own items.
- **The top level** lists the root's folders the caller may see.
- **Not found and not allowed look the same:** an absent, trashed or foreign item, a file where a
  folder is expected, and a folder the caller may not list all get 404 `item-not-found`.

The permission view is joined into each listing statement, not applied afterwards, so hidden rows
never shorten a page. The application reads no groups or memberships and calls no Keycloak Admin
API.

## Listings

### Order and paging

Listings page by keyset, folders first, in the order `sort` names: name, size, modified or type (the
media kind), either way, optionally followed by name either way. A single key breaks ties by name.
Each of the fourteen orders is a `ListingOrder` constant with its own index. A key or pair not
offered gets 400 `unsupported-sort`.

Every column of an order runs one way, so a page resumes after its anchor with one row comparison in
the index condition; `ListingKeyset` builds it from the order's own columns. A name cannot be
reversed, so the other columns turn around it: `node` stores `kind_rank_reversed`,
`size_bytes_reversed`, `modified_at_reversed` and `media_kind_reversed` as generated columns. They
are stored rather than index expressions because under row security PostgreSQL gives an index only
leakproof conditions. Comparing plain columns is leakproof; negating one is not, and an expression
index would make every page read the folder from its start. The plan tests therefore run as the
application role, never as the tables' owner.

A page with a successor carries `nextCursor`, 76 URL-safe characters: a format version, the id of
the page's last item, and an HMAC-SHA256 keyed hash of the caller, company, folder and order. It
holds no name and nothing that identifies the caller. A cursor never grants access: every page
checks access again, and the cursor's item must still be visible to the caller in that folder. It
need not still match the filters; the next page resumes after its place in the order.

| Misuse | Answer |
|---|---|
| tampered, not a cursor, signed with another key, or its item is trashed, moved or no longer visible | 400 `invalid-cursor` |
| reused by another caller, on another folder, or between a folder and the top level | 400 `cursor-of-another-query` |

Paging takes no snapshot: an item renamed or moved between pages may be skipped or listed twice.

### Query parameters

A parameter the operation does not declare gets 400 `invalid-request`, with the first one named in
the problem's `parameter` member; a misspelt filter must not act as no filter. The declared names
come from the generated handler. The rule covers only the application's controllers, so the actuator
keeps its own parameters (`includedNames` on the management port). The exception handler is unscoped
on purpose: it only shapes error bodies, and the actuator's errors never reach it.

### Filters

The listings take flat named filters joined by `and`: `sizeGte`, `sizeLte`, `createdFrom` and
`modifiedFrom` (inclusive), `createdBefore` and `modifiedBefore` (exclusive), `mediaKind`,
`contentType` and `contentTypePrefix`. An item matches only on properties it has. A folder has
creation and modification times but no size, media kind or content type, so the date filters can
list it and the others cannot, and it carries no `sizeBytes`.

Content types follow RFC 6838's name grammar, are stored in lower case and compare in either case; a
`_` in a prefix matches only itself. Bounds that exclude each other give an empty page. A filtered
page seeks on its order's index and filters the rows it reads. The cursor binds the filters that are
set, so a cursor reused under other filters gets `cursor-of-another-query`. An unfiltered cursor
stays valid when the API gains a filter.

### Name search

`q` matches names by pg_trgm word similarity, so a misspelling still finds its file. The threshold,
0.4, is a startup option of every connection (`spring.r2dbc.properties.options`). Up to about three
characters it acts as a prefix match on any word of the name. Without a sort the closest match comes
first, folders still first, ties by name; with a sort, `q` only filters.

There is no trigram index. The match operators are not leakproof, so under row security the
application role could not use one, and it would slow every write for nothing. A search filters the
rows of its folder, and a closest-first page sorts the matches, the one order not read from an
index. Its cost is bounded by the folder's children. The search text is bound, never part of the
SQL, and it travels in the URL.

### User metadata

An item carries a flat map of strings: at most 20 pairs, a key of 1 to 128 characters without a
colon, a value of at most 256. The database enforces it. `metadata=key:value`, up to five times,
lists items holding every pair; folders match on their own metadata. Each value is bound whole, so
it may contain commas; several pairs are several parameters.

The match is jsonb containment. Key and value are bound and the database builds the JSON, so the
application parses none of it. No index serves it, for the same reason as search: containment is not
leakproof. Pairs travel in the URL, so metadata is not for confidential data.

Metadata needs `read`. A caller who may only list an item sees an empty map, and a metadata search
finds only items the caller can read. Creator and last modifier need only `list`.

## The subtree and the tree

`GET /folders/{id}/descendants` pages through everything below a folder. `GET /folders/{id}/tree`
returns the folders below it as a bounded tree. Both hold what browsing reaches: the children of the
folder and of every live folder below it that the caller may list. An item below a folder the caller
may not list is in neither, just as it is in no children listing. The tests use the folder-by-folder
walk of children listings as their oracle.

### The walk

The walk is a database function, `acl.listable_folders`, next to the permission view it must agree
with. It reads each listable folder's path once and passes that access down to the children. The
permission view would read the path again for every item, which measured ten times slower on a
subtree. A view cannot take an argument, so `acl.subtree_permission` offers every folder as
`root_id`; a query names one root and the walk runs once, as a plan test checks.

Both walks end even on a folder that is its own ancestor. No operation creates one, but the schema
does not forbid it, so the walk up stops after 1,000 folders and the walk down refuses beyond 1,000
levels. Otherwise such a row would keep every statement that met it running.

### The subtree

The subtree takes the same `sort`, filters, `q` and `metadata` as a children listing, folders first
across the whole subtree, and each item carries its `parentId`. A page after the first checks its
cursor's item by id only, that it is live and visible. Checking it is still in the subtree would
walk the subtree again on every page, and the cursor is already bound to caller, folder and query.

No index can order across folders, so every page reads and sorts the whole subtree: about 6 µs an
item as the application role, 140 ms a page over 22,000 items and 1.4 s over 222,000. Nothing caps a
subtree's size. If larger ones are needed, the fix is to store each item's deciding scope.

**Read limits.** Such a read holds a connection that long, and all companies share one pool of ten.
`SubtreeReadLimits` admits one subtree read per caller and three per instance
(`workspace.subtree.reads-per-caller`, `reads-per-instance`). The next is refused before it takes a
connection: 429 `too-many-subtree-reads` for the caller, 503 `subtree-reads-at-capacity` for the
instance, each with `Retry-After: 2`, the slowest measured read rounded up
(`workspace.subtree.retry-after`). On 222,000 files, a 14 ms listing took 2.0 s behind ten
concurrent subtree reads without the limits, and 21 ms with them. The counts are per instance. A
statement timeout would not have helped: each of those reads ends within 1.4 s.

**Statement timeout.** Every application connection starts with `statement_timeout=20s`
(`spring.r2dbc.properties.options`), ten times the slowest measured read. It covers a read that does
not end, such as one stuck behind a lock or over a far larger subtree: the server cancels it, and
the connection and slot come back together. The request gets 500, because PostgreSQL's code 57014
does not say whether a retry would help. The bound is per statement; a page runs up to three, and
only the last reads the subtree. The driver sends the setting as a startup parameter, which a pooler
such as PgBouncer refuses unless told to track it.

**Cancellation.** A read keeps its slot until it ends, not until its client leaves. PostgreSQL runs
an abandoned statement to the end (measured: still active a second after the client gave up). When
slots were freed on cancellation, one caller aborting each request ran ten statements at once, the
whole pool. `SubtreeReadLimits` therefore shields the read from the client's cancellation. The cost:
a caller who abandons a subtree read waits for it to end before the next, at most the statement
timeout and 1.4 s on the largest subtree measured.

**Read timeout.** The server can only cancel what it can reach. A connection that goes silent, as
after a failover without a reset, would hold its slot until a restart, and the driver has no read
timeout. So the read has a last bound, `workspace.subtree.read-timeout`, 70 s: longer than a page's
three statements can take, so it never abandons a statement the server is still running.

### The tree

The tree holds folders only, nearest level first and each level by name, to a `depth` of 1 to 10
(default 2) and up to `workspace.tree.folder-limit` folders (1,000). It holds whole levels: if the
next level would pass the limit, it is left out and `truncated` is true. A folder with more
subfolders than the limit therefore has an empty, truncated tree; its children listing pages through
them.

The walk goes one level at a time and stops at the limit, so whole levels and the cost bound hold by
construction. A recursive query would not guarantee them: its level-by-level output is an
implementation detail. Measured: 22 ms for 110 folders, about 150 ms at the limit, at depth 4 and 10
alike. Each folder says whether it has subfolders the caller may list (`acl.folder_branch`), so a
client shows an expander only where needed and loads a deeper part as that folder's tree.

## Operating notes

**Migrations.** The migrations that add these columns and indexes rewrite `node` and build each
index in one transaction, holding the table throughout. That is fine for an empty or small database,
which is all this application has. Before upgrading a populated one, move the index builds to
non-transactional migrations with `create index concurrently`.

There is no `lock_timeout`: the application writes no item, so only a migration locks `node`. A read
waits for it up to the statement timeout and then gets 500. A migration holding the lock longer
breaks listings on the instances still running until it ends, so on a real-sized table it belongs
outside application start-up. Migrations use their own connection and have no timeout.

**Index cost.** Every index slows writes to `node`, so each order must earn its index. Two numbers
decide it: `workspace_listings_total{order="…"}` counts pages served per order (a key alone and the
same key followed by `name` count as one), and `pg_stat_user_indexes.idx_scan` counts scans of each
index by any statement. Drop an order's index only when both show it unused over a meaningful
period; `idx_scan` counts from the last statistics reset. The four indexes that enforce a rule
(`node_pkey`, `node_live_name`, `node_one_root`, `node_company_id_node_id_key`) stay regardless.

**Prepared statements.** Listings depend on reused prepared statements: the driver caches them per
connection, and PostgreSQL then runs a generic plan without replanning. With fresh plans forced on
every execution, listing throughput halved. Anything that defeats the cache does the same: turning
off the driver's statement cache, a pooler that drops prepared statements between transactions, or
connections so short-lived that each plans anew.
