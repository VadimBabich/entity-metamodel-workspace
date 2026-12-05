# Architecture

## Purpose

A reference application for entity-metamodel. Each part exists either to exercise the library in a
realistic setting or because a realistic application of this kind needs it. Parts that show nothing
of the library are kept small and optional.

## Building blocks

| Block | Technology | Notes |
|---|---|---|
| API | OpenAPI 3.1 document → generated Spring WebFlux interfaces | contract first; the document is the source |
| Application | Spring Boot 4.2, WebFlux, Java 25 | reactive end to end |
| Queries | entity-metamodel 2.0.0-RC1 from Maven Central | typed `FluentSelect` over generated metamodels |
| Persistence | PostgreSQL 18, Spring Data R2DBC; Flyway over JDBC for migrations only | one `node` table for folders and files |
| File bytes | an S3-compatible store (Versity Gateway locally) | metadata in PostgreSQL, bytes in S3 |
| Identity | Keycloak (OIDC); the application is an OAuth 2 resource server | tokens validated for issuer, audience and authorized party |
| Observability | Micrometer → Prometheus → Grafana; structured (ECS) logs | `/actuator/prometheus` |

## Modules

```
workspace-contract  →  workspace-app  ←  workspace-domain
   (generated API)      (Spring Boot)      (entities + generated metamodels)
```

`workspace-domain` depends on nothing web; `workspace-contract` holds nothing hand-written.

## Data model

| Table | Holds | Written by |
|---|---|---|
| `company` | one row per Keycloak organization, found by its alias; creating one creates its root folder | the seed (migration role) |
| `node` | folders and files in one table, so a folder's listing is one index-ordered query; a company's items sit under one nameless root, and a name is unique among a folder's live children | the seed, until write operations exist |
| `app_user` | one row per user, keyed by the token's `sub`, created on the first request of a caller who holds an API role | the application |
| `acl.access_policy` | an access level on one item for the callers whose attributes contain the policy's; a company's default sits on its root | the seed, until policy operations exist |

Every table carries `company_id`, and each foreign key includes it, so a row cannot point into
another company. Trashing a node sets `deleted_at`; a node is never deleted. An item under a trashed
folder is hidden from every read: the permission view gives it no access.

`node` and `acl.access_policy` also have row security: the application role reads only the rows of
the company its transaction sets, and nothing without one. It guards against a statement that
forgets the company predicate, which every statement still carries. It does not guard against code
that can run arbitrary SQL, because such code can set the company itself. Without the setting a
statement reads nothing rather than failing, so a forgotten setting shows as missing data.

`company` and `app_user` stay outside it, because the caller's company and user are looked up before
the company is known; a statement on `app_user` must carry the company predicate itself. A new
company's root folder is inserted by a trigger with the inserting role's rights, so only the
migration role, which the policies do not bind, can create a company today.

**Two database roles.** `workspace_migrator` owns the schema and runs Flyway. `workspace_app` serves
requests: it reads `company`, `node`, `acl.access_policy` and the views `acl.caller` and
`acl.node_permission`, and writes only `app_user`. Neither is a superuser.

## Who sees what

- **The company** comes from the token's organization claim. A token naming no organization,
  several, or one the database does not know is refused with 401.
- **The API's roles** are `list`, `read`, `write`, `delete` and `assign`, client roles of
  `workspace-api`, each including the ones before it. The contract names each operation's role and
  generates its check; a caller holding no role is refused with 403 before the application looks
  them up.
- **Each item's permissions** (visible, list, read, write, delete, assign) come from the view
  `acl.node_permission`, for the caller the transaction's settings name. A policy matches a caller
  whose attributes contain its own; scopes fold from the top down, and a policy never lowers the
  owner of its scope or of a folder above it. The caller's role caps the level, and an owner always
  sees their own items.
- **The top level** lists the root's folders the caller may see.
- **Not found and not allowed answer alike:** an absent, trashed or foreign item, a file where a
  folder is expected, and a folder the caller may not list all answer 404 `item-not-found`.

The permission view is joined into each listing statement, not applied afterwards, so a page is
never shortened by rows the caller may not see. The application reads no groups or memberships and
calls no Keycloak Admin API.

The walk up a folder's path stops after 1,000 folders. No operation makes a folder its own ancestor,
but the schema does not forbid it; without the bound, such a row would keep every statement that met
it running.

## Paging

Listings page by keyset: folders first, then by name, then by id, read from an index in that order.
`ListingOrder` holds the order and the row comparison that resumes it, built from one column list.

A page that has a successor carries `nextCursor`, 76 URL-safe characters: a format version, the id
of the page's last item, and a keyed hash of the caller, the company, the folder and the order,
signed with HMAC-SHA256. It holds no name and no readable identifier of the caller. The cursor never
authorises: every page runs the access condition again, and the item the cursor points after must
still be listed for the caller.

| Misuse | Answer |
|---|---|
| tampered, not a cursor, signed with another key, or its item is trashed, moved or no longer visible | 400 `invalid-cursor` |
| reused by another caller, on another folder, or between a folder and the top level | 400 `cursor-of-another-query` |

Paging takes no snapshot: an item renamed or moved between pages may be skipped or listed twice.

## Open decisions

- the storage model for file versions (write-once object keys on an unversioned bucket);
- the S3-compatible store used for local development and tests;
- the browser UI and how it authenticates.
