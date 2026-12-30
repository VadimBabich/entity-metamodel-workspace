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
| `node` | folders and files, so a listing is one index-ordered query; one nameless root per company, holding folders only | the seed; the application creates folders and renames, moves, hands over, trashes, restores and purges items |
| `app_user` | one row per company and token `sub`, created on a caller's first request in the company with an API role | the application |
| `inactive_user` | a company's mark that a user is gone from it, by subject, with who set it | the application |
| `acl.access_policy` | an access level on one item for callers whose attributes contain the policy's; the company default sits on the root | the seed; the application replaces an item's policies |
| `version` | one immutable content state of a file, with the type detected in it; the newest sets the file's size, type and last change by trigger | the seed; the application adds one per upload and per copy |
| `blob` | one stored object's key, SHA-256 and store tag, written once; several versions may share it | the seed; the application adds and deletes them |
| `rendition` | a thumbnail of one version: pending, ready with a blob of its own, or failed for good | a trigger on `version` adds it; the application reports how it came out |
| `tag` | a label of one company: the name as first typed and its folded key, unique in the company | the application adds one with its first use; a trigger or the purge deletes it with its last link |
| `item_tag` | one tag on one item | the application; the purge deletes an item's |
| `audit.record` | one row per changed item, version, policy, tag link, storage limit or user status, per page an administrator reads of these rows and per recorded refusal: who, in which request, which columns | triggers on `node`, `version`, `acl.access_policy`, `item_tag`, `company_storage`, `user_storage` and `inactive_user`; `audit.record_read` and `audit.record_refusal` |
| `company_storage`, `user_storage` | the bytes of the versions of a company, and of each author in it, with a limit where one was set and who set it | triggers on `version`, and the purge; the application may set a limit |
| `storage_default` | one row: the limits of whoever has none of their own | migrations, from `workspace.quota.company-default` and `workspace.quota.user-default` |
| `operation` | a purge accepted with 202: who asked, for which item, and how it ended | the application |

Every table but `storage_default` and every foreign key carries `company_id`, so no row can point into
another company. Trashing sets `deleted_at` and deletes nothing; items under a trashed folder get no
access. Only a purge deletes rows.

**Stored bytes are counted by the database**, so no writer passes a limit. Each version is charged to
its company and its author when its transaction commits, and stays charged to that author after a
hand-over. A charge that would pass a limit fails the commit (SQLSTATE `QT001`). A limit below the
usage refuses only new versions; reads and deletes go on. Every delete of versions releases their
bytes. A changed default is read at the next start, and with several instances the last one started
wins, so give all the same.

Two jobs work on the counters, in every instance:

- **The repair** calls `repair_storage_counters` for one company after another,
  `workspace.quota.repair.first-run-after` (10 minutes) after the start and then
  `workspace.quota.repair.interval` (24 hours) after each run. It sets a company's counters to the sum
  of its versions and logs each one it corrects. The company's uploads wait meanwhile: 0.2 s with a
  million versions, 1.4 s with ten million.
- **The gauges** `workspace_storage_used_bytes`, `workspace_storage_quota_bytes` and
  `workspace_storage_users_near_limit` are refreshed every `workspace.quota.gauges.interval` (60 s)
  from the view `company_storage_figures`. A scrape reads them from memory, so it answers while the
  database does not; a failed refresh keeps the last values. Up to `workspace.quota.gauges.labelled-companies` (10)
  companies have series of their own, labelled `tenant` with the company's id. With more, one series
  without the label adds up all of them. Every instance shows the same figures, so take their maximum,
  never their sum.

**Row security** on `node`, `acl.access_policy`, `version`, `blob`, `rendition`, `tag`, `item_tag`,
`company_storage`, `user_storage`, `operation` and `audit.record` shows the application role only the
company its transaction sets, and nothing when none is set. It backs up the company predicate every
statement still carries; it cannot stop code that runs arbitrary SQL. `company` is read before the company is
known, and `app_user` before a transaction has set it, so they have none; `storage_default` belongs to
no company.

**Two database roles.** `workspace_migrator` owns the schema and runs Flyway. `workspace_app` reads
`company`, `node`, `acl.access_policy`, `version` and the `acl` views, and writes `app_user`. On
`node` its grants are by column: insert of what a new folder or a copied file is made of, update of
`name`, `parent_id`, `owner`, `modified_by` and `deleted_at`. It cannot delete an item, nor create
companies. It adds a version without id or time and changes none; the trigger that gives the file
the version's size and type runs as its owner, because the application may not update those columns. It
adds a blob, never changes one, and may delete one that no version points at; the foreign key refuses the
rest. On `acl.access_policy` it inserts a policy without
id or time, updates `level` and `set_by`, and deletes; a trigger refuses it any policy on a root,
which is the company's default. It adds a tag and a link without id or time and deletes
links; it changes neither and deletes no tag. It reads the storage counters and writes `limit_bytes`
and `changed_by`, never the bytes used. It may call the repair and read `company_storage_figures`,
which see past row security, but no function that charges, releases or purges, and no trigger function: named in a
trigger on a temporary table, one would act for any company. In the schema `audit` it may read `audit.record`, its
company's rows alone, and call five functions. `audit.record_read` takes the company and the actor from the
transaction. So does `audit.record_refusal`, but a caller refused by role was never resolved: for them it takes
the token's organization and subject from the application. The other three count, create and drop the months of
the trail, and never drop one that ended less than a month ago.

