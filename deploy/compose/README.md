# Local stack

A Docker Compose stack for development and demonstration. **Not a production deployment**: every
credential is a development default, ports are bound to 127.0.0.1, and Keycloak runs in `start-dev`.

| Profile | Services |
|---|---|
| (none) | PostgreSQL 19 (`postgres`), Keycloak 26 with its own PostgreSQL, Versity S3 Gateway (`s3`) |
| `observability` | Prometheus, Grafana (a provisioned Prometheus data source and an overview dashboard) |
| `app` | the application, built from `workspace-app/target/*.jar` (run `./mvnw package` first) |

```bash
docker compose -f deploy/compose/compose.yaml up -d --wait
docker compose -f deploy/compose/compose.yaml --profile observability --profile app up -d --build --wait
docker compose -f deploy/compose/compose.yaml --profile observability --profile app down -v
```

`smoke-test.sh` starts everything, seeds the demonstration data and checks the stack end to end:
each demonstration user lists exactly the folders the policies show them, with the capabilities their
role allows; a user without a role is answered 403; another company's folders and a hidden one answer
404; a folder is paged with its cursor; its subtree and its folder tree are read; the management
port serves a scrape filtered by `includedNames`; and Prometheus scrapes the application.
`perf-smoke.sh` then runs k6 against that stack, with the load and the failure threshold set in
`perf/smoke.js`. It prints the 95th-percentile response time but
never fails on it. CI runs both on every push.

## Keycloak

The realm `workspace` is imported at start-up from `keycloak/import/workspace-realm.json`. Its
clients:

- `workspace-api`: bearer-only; nothing signs in through it, it holds the API's roles;
- `workspace-ui`: public client, authorization code with PKCE, for the future UI;
- `workspace-dev-cli`: password grant, for `curl` against the local stack only.

No client has a secret or a service account: the application never calls the Admin API, and Guards
refuses a realm file that adds either.

A user's access token carries `sub`, `preferred_username`, `email`, the audience `workspace-api`,
`azp` naming the client it was issued to, exactly one `organization` alias and the API's roles under
`resource_access.workspace-api.roles`. It carries no realm role: the application reads none.

