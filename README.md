# entity-metamodel workspace

[![CI](https://github.com/VadimBabich/entity-metamodel-workspace/actions/workflows/ci.yml/badge.svg)](https://github.com/VadimBabich/entity-metamodel-workspace/actions/workflows/ci.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/VadimBabich/entity-metamodel-workspace/badge)](https://scorecard.dev/viewer/?uri=github.com/VadimBabich/entity-metamodel-workspace)

The reference application for [entity-metamodel](https://github.com/VadimBabich/entity-metamodel),
typed queries for Spring Data R2DBC: a small document workspace on Spring Boot 4.2, WebFlux, R2DBC,
PostgreSQL 19 and Keycloak, built contract first from an OpenAPI document. It is a demonstration, not
a product, and is not published to any package registry.

**Status:** folders and files can be listed, searched, created, uploaded, downloaded, versioned,
tagged, copied, moved, renamed, trashed, restored and purged, under access policies set per item. An
administrator can mark a user who left as inactive, and a stand-in can then hand that user's items to
someone else. An administrator sees and sets how much the company and each user may store, and reads who
changed what. See [What it does not do yet](#what-it-does-not-do-yet).

## Run it

Requirements: JDK 25, Docker.

```bash
./mvnw -B verify                                             # build, unit and integration tests
docker compose -f deploy/compose/compose.yaml up -d --wait   # PostgreSQL, Keycloak, S3
./mvnw -B clean package -DskipTests                          # exactly one application jar
export CURSOR_KEY=workspace-cursor-key-local-development-only
java -jar workspace-app/target/workspace-app-*.jar           # the API on :8080, management on :9091
```

`CURSOR_KEY` signs the paging cursors: at least 32 bytes, and no default, so that a forgotten key
is never replaced by one anyone can read. Changing it invalidates every cursor issued before.

A new database has no companies, so every request is refused until the
[demonstration data](deploy/compose/README.md#demonstration-data) is seeded. To start the whole stack,
seed it and check it end to end:

```bash
./mvnw -B clean package -DskipTests
deploy/compose/smoke-test.sh
```

| Service | Address | Development credentials |
|---|---|---|
| Application | http://localhost:8080; management on :9091, not published by the container | a bearer token from Keycloak |
| API documentation | http://localhost:8080/docs/index.html, the document at `/openapi/workspace.yaml` | none to read; a token to try an operation |
| Keycloak | http://localhost:8180, realm `workspace` | admin `admin`/`admin`; nine users in two organizations, password = user name ([list](deploy/compose/README.md#keycloak)) |
| PostgreSQL | localhost:15432 | `workspace_app`/`workspace-app-local-development-password`; migrations `workspace_migrator`/`workspace-migrator-local-development-password` ([roles](deploy/compose/README.md#database-roles)) |
| S3 (Versity Gateway) | http://localhost:7070 | `workspace`/`workspace-secret-key` |
| Prometheus | http://localhost:9090 | — |
| Grafana | http://localhost:3000 | `admin`/`admin` |

Every credential above is a default for a disposable local stack.

## The library in this application

Each repository's queries live in a fragment that builds them from the generated metamodels.
`withPermissions()` joins each item to its row in the permission view, so access is decided in the
same statement:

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
```

A renamed column is a compile error. There are no derived query methods and no `@Query` strings.

Each capability shown is backed by a test:

| Capability | Where |
|---|---|
| `slice`: a page and whether another follows, without a count | the listings and the subtree |
| Keyset paging in fourteen orders, each on its own index | `ListingOrder`, `ListingKeyset`, `SortedListingIT` |
| A row-comparison keyset over stored reversed columns, for mixed directions under row security | `OrderColumn`, `ListingPlanIT` |
| Raw SQL with bound values: pg_trgm search, its distance as an `ExpressionSort` and in the keyset | `NameSearch`, `OrderColumn.DISTANCE_TO_SEARCH`, `FuzzySearchIT` |
| Raw SQL over jsonb: metadata containment | `MetadataSearch`, `MetadataSearchIT` |
| Raw SQL calling a database function as an `in` condition | `TreeMembership`, `FolderTreeIT` |
| A jsonb column read as a value type | `UserMetadata`; `AuditMembers`, whose members keep their JSON types; `ConversionConfigurationTest` |
| A raw row comparison beside a typed bound that lets PostgreSQL skip partitions | `AuditConditions`, `AuditRecordRepositoryIT` |
| `exists`, also with a raw condition | `isListableFolder`; `TreeMembership.liesWithin`, `ItemMoveIT` |
| A join that also selects the joined entity | each item with its permission row |
| One table left-joined twice, read as an optional interface projection | `NodeQueriesImpl.withActorNames`, `FolderListingIT` |
| A schema-qualified view or table as an entity | `NodePermission`; `AccessPolicy`, `ItemPoliciesIT` |
| A record as a DTO projection | `FolderInTree`, `FolderTreeIT` |
| A view over a recursive walk, joined with a bound root | `PermissionConditions.permissionOfTheItemBelow`, `SubtreeListingIT` |
| A view over a set-returning function | `acl.shared_permission`, `SharedItemsIT` |
| A one-row view, read with `one` | `RootPermission`, `FolderCreationIT` |
| `one`, its `NonUniqueRowException` answered as a generic 500 | `ItemByIdIT`, `NodeQueriesImplTest` |
| `first` over an ordered select | `VersionQueriesImpl.currentVersionOf` |
| `first` and `one` with a row function over two entities | `VersionQueriesImpl.currentContentOf`, `FileDownloadIT` |
| `page`, without a count when the page tells the total | `VersionPageIT` |
| Typed `gte`, `lt`, `in`, escaped `like`, and a parenthesised `or` | `ListingFilterConditions`, `FilteredListingIT` |
| `RenderedStatement.preview()` | every fragment's `DEBUG` line |
| Metamodel property names in a partial update and its criteria | `NodeUpdatesImpl`, `ItemRenameIT` |

To log each typed query as rendered, bound values withheld:

```bash
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_AUDIT=DEBUG
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_DIRECTORY=DEBUG
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_FOLDERS=DEBUG
```

Switch it on briefly: each query writes a kilobyte or more on the request thread. Writes are not
previewed; the driver's logger `io.r2dbc.postgresql.QUERY` shows every statement as sent.
[docs/logging.md](docs/logging.md) lists the log keys.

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

Reasons and measurements not given here are in [docs/architecture.md](docs/architecture.md).

**Files**

- An upload is one request for one file of up to 100 MB, and cannot be resumed.
- Nothing scans contents. There is no general rate limit: one user can take all 16 upload or 32
  download slots of an instance.
- The storage limits count versions, not thumbnails. The store may hold more than a limit until its
  jobs delete the bytes of purged files and of interrupted uploads. An administrator can raise the
  company's own limit without an upper bound.
- A download slower than about 30 KB/s can break off; the client fetches the rest with a range.
- Contents are served sandboxed, but from the API's own origin.
- Only PNG, JPEG and GIF images get a thumbnail, in one size, some seconds after the upload. A photo
  is not turned by its EXIF orientation. An image over 50 million pixels,
  65,535 pixels on a side or 25 MB gets none, nor a progressive JPEG over 16 million pixels.
- An upload interrupted between storing and recording can leave bytes behind; a daily sweep deletes
  them after seven days. After the database was restored from a backup, start with
  `workspace.sweep.enabled=false` until store and database agree, or the sweep deletes what the
  backup does not know.
- A bucket belongs to one database. A second deployment on the same bucket, such as a staging copy
  with its own database, must run with `workspace.sweep.enabled=false`: its sweep takes the first
  one's files for bytes nobody names and deletes them.
- The seeded files have no bytes: their download answers 404 `content-missing`.

**Access**

- A policy names everyone or one user, and the API cannot change the company's default policy.
- A user's status is what an administrator last sent. It is not read from Keycloak, and
  administrators can mark themselves inactive.
- Only a stand-in hands an item over, and only an inactive owner's.
- Only the caller who started an operation can read it. An accepted purge is not judged again when
  the job runs it.
- Users read only their own part of the audit trail, so they do not find there what others did to their items.
- Nothing limits how many refused requests the audit trail records.
- The audit trail holds no sign-ins, and nothing copies it out of the database, whose owner can change it
  without a trace.

**Scale**

- A folder is purged in one statement, limited to 20 s: 20,000 files take about 3 s, and a folder too
  large stays in the trash.
- Moving a folder checks every item inside, trashed ones included: 70 ms for 20,000 files, while the
  company's other folder moves wait. A 403 does not name the item that refused it.
- Every page of the trash reads all of the company's trashed items, 115 to 350 ms for 20,000, with no
  limit on concurrent reads.
- Every page of a subtree or of the shared list computes the whole of it. One caller runs one such
  read at a time and an instance three; the next gets 429 or 503 with `Retry-After`.
- A subtree read also grows steeply with depth: about 1 s for 100 nested folders of ten files each.
  Folders nest at most 100 deep.

**Other**

- No copy of a folder, no export or import, and no browser UI beyond Swagger UI.
- Every user of a company sees the names of all its tags, also of tags on items they may not see.
  Nobody renames a tag: it is removed from each item and set anew.
- A tag filter reads every child of its folder when few of them match.
- Paging takes no snapshot: an item renamed or moved between pages may be skipped or listed twice.
- Names that differ only in look-alike letters, such as a Latin and a Cyrillic `A`, are different.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Report vulnerabilities privately, as
[SECURITY.md](SECURITY.md) describes.

## License

[Apache License 2.0](LICENSE).