## Who sees what

- **Company** comes from the token's `organization` claim, an object with one entry for each company the
  token names. A token without exactly one is 401 before its roles are judged. An unknown company is
  401 too, but only after the role: a token without the role gets 403.
- **Roles** count only in the company that gives them, so they are read only from the claim's one
  entry; the same claims at the token's top level open nothing. `list`, `read`, `write`, `delete`,
  `assign` are client roles of `workspace-api`, each including the ones before it, read from the
  entry's `resource_access.workspace-api.roles`. Each operation names its role; a caller without one
  gets 403 before any lookup, and a changing method needs `write` before its body's media type is
  matched.
- **The administrator's role** `company-admin` is a role of the realm, read only from the entry's
  `realm_access.roles`. A role of the same name in the other place opens nothing. It opens the
  operations on users, on the company's storage and on its audit trail, and no operation on an item: an
  administrator reaches items by the API's roles and the policies, like anyone. The trail does show them
  the names, folders and policies of items they may not open, never a file's content.
- **Storage figures** are shown to whoever they are about: a user reads their own, an administrator
  the company's and every user's. Anyone else learns the company's limit and usage only from an
  upload or copy it refuses. An administrator sets both limits, the company's without an upper bound.
  It therefore keeps a company from filling the store by accident and does not protect the operator
  from a company that raises it.
- **An inactive user** is one a company marked as gone (`inactive_user`, by company and subject).
  A request with a token for that company is answered 401 though the token is valid; a token for
  another company is served. So one company's administrator reaches no other company, and a
  user who belongs to two cannot undo a mark by a request in the other. The mark needs no user
  row, so a user who never signed in can be marked. An administrator sets it
  (`POST /user-status-changes`, the subject in the body: a subject may hold characters no path
  carries); nothing reads it from Keycloak. Each request reads the mark with one more statement.
- **The stand-in** holds the client role named by `workspace.identity.stand-in.role`. While an
  item's or a folder's owner is inactive by that mark, a stand-in has the owner's place there
  (`acl.holds_owners_place`, asked by every access definition): the floor, the right to set
  policies, and no lowering by a policy. Policies still match the stand-in as themselves, and
  their own role still caps them. An owner without a mark is not inactive, whether they have a row
  or not. A stand-in pays one lookup for every row they do not own.
- **A hand-over** (`PUT /items/{id}/owner`) is the stand-in's, for an inactive owner's item, and
  needs the role `assign`. It changes the owner and nothing else: the policies stay, also those
  that name the former owner, because nothing tells a lift they set from a grant someone above
  gave them. The new owner must have a row in the company and no mark, or the item would
  belong to someone no stand-in can stand in for. The caller is judged before the item's row
  is held and once it is, not afterwards: the hand-over ends their place.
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
  a folder the caller may not list all get 404 `item-not-found`. This holds for the answer, not for
  its time. A missing id has no folders to check and leaves no record of the refusal. In a local
  measurement `GET /items/{id}` therefore took longer for a hidden item than for a missing id, by 1.6 to
  1.7 ms at 1 folder deep and 2.0 to 2.2 ms at 100 (medians); without the record it was 0.2 to 0.4 ms.
  Many requests can thus reveal that an id exists in the caller's company, never its name or content.

The application reads no groups and calls no Keycloak Admin API.

## Writes

`POST /folders/{id}/children` and `POST /top-level-folders` create a folder, owned by its creator;
`PATCH /items/{id}` renames an item with a JSON merge patch, or moves it. A creation and a rename
need the role `write` and the level write on the target folder or item; for the top level,
`acl.root_permission` answers, since the permission view has no row for a root. A write answers what
a read would, under the same ETag.

A patch that holds `parentId` moves the item, and renames it too when it holds `name`; `null` moves a
folder to the top level.

- **A move** takes the item out of its folder, so it needs the role `delete` and the level delete on
  the item and on every item inside. Unlike for trashing, items in the trash count
  (`acl.move_permission`): the owner of the new folder is not bound by policies below it, and could
  otherwise restore and read what a policy hid from them. A move also needs the level write on the
  new folder. It counts as a modification.
- **Access follows the new folder.** An item keeps its owner and its own policy; one without a
  policy is from then on judged by the new folder's, so a move may show it to more callers or
  fewer. No level beyond those above is asked for that. Only a move that would hide the item from
  the caller is refused, 403.
- **Refused by place:** `workspace.yaml` names the codes. For `folder-too-deep`, trashed folders
  inside the moved one count too. A new folder the caller cannot see is 404 with an `errors` entry
  pointing at `/parentId`; without that entry, the 404 means the item in the path.
