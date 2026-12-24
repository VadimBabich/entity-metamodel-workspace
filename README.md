# entity-metamodel workspace

[![CI](https://github.com/VadimBabich/entity-metamodel-workspace/actions/workflows/ci.yml/badge.svg)](https://github.com/VadimBabich/entity-metamodel-workspace/actions/workflows/ci.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/VadimBabich/entity-metamodel-workspace/badge)](https://scorecard.dev/viewer/?uri=github.com/VadimBabich/entity-metamodel-workspace)

The reference application for [entity-metamodel](https://github.com/VadimBabich/entity-metamodel),
typed queries for Spring Data R2DBC. It is a small document workspace (folders, files, versions,
tags, permissions) built the way an adopter would build it: Spring Boot 4.2, WebFlux, R2DBC,
PostgreSQL 19, an OpenAPI contract, Keycloak for identity. It is a demonstration, not a product, and
is not published to any package registry.

**Status:** the first cut's reads, and the first writes. Ten operations read the top-level
folders, a folder's children, everything below a folder, its folder tree, one item by id with an
ETag, the policies set on an item, the items shared with the caller, a file's versions, the trash,
and the state of a removal accepted for later. Eight write: create a folder, in a folder or at the
top level, rename or move an item, copy a file, replace an item's policies, move it to the trash,
restore it, and remove it for good; a job removes what was in the trash for 30 days. Two more follow a
user who left: the company's administrator marks them inactive or active again, and a stand-in then has
their place as an owner and can hand an item of theirs to another user. A user sees and changes only
their company's items
that their role and the access policies allow. Listings filter, search and page with a signed keyset
cursor.
[What it does not do yet](#what-it-does-not-do-yet) lists the gaps.

## Run it

Requirements: JDK 25, Docker.

```bash
./mvnw -B verify                                             # build, unit and integration tests
docker compose -f deploy/compose/compose.yaml up -d --wait   # PostgreSQL, Keycloak, S3
./mvnw -B clean package -DskipTests                          # exactly one application jar
export CURSOR_KEY=workspace-cursor-key-local-development-only
java -jar workspace-app/target/workspace-app-*.jar           # the API on :8080, management on :9091
```

`CURSOR_KEY` signs the paging cursors, must be at least 32 bytes, and has no default: a forgotten
key must not leave cursors signed with one anyone can read. Changing it invalidates every cursor
issued before.

A new database has no companies, so every request is refused until the
[demonstration data](deploy/compose/README.md#demonstration-data) is seeded. To run the whole stack,
application, Prometheus and Grafana included, seeded and checked end to end:

```bash
./mvnw -B clean package -DskipTests
deploy/compose/smoke-test.sh
```

| Service | Address | Development credentials |
|---|---|---|
| Application | http://localhost:8080; management on :9091, not published by the container | a bearer token from Keycloak |
| API documentation | http://localhost:8080/docs/index.html, the document at `/openapi/workspace.yaml` | none to read; a token to try an operation |
| Keycloak | http://localhost:8180, realm `workspace` | admin `admin`/`admin`; eight users in two organizations, password = user name ([list](deploy/compose/README.md#keycloak)) |
| PostgreSQL | localhost:15432 | `workspace_app`/`workspace-app-local-development-password`; migrations `workspace_migrator`/`workspace-migrator-local-development-password` ([roles](deploy/compose/README.md#database-roles)) |
| S3 (Versity Gateway) | http://localhost:7070 | `workspace`/`workspace-secret-key` |
| Prometheus | http://localhost:9090 | — |
| Grafana | http://localhost:3000 | `admin`/`admin` |

Every credential above is a default for a disposable local stack. Every id the API returns is an
opaque string: send it back as received, and never parse, order or build one.

## The library in this application

Each repository's queries live in a fragment that builds them from the generated metamodels. Every
listing joins the item to its row in the permission view, so access is decided in the same
statement:

```java
@Override
public Mono<Boolean> isListableFolder(long companyId, long folderId) {
  Condition liveFolder = liveIn(companyId)
      .and(Node__.ID.is(folderId))
      .and(Node__.KIND_RANK.is(Node.FOLDER));
  FluentSelect<Node> listableFolder = withPermissions()
      .where(liveFolder.and(NodePermission__.CAN_LIST.is(true)));

  LOG.atDebug()
      .addKeyValue("queryName", "isListableFolder")
      .addKeyValue("folderId", folderId)
      .addKeyValue("sqlPreview", () -> renderer.renderExistsProbe(listableFolder).preview())
      .log("query");

  return executor.exists(listableFolder);
}

private static FluentSelect<Node> withPermissions() {
  return FluentSelect.from(Node__.ENTITY)
      .join(NodePermission__.ENTITY).on(PermissionConditions.permissionOfTheItem())
      .alsoSelect(NodePermission__.ENTITY);
}
```

`Node__` and `NodePermission__` are generated at compile time, so a renamed column is a compile
error, not a runtime surprise. No derived query methods, no `@Query` strings.

What the first cut shows of the library, each backed by a test:

| Capability | Where |
|---|---|
| `slice`: a page and whether another follows, without a count | the listings and the subtree |
| Keyset paging in fourteen orders, each on its own index | `ListingOrder`, `ListingKeyset`, `SortedListingIT` |
| A row-comparison keyset over stored reversed columns, so mixed directions still seek under row security | `OrderColumn`, `ListingPlanIT` |
| The raw door with bound values: pg_trgm fuzzy search, its distance as an `ExpressionSort` and in the keyset | `NameSearch`, `OrderColumn.DISTANCE_TO_SEARCH`, `FuzzySearchIT` |
| The raw door over jsonb: metadata containment built by the database | `MetadataSearch`, `MetadataSearchIT` |
| A jsonb column read as a value type through a registered converter | `UserMetadata`, `ConversionConfigurationTest` |
| `exists` | listable-folder and cursor-anchor checks; with a raw condition, whether a folder would move into itself, `TreeMembership.liesWithin`, `ItemMoveIT` |
| A join that also selects the joined entity | each item with its permission row |
| One table joined twice by left outer join, read as an optional interface projection | creator and modifier from `app_user`, `NodeQueriesImpl.withActorNames`, `FolderListingIT` |
| A schema-qualified view as an entity | `acl.node_permission` as `NodePermission` |
| A schema-qualified table as an entity, its jsonb column a value type, listed with a left outer join | `acl.access_policy` as `AccessPolicy`, `AccessPolicyQueriesImpl`, `ItemPoliciesIT` |
| A record as a DTO projection | a tree's folder as `FolderInTree`, `FolderTreeIT` |
| A view over a recursive walk, read for one root through a join that binds a value | `acl.subtree_permission`, `PermissionConditions.permissionOfTheItemBelow`, `SubtreeListingIT` |
| The raw door calling a database function as an `in` condition | the bounded tree, `TreeMembership`, `FolderTreeIT` |
| `one`, its `NonUniqueRowException` answered as a generic 500 | an item by id, `ItemByIdIT`, `NodeQueriesImplTest` |
| `first` over an ordered select | a file's current version, `VersionQueriesImpl.currentVersionOf` |
| `page` without a count when the page tells the total | a file's versions, `VersionPageIT` |
| A join to a view over a set-returning function | shared with me, `acl.shared_permission`, `SharedItemsIT` |
| Typed `gte`, `lt`, `in`, escaped `like`, and a parenthesised `or` that never widens the listing | `ListingFilterConditions`, `FilteredListingIT` |
| `RenderedStatement.preview()` | every fragment's `DEBUG` line |
| A one-row view as an entity, read with `one` | may the caller write at the top level, `acl.root_permission` as `RootPermission`, `FolderCreationIT` |
| Metamodel property names in a partial update and its criteria | a rename's and a move's `Update` and `Criteria`, `NodeUpdatesImpl`, `ItemRenameIT` |

Each fragment logs its typed queries as the library renders them, bound values withheld. They are
the only loggers in the `directory` and `folders` packages, so this shows every typed query:

```bash
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_DIRECTORY=DEBUG
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_FOLDERS=DEBUG
```

Switch it on briefly: each query then writes a kilobyte or more on the request thread. With
`LOG_FORMAT=ecs` the preview is the JSON member `sqlPreview`; [docs/logging.md](docs/logging.md)
lists every key. Writes are not previewed; the driver's logger `io.r2dbc.postgresql.QUERY` shows
every statement as sent.

## Layout

```
workspace-contract/   the OpenAPI document; server interfaces are generated from it
workspace-domain/     entities; their metamodels are generated by the entity-metamodel processor
workspace-app/        the Spring Boot application, Flyway migrations, tests
deploy/compose/       the local stack, its smoke test and a k6 load smoke
deploy/sonar/         a SonarQube scan in a throwaway container, run on request
docs/                 documentation and code styles
```

## What it does not do yet

- **Few writes:** create a folder, rename, move, copy a file, trash, restore, purge and replace an
  item's policies. No upload or download; the demonstration files come from the compose seed. A
  copy gets a version row for the blob row its source has, a folder is not copied, and there are
  no tags to carry over yet.
- **A policy names everyone or one user.** No other attribute can be named yet, and the company's
  default policy is the seed's.
- **A user's status is what an administrator last sent.** Nothing reads it from Keycloak, no audit
  record is written for it, and an administrator can mark themselves inactive.
- **Only a stand-in hands an item over, and only an inactive owner's.** An owner cannot give
  their own item away. A user who works in two companies counts as gone from the one their last
  request was not in, so a stand-in there has their place meanwhile.
- **A purge removes a folder in one transaction**, under the database's 20 s limit for a statement:
  a folder of 20,000 items takes about 2 s, after a check of the caller's level on every item
  inside that takes about 20 ms. A folder too large for the limit fails and stays in the
  trash. Purging removes rows only: no bytes are stored yet, and blob rows are kept.
- **A move of a folder checks the caller's level on every item inside, also in the trash:** 70 ms for
  20,000 files, during which the company's other folder moves wait. An item there that the caller may
  not delete refuses the move with a 403 that does not name it.
- **Only the caller who asked reads an operation**; the administrator's role does not open it. A purge
  accepted with 202 is judged when it is accepted, not again when the job runs it.
- **Every page of the trash reads the company's trashed items:** about 115 ms with 20,000 in one
  folder, 350 ms over 2,000 folders, and nothing limits how many such reads run at once.
- **Folding joins cases and Unicode forms, not look-alikes:** `Invoice` holds `invoice`, but a
  full-width or Cyrillic `A` is another letter, and Turkish `İ` does not fold to `i`.
- **The audit trail has no reader.** Every change of an item or a policy is recorded in
  `audit.record`, but no operation returns it, a refused request is not recorded, and nothing
  removes old months yet; `docs/architecture.md` says how it is written.
- **Folders nest 100 deep** (`workspace.folders.greatest-depth`); a folder at that depth takes no
  folder and answers 422 `folder-too-deep`.
- **Paging gives no snapshot.** An item renamed or moved between pages may be skipped or listed
  twice; a cursor whose item was trashed answers `invalid-cursor`.
- **A subtree page reads the whole subtree**, so its cost grows with the items below the folder,
  and steeply with depth: about 0.1 s for a chain of 100 empty folders, 1 s with ten files in each.
  Any caller with the `write` role can now build such a chain.
- **The shared list reads the company's live items on every page:** about 60 ms with 10,000 of
  20,000 items shared, 290 ms with 50,000 of 100,000. For both, one caller runs one such read at a
  time and an instance three; the next gets 429 or 503 with `Retry-After`.
- **No export or import, and no browser UI** beyond Swagger UI.

[docs/architecture.md](docs/architecture.md) describes the data model, who sees what, and paging.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Report vulnerabilities privately, as
[SECURITY.md](SECURITY.md) describes.

## License

[Apache License 2.0](LICENSE).
