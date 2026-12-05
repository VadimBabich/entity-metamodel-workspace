# entity-metamodel workspace

[![CI](https://github.com/VadimBabich/entity-metamodel-workspace/actions/workflows/ci.yml/badge.svg)](https://github.com/VadimBabich/entity-metamodel-workspace/actions/workflows/ci.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/VadimBabich/entity-metamodel-workspace/badge)](https://scorecard.dev/viewer/?uri=github.com/VadimBabich/entity-metamodel-workspace)

The reference application for [entity-metamodel](https://github.com/VadimBabich/entity-metamodel),
typed queries for Spring Data R2DBC. It is a small document workspace (folders, files, versions,
tags, permissions) built the way an adopter would build it: Spring Boot 4.2, WebFlux, R2DBC,
PostgreSQL 18, an OpenAPI contract, Keycloak for identity.

It is a demonstration, not a product, and it is not published to any package registry.

**Status:** walking skeleton. Four endpoints read the top-level folders, a folder's children,
everything below a folder and its folder tree through typed queries, showing a user only their
company's items that their role and the access policies allow; the listings page with a signed
keyset cursor. The build, the tests, the local stack and CI are in place. The features follow;
[what it does not do yet](#what-it-does-not-do-yet) lists the gaps.

## Run it

Requirements: JDK 25, Docker.

```bash
./mvnw -B verify                                             # build, unit and integration tests
docker compose -f deploy/compose/compose.yaml up -d --wait   # PostgreSQL, Keycloak, S3
./mvnw -B clean package -DskipTests                          # exactly one application jar
export CURSOR_KEY=workspace-cursor-key-local-development-only
java -jar workspace-app/target/workspace-app-*.jar           # the API on :8080, management on :9091
```

`CURSOR_KEY` signs the paging cursors and must be at least 32 bytes. It has no default: the
application refuses to start without it, because a forgotten key would otherwise sign cursors with
one anyone can read. Changing it invalidates every cursor issued before, which then answers
`invalid-cursor`.

A new database has no companies or folders, so every request is refused until the
[demonstration data](deploy/compose/README.md#demonstration-data) is seeded.

The whole stack, including the application container, Prometheus and Grafana, seeded and checked end
to end: each demonstration user lists exactly the folders the policies show them.

```bash
./mvnw -B clean package -DskipTests
deploy/compose/smoke-test.sh
```

| Service | Address | Development credentials |
|---|---|---|
| Application | http://localhost:8080 (the API); health, info and the Prometheus scrape on :9091, which the container does not publish | a bearer token from Keycloak |
| Keycloak | http://localhost:8180 (realm `workspace`) | admin `admin`/`admin`; eight demonstration users in two organizations, each with password = user name ([list](deploy/compose/README.md#keycloak)) |
| PostgreSQL | localhost:15432 | `workspace_app`/`workspace-app-local-development-password`; migrations `workspace_migrator`/`workspace-migrator-local-development-password` ([roles](deploy/compose/README.md#database-roles)) |
| S3 (Versity Gateway) | http://localhost:7070 | `workspace`/`workspace-secret-key` |
| Prometheus | http://localhost:9090 | — |
| Grafana | http://localhost:3000 | `admin`/`admin` |

Every credential above is a default for a disposable local stack.

## The library in this application

Each repository's queries live in a fragment that builds them with the generated metamodels.
Every listing joins the item to its row in the permission view, so access is decided in the same
statement:

```java
class NodeQueriesImpl implements NodeQueries {

  @Override
  public Mono<Boolean> isListableFolder(long companyId, long folderId) {
    Condition liveFolder = liveIn(companyId)
        .and(Node__.ID.is(folderId))
        .and(Node__.KIND_RANK.is(Node.FOLDER));
    FluentSelect<Node> listableFolder = withPermissions()
        .where(liveFolder.and(NodePermission__.CAN_LIST.is(true)));

    return exists("isListableFolder", folderId, listableFolder);
  }

  private static FluentSelect<Node> withPermissions() {
    return FluentSelect.from(Node__.ENTITY)
        .join(NodePermission__.ENTITY).on(PermissionConditions.permissionOfTheItem())
        .alsoSelect(NodePermission__.ENTITY);
  }

  private static Condition liveIn(long companyId) {
    return Node__.COMPANY_ID.is(companyId)
        .and(Node__.DELETED_AT.isNull());
  }

  private Mono<Boolean> exists(String queryName, Object subject, FluentSelect<Node> probe) {
    LOG.atDebug()
        .addArgument(queryName)
        .addArgument(subject)
        .addArgument(() -> renderer.renderExistsProbe(probe).preview())
        .log("{} {}: {}");

    return executor.exists(probe);
  }
}
```

`Node__` and `NodePermission__` are generated from the entities at compile time; a renamed column is
a compile error, not a runtime surprise. Derived query methods and `@Query` strings are not used.

What the walking skeleton shows of the library, each named by a test:

| Capability | Where |
|---|---|
| `slice`: a page and whether another follows, with no count statement | the listings and the subtree |
| Keyset paging, the row comparison a raw fragment, in fourteen orders each on its own index | `ListingOrder`, `ListingKeyset`, `NodeQueriesImpl.pageAfter`, `SortedListingIT` |
| A row-comparison keyset over stored reversed columns, so an order of mixed directions seeks under row security | `OrderColumn`, `ListingPlanIT` |
| The raw door with bound values: fuzzy name search by pg_trgm, the distance as an `ExpressionSort` and in the keyset | `NameSearch`, `OrderColumn.DISTANCE_TO_SEARCH`, `FuzzySearchIT` |
| The raw door over jsonb: metadata containment, the pair bound and built into JSON by the database | `MetadataSearch`, `MetadataSearchIT` |
| A jsonb column read as a value type through a registered converter | `UserMetadata`, `ConversionConfiguration`, `ConversionConfigurationTest` |
| `exists` | the checks that a folder may be listed and that a cursor's item is still listed |
| A join that also selects the joined entity | each item with its permission row, `NodeQueriesImpl` |
| One table joined twice by left outer join, read as an optional interface projection the library checks against the entity | an item's creator and last modifier named from `app_user`, absent for a user never seen, `NodeQueriesImpl.withActorNames`, `FolderListingIT` |
| A schema-qualified view as an entity | `acl.node_permission`, mapped by `NodePermission` |
| A record as a DTO projection of the selected entity | a tree's folder read as `FolderInTree`, `FolderTreeIT` |
| A view over a recursive walk, read for one root through an ordinary join | the paged subtree: `acl.subtree_permission`, mapped by `SubtreePermission`, `SubtreeListingIT` |
| The raw door calling a database function with bound arguments, as an `in` condition | the bounded tree's membership, `TreeMembership`, `FolderTreeIT` |
| `RenderedStatement.preview()` | every fragment's `DEBUG` line |

Each fragment logs its typed queries as the library renders them, with bound values withheld. The
fragments are the only loggers in the `directory` and `folders` packages, so setting both to `DEBUG`
shows every typed query:

```bash
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_DIRECTORY=DEBUG
export LOGGING_LEVEL_IO_GITHUB_VADIMBABICH_WORKSPACE_FOLDERS=DEBUG
```

It is for diagnosis: switch it on briefly, as every query then writes an entry of a kilobyte or more
on the request thread. A preview spans several lines, one per bound value, so read it with
`LOG_FORMAT=ecs`, as the compose stack sets it. A paged query is previewed before its window, with
the page size beside it, and writes are not previewed; the driver's logger
`io.r2dbc.postgresql.QUERY` shows every statement as sent.

## Layout

```
workspace-contract/   the OpenAPI document; server interfaces are generated from it
workspace-domain/     entities; their metamodels are generated by the entity-metamodel processor
workspace-app/        the Spring Boot application, Flyway migrations, tests
deploy/compose/       the local stack, its smoke test and a k6 load smoke
docs/                 documentation and code styles
```

## What it does not do yet

- **Reads only.** There is no upload, download, rename, move, trash or policy operation yet; the
  demonstration folders and policies come from the compose seed.
- **Paging gives no snapshot.** An item renamed or moved between pages may be skipped or listed
  twice, and a cursor whose item was trashed answers `invalid-cursor`.
- **A subtree page reads the whole subtree.** Sorting across folders has no index to seek on, so
  its cost grows with the number of items below the folder. One caller runs one such read at a time
  and an instance three; the next is refused with 429 or 503 and `Retry-After`.
- **No browser UI.**

[docs/architecture.md](docs/architecture.md) describes the data model, who sees what and the
paging.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Report vulnerabilities privately, as
[SECURITY.md](SECURITY.md) describes.

## License

[Apache License 2.0](LICENSE).