- **Folder moves of a company run one at a time**, under a transaction advisory lock (`CompanyLocks`)
  taken before the check. Two crossing moves lock different rows, so without it both would pass
  and cut a circle of folders off the tree. Moving a file takes no such lock. Creating a folder
  in another shares it, so that the depth it is judged by is not changed by a move meanwhile.

`POST /items/{id}/copies` copies a file into a folder.

- **A copy** needs the level read on the file and write on the folder, checked before the insert
  and again after it, as for a creation. The folder's row is held; the file's is not, since
  nothing of it changes.
- **What comes along:** the size, the content type, the media kind, the metadata and the tags, and
  one version row for the blob row of the file's current version. No bytes are stored again. The
  copying user is its creator, its owner, the author of that version and the setter of its tags.
- **What stays behind:** the earlier versions, the times, and the policies. The copy has no policy
  of its own, so its folder decides who sees it; a caller who could read the file only by the
  file's own policy does not pass that on.
- **A folder is refused**, 422 `copy-of-a-folder`.

`POST /folders/{id}/files?name=` uploads a new file, `PUT /files/{id}/content` a new version, and
`GET /files/{id}/content` or `GET /files/{id}/versions/{versionId}/content` downloads one;
`GET /files/{id}/thumbnail` reads an image's thumbnail.

- **The body is the file, in one request.** It passes to the store as it arrives and is never held
  whole: the store's client keeps at most 15 MiB of an upload, and an instance admits 16 uploads at once
  (`workspace.store.uploads-at-once`); the next gets 503 with `Retry-After`. The contract gives raw bytes
  no schema, because the generator would otherwise gather the file in memory.
- **No transaction is open while bytes travel.** The caller and the name are checked first, so most
  refusals come before the first byte. After the last one everything is checked again, with the
  folder's or the file's row held, and the rows are written.
- **Bytes first, rows second.** A refusal after the bytes arrived deletes them. A database failure
  or a client that goes away meanwhile does not, since the rows may have been committed all the
  same: that can leave bytes no row names, never a row without bytes. A warning names their key, and
  the sweep deletes them.
- **A file holds 1 byte to 100 MB** (`workspace.uploads.max-size`). A declared length over it is refused at
  once, an undeclared one where it passes the limit. A sender silent for 30 s
  (`workspace.uploads.idle-timeout`) is given up; the store's own idle timeout, 20 s, must stay shorter.
  So is an upload that takes longer than 15 minutes (`workspace.uploads.time-limit`), or a sender of a few
  bytes at a time would hold its slot for ever. 100 MB in that time is about 120 KB/s.
- **A storage limit refuses with 403 `quota-exceeded`, at three points.** A declared length is judged before
  the first byte: over the file limit 413, then empty 400, then over what the company or the user may
  still store 403. A body without a length is cut where it passes the file limit, 413, or else the
  rest, 403. These two only spare the transfer: uploads that run at once each see the same rest. So
  the database decides again at the commit, where it charges one after the other, and a copy, which
  sends no bytes, is judged only there. Permission, name and precondition are refused before any of
  them. When both limits are reached, all three name the company's.
- **SHA-256** is computed on the way and kept. A `Content-Digest` or `Repr-Digest` of the request is
  compared with it once the store has answered, and every download carries it as `Repr-Digest`.
- **The type is detected** from the first 8 KiB, the name only telling apart formats that begin alike.
  The type the client declares is ignored. Each version keeps its own.
- **The version recorded last is the newest**, also when its transaction began before another's: a
  trigger moves its time forward. `If-Match` on an upload names the current version, whose id is the
  content's ETag, and is judged with the file's row held.
- **PNG, JPEG, GIF, PDF and plain text are offered inline**, everything else as an attachment. Content is
  served from the API's own origin, so every answer is sandboxed, not framed and not sniffed.
- **One range is served**; several, or one that cannot be read, get the whole. `If-None-Match` and
  `HEAD` are answered without asking the store. A version whose bytes the store does not hold is 404
  `content-missing` and logged as an error.
- **A download holds a store connection until its client has read it**, so an instance serves 32 at once
  (`workspace.store.downloads-at-once`); the next gets 503 with `Retry-After`. With the uploads they must stay
  fewer than `workspace.store.connections`, 50, which leaves some for deletions.
- **A client too slow for the store's idle timeout is cut off.** The store is read in steps of about 500 KB, and
  20 s without one end the download: measured, 25 KB/s was cut and 30 KB/s was not. The limit frees
  the slot of a client that stands still; the rest can be fetched with a range.
- **A thumbnail is asked for by a row and made by a job.** A trigger adds a pending `rendition` for every
  PNG, JPEG or GIF version, so an upload, a new version and a copy cannot differ. `ThumbnailSchedule`
  (every `workspace.thumbnails.interval`, 10 s) draws the pending ones, one image at a time on an
  instance and never in a request: decoding blocks and burns CPU, so `JdkThumbnails` does it on
  `boundedElastic`. The PNG fits 256 by 256 and gets a blob of its own; a purge removes a file's
  renditions before its versions, and their bytes go as any unused bytes do.
