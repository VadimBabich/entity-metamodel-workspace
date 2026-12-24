# Local stack

A Docker Compose stack for development and demonstration. **Not a production deployment**: every
credential is a development default, ports are bound to 127.0.0.1, and Keycloak runs in `start-dev`.

| Profile | Services |
|---|---|
| (none) | PostgreSQL 19 (`postgres`), Keycloak 26 with its own PostgreSQL, Versity S3 Gateway (`s3`) |
| `observability` | Prometheus with the alert rules, Grafana with a provisioned data source and an overview dashboard |
| `app` | the application, built from `workspace-app/target/*.jar` (run `./mvnw package` first) |

```bash
docker compose -f deploy/compose/compose.yaml up -d --wait
docker compose -f deploy/compose/compose.yaml --profile observability --profile app up -d --build --wait
docker compose -f deploy/compose/compose.yaml --profile observability --profile app down -v
```

`smoke-test.sh` starts everything, seeds the demonstration data and checks the stack end to end:

- each user sees exactly the folders and capabilities their policies and role allow;
- refusals and hiding work: 403 without a role, 404 for another company's or a hidden folder;
- paging by cursor, the subtree and the folder tree;
- a folder created, renamed under its ETag and refused under a stale one;
- that rename recorded in the audit table under the caller and the request's trace id;
- the folder refused to erin's `write` role, trashed by frank, listed in erin's trash and restored by her;
- a folder refused to erin's `write` role, moved and renamed by frank, and refused a place below itself;
- a folder's policies refused to frank, its owner without the `assign` role, set by alice, and removed again;
- a file copied by erin into a folder, refused a second time under the same name, and a folder refused a copy;
- a trashed folder with content purged by frank through the purge job, and an empty one purged at once;
- ECS log lines, including the refusal of a disabled user;
- the management scrape, Prometheus evaluating the alert rules, and every dashboard query returning a series
  (`check-dashboard-targets.sh`, which also runs on its own against a started stack).

`perf-smoke.sh` then runs k6 against the stack, with load and failure threshold in `perf/smoke.js`;
it prints the 95th percentile but never fails on it. CI runs both on every push.

## Keycloak

The realm `workspace` is imported from `keycloak/import/workspace-realm.json`. Its clients:

- `workspace-api`: bearer-only, holds the API's roles;
- `workspace-ui`: public, authorization code with PKCE, for the future UI;
- `workspace-dev-cli`: password grant, for `curl` against the local stack only.

No client has a secret or a service account: the application never calls the Admin API, and Guards
refuses a realm file that adds either.

A token carries `sub`, `preferred_username`, `email`, the audience `workspace-api`, `azp`, exactly
one `organization` alias, and the API's roles under `resource_access.workspace-api.roles`. The
only realm role a token may carry is `company-admin`, under `realm_access.roles`: the realm maps
no other to the two clients. The roles `list`, `read`, `write`, `delete` and `assign` each include the ones before.
Keycloak expands them into the token and the application reads only what the token lists, so a user
given `assign` holds all five (`check-identity.sh` asserts this).

The application accepts tokens issued to `workspace-ui` and `workspace-dev-cli` only
(`workspace.identity.tokens.authorized-parties`); both map exactly the five roles, `stand-in` and
`company-admin`. That keeps out
other clients of the realm, but not a program holding a user's password, which is why
`workspace-dev-cli` exists only here.

Guards refuses a realm file whose default role gives every user `company-admin`, `assign` or
`stand-in`.

| User | Organization | Roles |
|---|---|---|
| `alice` | `acme` | `assign`, and `stand-in` |
| `ivan` | `acme` | `list`, and the realm role `company-admin` |
| `carol` | `acme` | `list` |
| `dave` | `acme` | `read` |
| `erin` | `acme` | `write` |
| `frank` | `acme` | `delete` |
| `heidi` | `acme` | none |
| `bob` | `globex` | `write` |

Every password equals the user name; every address is `<user>@example.org`. `check-identity.sh`
asserts all of this against a running Keycloak.

The realm file defines every client scope it uses, built-ins included, because an export that
defines any scope gets none of the built-ins. They are copied from Keycloak 26.8.2, so compare them
on a Keycloak upgrade. Never commit an export made by the server: it carries the realm's private
keys, which the secret scan misses; Guards refuses it.

`KC_HOSTNAME` is `http://localhost:8180`, so every token carries that issuer, whether requested from
a browser or a container.

### Applying an edit to the realm file

Keycloak imports the realm only when it does not exist yet, so after the first start an edit needs
Keycloak's volume removed. The application's data stays:

```bash
docker compose -f deploy/compose/compose.yaml rm -sf keycloak keycloak-db
docker volume rm workspace_keycloak-db-data
docker compose -f deploy/compose/compose.yaml up -d --wait
```