The API's roles are `list`, `read`, `write`, `delete` and `assign`, roles of the bearer-only client
`workspace-api`; each includes the ones before it. Keycloak expands them into the token, and the
application reads only what the token lists: it never expands a role itself, so a user given `assign`
holds all five because the token carries all five (`check-identity.sh` asserts the expansion). Every
operation requires one of them: both listings require `list`, and a caller without it is answered 403.
A stack whose Keycloak volume predates these roles answers every user 403: its realm issues no API
role. Re-import the realm once, as [Applying an edit to the realm file](#applying-an-edit-to-the-realm-file)
describes.
`workspace-ui` and `workspace-dev-cli` have full scope off and map exactly those five roles. The application accepts tokens issued to those two clients only
(`workspace.identity.tokens.authorized-parties`). That stops other clients of the realm; it does not
stop a program that holds a user's password and uses `workspace-dev-cli`, which is why that client
exists for the local stack only.

| User | Organization | API role |
|---|---|---|
| `alice` | `acme` | `assign` |
| `ivan` | `acme` | `list` |
| `carol` | `acme` | `list` |
| `dave` | `acme` | `read` |
| `erin` | `acme` | `write` |
| `frank` | `acme` | `delete` |
| `heidi` | `acme` | none |
| `bob` | `globex` | `write` |

Every password equals the user name, and every address is `<user>@example.org`.
`check-identity.sh` asserts all of this against a running Keycloak.

The export defines every client scope it uses, Keycloak's built-in ones included, because an export
that defines any scope gets none of the built-ins. Those definitions are copied from Keycloak
26.8.2's own export, so a Keycloak upgrade needs them compared with the new version's. Never commit
an export made by the server: it carries the realm's private keys, which the secret scan does not
report, and Guards refuses it.

`KC_HOSTNAME` is `http://localhost:8180`, so tokens carry that issuer whether they were requested
from a browser or from a container; the application container fetches keys over the compose network
and still checks the issuer.

### Applying an edit to the realm file

The import runs only while the realm does not exist yet, and Keycloak keeps it in its own database
volume. After the first start, neither `up` nor a restart of Keycloak applies an edit to
`workspace-realm.json`. Remove Keycloak, its database and that volume; the application's data stays:

```bash
docker compose -f deploy/compose/compose.yaml rm -sf keycloak keycloak-db
docker volume rm workspace_keycloak-db-data
docker compose -f deploy/compose/compose.yaml up -d --wait
```

`down -v` also works, but removes every volume, the application's database included. A stack started
before a change to the realm file keeps the old realm, and `check-identity.sh` then reports a token
without `sub` or an unknown user.

## Database roles

`postgres/initdb/01-roles.sql` creates two roles when the database volume is first initialised; the
same file runs in the integration tests' container:

| Role | Used by | Holds |
|---|---|---|
| `workspace_migrator` | Flyway | owns every table it migrates; `CREATE` on the database and the `public` schema |
| `workspace_app` | the application | `USAGE` on `public` and what each migration grants it; owns nothing |

Neither is a superuser. The image's `workspace` superuser runs the script and nothing else.
`application.yaml` defaults to both roles with the passwords the script sets, so `java -jar` against
this stack needs no database settings. It does need a cursor signing key of at least 32 bytes, which
has no default: for example `CURSOR_KEY=workspace-cursor-key-local-development-only`.

The script runs only on an empty data directory. A volume created before it existed has neither role
and the application fails at start-up. Remove that volume once, together with the `app` container,
whose image still carries the jar built before the roles, and the `prometheus` container, which keeps
the scrape configuration it loaded at start; then rebuild and start everything:

```bash
docker compose -f deploy/compose/compose.yaml --profile app --profile observability rm -sf postgres app prometheus
docker volume rm workspace_postgres-data
./mvnw -B package -DskipTests
docker compose -f deploy/compose/compose.yaml --profile observability --profile app up -d --build --wait
```

`smoke-test.sh` then checks the stack end to end. Only the application database is lost; Keycloak's
data is in its own volume.

### After a major PostgreSQL upgrade

The image keeps its data in a directory named after the major version, inside the volume. A new major
version therefore starts on an empty database without an error: the application migrates it, Keycloak
imports the realm again, and the demonstration data must be seeded again (`smoke-test.sh` does it).
The old cluster stays in the volume, unused. Keep anything made by hand with `pg_dump` on the old
image before the upgrade, and restore it after.

## Demonstration data

A request is answered only for a user whose token names an organization the database knows as a
company. Once the application has started (in compose or by `java -jar`), seed the two companies:

```bash
docker compose -f deploy/compose/compose.yaml --profile seed run --rm seed-companies
```

`seed/companies.sql` waits up to two minutes for the application's migrations, runs as the migration
role, and can be run again without effect. Each company gets its root folder when it is created, and the
seed writes every company's default policy (everyone, up to delete) if it has none. A database kept
from before the access model has its companies' roots but no defaults, and lists nothing until this seed
runs again. Then seed the folders:

```bash
docker compose -f deploy/compose/compose.yaml --profile seed run --rm seed-content
```

`seed/content.sql` gives acme three top-level folders: `projects`, owned by alice, under the default
alone; `handbook`, owned by frank, which he made list-only for everyone else, with a `brief.txt` inside
that has a policy of its own readable by all; and `unshared`, owned by carol and hidden from everyone
else. globex gets `globex-projects`, owned by bob. Each folder holds a subfolder and two files. The
seed runs as the migration role, creates no user row, and can be run again without effect.
`smoke-test.sh` runs both seeds.

A database volume seeded before the access model keeps its old folders: the migration moves them under the
root with no policy, so the default opens every one of them to the whole company, and the content seed refuses
to run beside them. Remove the application's database volume (`docker volume rm workspace_postgres-data`, the
Keycloak volume stays) and seed again.

## Ports

PostgreSQL is published on 15432 rather than 5432, so it does not collide with a local PostgreSQL;
set `WORKSPACE_DB_PORT` to change it.

The application serves its API on 8080 and its management endpoints (health, info, the Prometheus
scrape) on 9091. Compose publishes 8080 only: Prometheus scrapes `app:9091` inside the compose
network, the container's healthcheck reads its own port, and `localhost:8080/actuator/*` answers 404.
An application started on the host with `java -jar` serves management on `localhost:9091`, which the
`workspace-host` scrape job reads; set `MANAGEMENT_PORT` to change it.