- **A thumbnail read takes no download slot.** It is read whole from the store, then sent, so the store's
  connection is held for milliseconds whatever the client does; a page of thumbnails cannot refuse a
  download, nor standing downloads a thumbnail.
- **The header decides before anything is decoded.** An image that declares more than
  `workspace.thumbnails.max-pixels` (50 million) or a side over 65,535 pixels, a JPEG of more than
  100 scans, one over `workspace.thumbnails.max-source-size` (25 MB) and one the JDK cannot read get
  no thumbnail, for good. The side matters because a reader holds whole rows: a PNG of 257 KB and 33
  million by 1 pixels took 796 MB of heap. The scans matter because each is a pass over the image
  and costs a file ten bytes: 800 more took 15 s. They are counted segment by segment up to the
  image's end, so neither metadata nor a film a phone appends is taken for scans. An attempt is
  counted once the image is read and before it is drawn, so a drawing that kills the process is
  begun three times and not for ever; so is one that ran out of heap, or whose thumbnail the
  database did not take. A making that did not end within two minutes goes behind the others; a
  decode cannot be stopped, so while it still goes on the instance begins no other. An image that
  fails in a way not foreseen is logged at `ERROR` and goes behind the others too. A thumbnail the
  store does not take, when it is away or every upload slot is taken, gives its attempt back. One
  the store fails for or refuses is passed over, uncounted, and moved behind the company's other
  pending images, so it is tried again without holding them up: expired keys look the same for every
  image. Two such failures in a row end the company's turn, as the store is then taken to be away.
  The others are decoded at reduced resolution: at the limit a JPEG took 0.1 s and 6 MB of heap, a
  progressive one 1.2 s and about 150 MB outside the heap (one machine, one run); one without chroma
  subsampling holds twice the coefficients. A progressive JPEG keeps them all whatever size it is
  decoded to, up to six bytes a pixel, so it has a limit of its own,
  `workspace.thumbnails.max-progressive-pixels` (16 million): at most about 100 MB beside the heap,
  which a container must have.
- **A listing joins the thumbnail of the newest version**, `current_rendition`, by a left outer join
  with the kind and the status in the join, and reads it as an optional projection;
  `hasThumbnail=true` makes the same join an inner one. The thumbnail is part of an item's ETag, so
  a read shows it; an `If-Match` also takes the tag the item had without it, since a job added it
  and no caller. It gives one row for an item, so nothing is made `distinct`: PostgreSQL refuses
  that beside the name search's order, which sorts by an expression.
- **The store** is reached only by the package `store`. A failure is 503 `content-store-unavailable`; the
  keys are the company's id and a random part, written only if new.

`GET /items/{id}/policies` reads the policies set on the item itself, and `PUT` replaces them. Both
need the role `assign` and the right to set the item's policies (`capabilities.assign`): who may
set them may read them.

- **The whole set in one request.** An item's own policies replace what it took from above and
  are not merged with it. Set one at a time, the first would shut out everyone the next was to
  admit.
- **Only what differs is written.** Policies are told apart by their attributes. One sent as it
  is keeps who set it and when; a new level is timed by trigger. So the audit trail gets one
  record for each policy removed, changed or added.
- **The caller is judged three times:** before anything is locked, once the item's row is held,
  and after the replacement. The second is the one that counts when the request waited. The third
  alone would miss a right withdrawn meanwhile, because the new policies may give the caller
  assign. It refuses a replacement that takes the caller's own right, 403.
- **Replacements of one item run one after the other**, each holding the item's row
  (`for update`) and starting from what the one before left.
- **A policy names everyone or one user**, by `subject`, stored as `sub`, the key the caller's
  attributes carry. The subject is not checked against `app_user`: a user gets a row only with
  their first request. `workspace.yaml` lists what a policy may name; anything else is 400. A
  policy written by SQL with another attribute fails the read with 500: shown without it, it
  would read as a policy for everyone.
- **At most 100 policies on an item** through the API; SQL writers are not held to it.
- **The company default** cannot be addressed: the root has no row in the permission view, so
  its id is 404.

`GET /items/{id}/tags` reads an item's tags, `POST` sets one by name, `PUT` replaces them all and
`DELETE /items/{id}/tags/{tagId}` removes one. `GET /tags` lists the company's, all or by a prefix.

- **A tag is a row of the company**, created by its first use and deleted with its last link, by a
  trigger. No operation creates, renames or deletes one by itself: each acts on one item and needs
  the level write on it; reading an item's tags needs read. The names are the company's: every
  user sees them all.
- **`Invoice` and `invoice` are one tag**, shown as first typed: `tag.name_key` folds the name as
  `node.name_key` does. A name is trimmed, then held to the rules of an item's name, so it holds
  no slash, control or direction-changing character.
- **Three limits, each a property under `workspace.tags`:** `name-length` 64 characters, `per-item`
  20, `per-company` 10,000. Over one is 422. Both counts are exact under concurrency.