A stale realm shows as `check-identity.sh` reporting a token without `sub` or an unknown user, or as
every request answered 403 because the realm predates the API roles.

## Database roles

`postgres/initdb/01-roles.sql` creates two roles when the volume is first initialised; the
integration tests run the same file.

| Role | Used by | Holds |
|---|---|---|
| `workspace_migrator` | Flyway | owns every table; `CREATE` on the database and `public` |
| `workspace_app` | the application | `USAGE` on `public` and what each migration grants; owns nothing |

Neither is a superuser; the image's `workspace` superuser only runs the script. `application.yaml`
defaults to both roles and their passwords, so `java -jar` against this stack needs no database
settings. It does need a cursor signing key of at least 32 bytes, which has no default, for example
`CURSOR_KEY=workspace-cursor-key-local-development-only`.

## Demonstration data

The application answers only users whose organization the database knows as a company. Once it has
started, seed the companies, then the folders:

```bash
docker compose -f deploy/compose/compose.yaml --profile seed run --rm seed-companies
docker compose -f deploy/compose/compose.yaml --profile seed run --rm seed-content
```

Both run as the migration role, create no user row, and can be run again without effect.
`seed/companies.sql` waits up to two minutes for the migrations and gives each company a default
policy (everyone, up to delete) if it has none. `seed/content.sql` gives acme three top-level
folders:

- `projects`, owned by alice, under the default alone;
- `handbook`, owned by frank and list-only for everyone else, with a `brief.txt` readable by all;
- `unshared`, owned by carol and hidden from everyone else.

globex gets `globex-projects`, owned by bob. Each folder holds a subfolder and two files with one
version each; nothing writes bytes yet, so storage keys name no object. `smoke-test.sh` runs both
seeds. It also has erin create a folder `smoke-test` in `projects`, rename it and rename it back,
frank trash it and erin restore it, so that folder stays after a run. The folder `smoke-purge` it
creates, in which frank moves a folder, erin copies a file and whose policies alice sets and removes,
is purged before the run ends.

## Alert rules

`prometheus/rules/workspace.yml` is the one rule source: `WorkspaceScrapeDown` (no scrape of the
`workspace` job for a minute) and `WorkspaceDatabasePoolExhausted` (requests waiting for a database
connection for two minutes). A firing alert shows under Prometheus → Alerts only; nothing is sent.
The dashboard's coloured tiles name their rule and link to it. `workspace.test.yml` beside it holds
the rules' unit tests, run with the configuration check by `.github/scripts/check-prometheus-rules.sh`.

## Ports

PostgreSQL is published on 15432 so it does not collide with a local one (`WORKSPACE_DB_PORT`).

The application serves the API on 8080 and management (health, info, the scrape) on 9091. Compose
publishes 8080 only, so `localhost:8080/actuator/*` answers 404; Prometheus scrapes `app:9091`
inside the network. Started on the host with `java -jar`, the application serves management on
`localhost:9091`, which the `workspace-host` scrape job reads (`MANAGEMENT_PORT`).

## Volumes from an older version

`down -v` resets everything, but removes the application's database too. The cases below need less.

**No database roles.** The roles script runs only on an empty data directory, so an older volume has
neither role and the application fails at start-up. Remove that volume together with the `app`
container, whose image holds the old jar, and `prometheus`, which keeps the scrape configuration it
started with:

```bash
docker compose -f deploy/compose/compose.yaml --profile app --profile observability rm -sf postgres app prometheus
docker volume rm workspace_postgres-data
./mvnw -B package -DskipTests
docker compose -f deploy/compose/compose.yaml --profile observability --profile app up -d --build --wait
```

**Seeded before the access model or before versions.** The migration moves old folders under the
root with no policy, so the default opens them to the whole company, and the content seed refuses to
run beside them; files keep no version. Remove `workspace_postgres-data` and seed again. A volume
with companies but no default policies lists nothing until `seed-companies` runs again.

### After a major PostgreSQL upgrade

The image keeps its data in a directory named after the major version and refuses to start while the
volume holds an older one: the container exits with "there appears to be PostgreSQL data in
/var/lib/postgresql/18/docker". This holds for both databases. Move the old cluster aside; moving it
back undoes this:

```bash
docker compose -f deploy/compose/compose.yaml stop postgres keycloak-db
for volume in workspace_postgres-data workspace_keycloak-db-data; do
  docker run --rm -v "${volume}:/var/lib/postgresql" postgres:18.7-alpine \
    sh -c 'mkdir -p /var/lib/postgresql/before-19 && mv /var/lib/postgresql/18 /var/lib/postgresql/before-19/'
done
```

The new version starts empty: the application migrates it, Keycloak imports the realm again, and
`smoke-test.sh` seeds the data again. Keep anything made by hand with `pg_dump` on the old image
before upgrading.