- **Every change holds the item's row, then the company's tags** (`CompanyLocks`, a transaction
  advisory lock of its own, `company_tags_lock`). The row makes a change wait for a trash or a
  purge of the item. The lock makes the counts exact and keeps a tag that was found from being
  removed, with its last link elsewhere, before it is linked. So the tag changes of one company
  run one after the other. The trigger that removes an unused tag takes the same lock, then the
  tag's row, and looks for links only then: a link written by SQL at the same moment is seen.
- **The lock is waited for at most 2 s** (`lock_timeout` on `company_tags_lock`). A request that
  does not get it answers 503 `tags-busy` with `Retry-After: 1`, and a purge by the job stays
  pending. A request queued for longer would keep its database connection from every company.
- **A purge removes its items' unused tags after the items**, so it holds the lock only for the
  release of the storage counters and its commit. The removal of 20,000 items takes seconds, and held
  through it the lock delayed the tag changes of the company for as long: measured, 2.5 s before and
  40 ms after.
- **The tag list has its own ETag**, the hash of its ids and names. The item's representation and
  ETag do not hold tags, so a tag change is no change of the item. `If-Match` on a replacement is
  optional; without it the last one wins whole.
- **Tags stay with the item** through a rename, a move, the trash and a restore. A copy gets its
  source's, and takes the company's tag lock only when the source has tags; a purge deletes the
  links. Each link set or removed is one audit record of subject `tag` for its item, with the tag's
  name.
- **The foreign keys restrict**, as everywhere: the purge function deletes an item's links before
  the item.

`DELETE /items/{id}` moves an item to the trash, `GET /trash` lists what the caller may restore, and
`POST /trash/{id}/restoration` returns an item to its folder under its name.

- **Trashing:** a folder refused because the caller may not delete an item inside answers 403
  without naming that item.
- **Restoring:** an item trashed on its own before its folder stays in the trash when the folder
  returns.
- **Three views decide on the trash.** `acl.removal_permission` adds to an item's level whether it holds a live
  item and whether the caller may delete everything inside. `acl.restore_permission` answers for one
  item whatever lies above it: `acl.node_permission` gives an item below trash no level, so it
  could not tell a trashed folder above (409) from a hidden item (404). `acl.trash_permission`
  decides the same for the whole trash, each folder once; through the one-item view a page of
  20,000 trashed items took over five seconds.

`DELETE /trash/{id}` removes a trashed item for good, and a job removes every item 30 days after it
was trashed (`workspace.trash.retention`); the trash listing names that time as `purgeAt`.

- **Purging by request:** an item below a trashed folder is 404 and goes with that folder. A folder
  answered 202, also one holding only trashed items, is removed by a job within seconds
  (`workspace.trash.accepted-purge-interval`, 2 s).
- **The application deletes items through one view.** It holds no delete on `node` or `version`.
  Deleting a row of `purgeable_item`, which lists the items trashed by their
  own mark, runs a trigger that removes the item with everything below it, its versions and its
  policies, in that one statement. The trigger locks the row and compares its mark first, so an item
  restored, or trashed anew, since the statement read it is left alone. It then locks everything
  below and looks again: what a move took out meanwhile stays, and an item that came in meanwhile
  makes the purge fail. Its last step, after the unused tags, releases the versions' bytes: a copy too
  takes the tag lock before it is charged, and in the other order the two could deadlock.
- **An operation** is kept for `workspace.operations.retention`; anyone but the caller who started
  it gets 404. It fails with the
  problem type `item-not-found` when the item was restored before the job ran, and without one when
  the database refused the removal; the item then stays in the trash. Only a deadlock or a lost
  connection leaves it pending for the next run. A refusal by foreign key does not: an item came in
  after the purge was accepted, and a second try would remove it unasked. An item restored and
  trashed again counts as restored: the operation keeps the trash time it was accepted for.
  Accepting an operation removes the company's expired ones, so no job visits every company for
  them.
- **The jobs run on every instance** (`TrashPurgeSchedule`), one item per transaction: the row lock
  makes a second instance find the item gone. The purge by age runs hourly
  (`workspace.trash.expiry-interval`) and takes 100 items of a company per run
  (`workspace.trash.purges-per-run`). A transaction outside a request has no token, so it
  runs for an `ActingParty`: the company, a name for the audit trail and no role. The name is the
  caller's for a purge they asked for and `system:trash-purge` for one by age. Row security hides
  every company until a transaction names one, so the jobs first read which companies have work
  from two views that run as their owner and give away company ids only.
- **Bytes go after the rows.** A purge marks the blobs of the versions it deletes, and a job
  (`ContentPurgeSchedule`, every `workspace.trash.content-interval`, 1 min) looks at the marked ones. It
  deletes the row, then the object, in one transaction: the foreign key keeps bytes a copy still uses and
  holds back a copy being made, which then answers 404, and a store that fails keeps the row for the
  next run. A store that is away ends the run; one that refuses a single object does not, and a warning
  names the key.
- **A sweep deletes what no row names** (`OrphanSweepSchedule`, every `workspace.sweep.interval`, 24
  h). It lists the bucket and deletes the objects that have the application's key form, are older
  than `workspace.sweep.grace-period` (7 days) and that no blob names, at most 1,000 a run. The
  grace period covers an upload whose rows are not written yet, so it must be longer than the
  longest upload, which is checked at start, and than the time between two backups. Any other key is
  counted and left. Uploads in parts that a crash left unfinished are aborted at the same age, under
  the application's keys only. Then the blobs' objects are asked for by `HEAD`, at most
  `workspace.sweep.rows-checked-per-run` (50,000) a run: a missing or changed one is logged, unless
  its row was purged meanwhile, and nothing is removed for it. A run goes on behind the last row the
  run before checked and then from the first row, so a table larger than the limit is checked over
  several runs. The place is kept in memory: after a restart the check begins at the first row. An
  abort or a `HEAD` the store refuses for one key is logged with the key, and the sweep goes on. A
  store that goes away during the check ends the check, not the run's report; the next run begins
  with the row it ended at.
- **Each scheduled job has a thread of its own** (`spring.task.scheduling.pool.size`). A job waits on its
  thread until its run ends, and the sweep's `HEAD` for each blob takes long: on one thread it would hold
  up the purges and the thumbnails meanwhile.
- **The sweep takes the bucket for its database's alone.** Every deployment writes keys of the same form,
  so the files of another database on the same bucket look like bytes no row names and are deleted once
  older than the grace period, 1,000 a run. Nothing detects a shared bucket: a deployment that shares one
  sets `workspace.sweep.enabled=false`.
- **The sweep reads every company's keys** through `referenced_storage_key`, a view that runs as its
  owner. Under row security the bytes of all companies but one would look unnamed. An advisory lock
  lets one instance sweep at a time; its transaction, and one connection, last as long as the sweep. It
  switches the idle timeout off for that transaction (`JobLocks`), because no fixed time holds for a sweep.
- **No check follows a purge**, as one follows a trash or a restore: nothing is left to judge, and
  while an item is in the trash nothing it is judged by can change but a policy.

- **Names** are stored as sent, 1 to 255 UTF-16 units, never trimmed. `ItemName` refuses control
  characters, line breaks, half surrogate pairs, a slash, direction overrides and isolates,
  invisible characters no name needs, white space at either end, a name that shows nothing, and `.`
  and `..`. Joiners, variation selectors and direction marks stay: Persian, Indic and emoji need
  them. The invisible list is incomplete; a private-use character alone passes.
- **Uniqueness ignores case and Unicode form.** The unique index is on `node.name_key`, a stored
  fold of the name under the builtin collation `pg_unicode_fast`; the name itself is returned as
  typed. A check constraint refuses unassigned code points, whose fold is not fixed yet; the
  database judges, since the JVM may know another Unicode version. After a major PostgreSQL upgrade,
  recompute the keys with `alter table node alter column name_key set expression as
  (node_name_key(name))`; a reindex keeps the old ones.
- **A taken name is decided by the index**, not a check first: of several creations of one name, one
  succeeds. The others get 409 `name-taken`, naming the holder when the caller may see it, so a
  client that sent a create twice learns the first succeeded. The clash aborts the transaction, so
  the holder is read in a second one (`ItemWrites`).
- **The caller's level is checked twice:** once before anything is locked, and again after the
  write, rolling it back. A write may wait for another transaction's row or name, and only a later
  statement sees a policy lowered meanwhile. A trash is judged the second time on a row already
  marked, and a restore on one already live, so their views read the item whatever its own mark.
  A move is different: once moved, an item's level is that of its new folder. So a move first locks
  the new folder's row and the item's, judges the item then, and checks only the new folder again.
- **A creation, a restore and a move hold the folder's row** with `for share` (`RowLocks`) until they
  commit. The insert's foreign key alone does not make a trash of that folder wait, so each would
  miss the other's uncommitted change and both would succeed. Folders further above are not held:
  one trashed with `force` at that moment takes the new item along unjudged.
- **`If-Match` is optional.** Every update raises `node.revision` by trigger. A conditional rename
  compares the header with the current ETag, then updates only at the revision it read; a
  conditional move compares it once it holds the item's row. A replacement of policies compares
  it with the tag of the policies, read once the item's row is held; that tag is not the item's. A
  mismatch is 412 `precondition-failed`. Without the header, or with `*`, the change applies as
  is.
- **Times are the database's.** The `modified_at` of a rename or a move is set by trigger and never moves back; an
  application clock behind the database's would break `modified_at >= created_at`. The trash mark
  alone is the application's clock: no constraint compares it, and an update cannot send `now()`.
- **Folders nest 100 deep** (`workspace.folders.greatest-depth`, at most 100); deeper is 422
  `folder-too-deep`. A subtree read of a chain takes about 0.1 s at 100 folders and 1.5 s at 250,
  and fails past 1,000. Only the application checks the limit; SQL writers are not held to it.
- **Unknown body members** get 400 with an `errors` entry whose `pointer` names the member, as
  unknown query parameters get one whose `parameter` names them. The pointer is RFC 6901's plain
  form; its fragment form is not valid for `application/json`. The setting belongs to the
  application's one JSON mapper; a client for another service's JSON needs its own. A read-only
  member such as `id` is refused too.
- **Every change is recorded** in `audit.record`, in the transaction that makes it, so a change
  rolled back leaves no record and a record that cannot be written fails the change. Statement
  triggers on `node`, `version`, `acl.access_policy` and `item_tag` write one row per changed row:
  the company, the actor, the request, the action and, for each recorded column that changed, its
  old and new value. An upload of a new file therefore leaves two records, one for the file and one
  for its version. Columns the database derives for an item (size, media kind, modifier, revision,
  name key) are not recorded, and an update that changes only those writes no row.
- **An administrator's changes are recorded the same way:** triggers on `company_storage`, `user_storage`
  and `inactive_user` write one record for each limit or status that changed, with the user it affects.
  Marking a user inactive again, or sending the same limit, also by another administrator, leaves none:
  `changed_by` then names who sent it last, the trail who changed it. An upload's charge changes no limit.
- **The actor and the request** are transaction settings: `workspace.caller`, the token's `sub`,
  and `workspace.request_id`, the request's trace id, which its log lines carry too. The database
  believes the application here; it cannot check the name. A change by any other role in a
  transaction that names no caller is refused (SQLSTATE `AU001`). The owning role needs none:
  migrations, seeds and repairs are recorded as `system:migration`, its truncations included.
- **An administrator's reading of the trail is recorded too**, by `audit.record_read` in the transaction that
  reads the page: without that record there is no page. The page is read first, so it never holds its own reading.
- **Every user reads their own records** (`GET /me/audit-records`): what they did and what an administrator changed
  about them. The company and the subject come from the token, never from a parameter. Refusals are left out,
  because a recorded 404 tells that a hidden item exists. A deletion comes without its columns: a
  purge deletes, in the name of the caller, also items trashed on their own that they could not see, and policies
  that say who else had access. That such an item existed still shows, by its id. This
  reading is not recorded: it shows nothing another user did but the changes about the reader, and the list would
  fill with its own reads.
- **Refused requests are recorded** with their problem code: every 403, by role, by policy or by storage
  limit (with its figures), and a 404 `item-not-found` that hides an item from the caller. Any other 404
  is not, nor a 400, 401, 409, 412 or 422. Only `audit.record_refusal` tells a hidden item from a missing
  one, and it does not tell the application. The record names the item in the path, or the hidden folder
  a move or copy names in its body, and never an id the company does not have.
- **A refusal is recorded after its transaction has ended**, in one of its own, or the rollback would take
  the record along. When that fails or takes longer than 2 s, the caller gets the same refusal and the
  application writes an `ERROR` line. A client that leaves before the answer can cancel the record, and
  then no line is written. The record's commit does not wait for the disk, because that wait
  would show in the time of the answer: a crash of the database can lose about the last 0.6 s of refusals.
  Nothing limits their number, and each costs a transaction, also one by role.
- **The trail is not tamper-proof.** The application role cannot change it; the owning
  role can change rows and disable the triggers without a trace. Only a copy outside the database would show
  that, and nothing makes one. A relay could: it would read the trail in its order for programs and send each
  record at least once, as a CloudEvents event with the record's id, by which the receiver drops duplicates.
- **The trail is as reliable as the sign-in:** whoever holds a user's token acts under that user's name.
  Sign-ins are not in it. Keycloak can keep them, but only in a realm set to store user events, which is off by
  default and in this stack.
- **It holds personal data:** item names and users' subjects stay until their month expires, also after the
  item is purged or the person has left.
- **An administrator reads there the names of items they may not open.** The trail covers the whole company, whatever
  the policies say.
- **A new default storage limit leaves no record**, because it is a setting of the deployment. A recorded limit
  without a value means the default of that time.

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

The audit trail has two orders and its own cursor of 87 characters, bound to its operation and order. Newest first, the
default, the cursor holds the last record's time beside its id. A later page states `recorded_at <= …` as
well as the comparison of the pair (`AuditConditions`): PostgreSQL leaves out a month's partition only for a
condition on the time alone, so with the comparison alone every page would read the newer months again. The
first page states `recorded_at <= now()`, which leaves out the months created ahead.

A user's own records have only this order. Their page is two reads in one transaction, by actor and by affected
user, each through its own index and each for a whole page, then merged and cut. One statement with an `or` could
follow neither index and would sort all of the user's records.

By time a program that copies the trail would lose a change that commits after a younger one was read. The
order `TRANSACTION_NUMBER` therefore sorts by the number of the writing transaction (`tx_number`, 0 for records
from before V51) and returns only numbers below the oldest transaction still open: nothing can appear there
any more. PostgreSQL gives the number at a transaction's first write, so this is not the order of commits. Such
a page states no time bound, because a transaction that began after the reading one can have a lower number than
a listed record. Its cursor is always given and holds the number and the id, or for an empty page the place
the request started from.

### Query parameters

An undeclared parameter is 400 `invalid-request`, named by an `errors` entry, so a misspelt filter
never acts as no filter. The actuator keeps its own parameters.

### Filters

Named filters joined by `and`: `sizeGte`, `sizeLte`, `createdFrom`/`modifiedFrom` (inclusive),
`createdBefore`/`modifiedBefore` (exclusive), `mediaKind`, `contentType`, `contentTypePrefix`,
`hasThumbnail`. Values of one list filter match any; `metadata` pairs must all hold. A folder has
times but no size, kind or content type, so only the date filters match it.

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

### Tags

`tag=name`, up to ten times, lists the items carrying every one of the tags; `tagAny=name` those
carrying at least one; `untagged=true` those carrying none. A name matches in any case, and one
the company has no tag for matches nothing. Like a metadata pair, a tag filter lists only items the
caller may read: an item's tags are not told to someone who may only list it.

Each tag is an `exists` subquery on the item, not a join: an item carrying two of the tags asked
for is listed once, and a join would need `distinct`, which PostgreSQL refuses beside the order of
the closest name. The listing still walks its order's index and probes the links for each child,
so a filter that matches few children of a large folder reads them all.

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

The storage figures have no such limit, though each read walks the company's whole trash
(`trashed_usage`): 10 to 30 ms with 20,000 of 100,000 files in the trash, at most 40 ms with
180,000 files. The time grows with the trash and the versions, so a far larger company would need one.

**Statement timeout.** Every connection starts with `statement_timeout=20s`, ten times the slowest
measured read; a stuck read is cancelled with 500 and frees its connection and slot. A pooler such
as PgBouncer must track this startup parameter.

**Idle timeout.** Every connection also starts with `idle_in_transaction_session_timeout=5min`: a forgotten
transaction that has written would hold back the audit trail's order for programs. A content purge waits for
the store inside its transaction, but for 10 s at most (`workspace.store.call-timeout`).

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

**Audit partitions.** `audit.record` is partitioned by month, in UTC, and has no default partition: past
the last month every change of an audited table fails, and so does an administrator's read of the trail,
which is recorded too. A daily job (`AuditMonthsSchedule`), first a minute after the start, keeps 119 months ahead
and drops the expired ones:

- `workspace.audit.retention` (`12m`) is a number of whole months, at least one; anything else stops the
  start. The month that holds now minus the retention is the first one kept, so with the default a record
  lives between 12 and 13 months. A dropped month cannot be brought back. The first drop comes that long after
  the installation; until then only the tests show that it works.
- Every instance runs the job; a lock lets one of them change months, each in a transaction of its own.
- A drop needs `audit.record` for itself. While it waits for an open change, every other change waits behind
  it, so it gives up after a second for each of its two locks: changes stop for about 2 s at most, and the
  next run tries again. A month is created without that wait.
- `workspace_audit_months_ahead` and `workspace_audit_months_last_success_timestamp_seconds` show the state,
  and the alert `AuditMonthsNotMaintained` watches both. Every instance counts the same months, so take the
  maximum. The time starts with the application, so one restarted more often than every two days hides a
  failing drop, but not months that run out.

A session of another role than
`workspace_migrator` that changes those tables by hand first names itself:
`select set_config('workspace.caller', 'operator:<name>', true)` in the same transaction.

**The trail's order for programs** (`TRANSACTION_NUMBER`) waits for the oldest open transaction that has written,
in any database of the PostgreSQL cluster. No alert watches it. When programs get nothing new, look it up as a
superuser:

```sql
select pid, datname, usename, state, xact_start, query
from pg_stat_activity where backend_xid is not null order by age(backend_xid) desc limit 1;
```

A prepared transaction would hold the order back without a session. PostgreSQL has them off by default
(`max_prepared_transactions = 0`); leave them off.

After a restore into another cluster the transaction numbers start again there, and restored records can lie above
them and stay hidden in this order. Before the application starts, run as `workspace_migrator`:
`update audit.record set tx_number = 0 where tx_number <> 0`. Every program then starts again without a cursor,
because new records get numbers that can lie below its old one.

**Migrations.** The index migrations rewrite `node` in one transaction, fine for a small database;
before upgrading a populated one, build indexes `concurrently` and run migrations outside start-up.
V46 checks and indexes the whole audit trail (4 s for 2.4 million records) and holds back every change
of an item, version, policy or tag link meanwhile: with a larger trail, run it while nobody writes.
V50 checks the trail once more, and V51 and V52 each build an index on it; reads of it wait too.
There is no `lock_timeout`: a read waits for a migration up to the statement timeout.

**Index cost.** Every index slows writes, so each order must earn its own. Drop one only when
`workspace_listings_total{order="…"}` and `pg_stat_user_indexes.idx_scan` both show it unused over a
meaningful period. The four indexes that enforce a rule (`node_pkey`, `node_live_name`,
`node_one_root`, `node_company_id_node_id_key`) stay.

**Prepared statements.** Listings rely on the driver's statement cache and PostgreSQL's generic
plans; forcing fresh plans halved throughput. A disabled cache, a pooler that drops prepared
statements, or very short-lived connections cost the same.
