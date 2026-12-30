# Logging

## Format

The application writes to standard output only, with no file and no asynchronous appender. With `LOG_FORMAT=ecs`
(the container, CI and the integration tests) every line is one JSON object in Elastic Common Schema form:
`@timestamp` in UTC, `log.level`, `log.logger`, `message`, `service.name`. Dotted keys are nested, so
`http.request.id` reads as `jq '.http.request.id'`, and a multi-line value stays on one physical line.

With `LOG_FORMAT` empty, the developer console prints the message and then `key="value"` pairs, with line breaks
written as `\n` so a value cannot forge a line. A stack trace is one of those pairs, so it prints as one escaped
line there.

## Tracing

Every line written while serving a request carries `trace.id` and `span.id`, also on a Reactor thread after an
I/O boundary. A W3C `traceparent` header continues the client's trace, and so does a B3 header (`b3` or
`X-B3-*`), whose trace id may be 16 hex characters. Error responses carry the trace id as `traceId`.

The client chooses the trace id, so the server-assigned `http.request.id` is the key for one request. No span
leaves the application: no exporter is configured.

## Writing a line

Use SLF4J's fluent API with a constant message and every variable as a key-value pair, so a search on the
message finds every occurrence. Pass an expensive value as a supplier; a disabled level never builds it.

```java
LOG.atDebug()
    .addKeyValue("queryName", "visibleItem")
    .addKeyValue("nodeId", nodeId)
    .addKeyValue("sqlPreview", () -> renderer.render(visibleItem).preview())
    .log("query");
```

Keys take the Elastic Common Schema name where one exists, and keep one meaning across the code base.

## Server errors

Every 5xx writes one line with `error.type`, `error.message`, `error.code` and a stack trace that
starts at the root cause. The line is `ERROR`, or `WARN` when the server sheds load at capacity or a
company's tags are busy. A refusal made on purpose (those two, or with the identity provider
unavailable) has no stack trace. Messages and paths are cut at 1,000 characters and stack traces at
4,000, so a line stays under Docker's 16 KiB split.

## Purge jobs

An item a purge job cannot remove writes one `ERROR` line with `companyId`, `nodeId`, `error.type`
and `error.message`; for a purge a caller asked for, also `operationId`. The item stays in the
trash. A purge that met a deadlock, lost its connection or did not get the company's tags in time
writes the same keys at `WARN`: the next run tries it again. A removal that succeeds writes no line:
the audit trail records it.

## Refused requests

A refusal the audit trail should keep but could not, because the database failed or took longer than 2 s, writes
one `ERROR` line with `http.request.id`, `error.type` and `error.message`. The caller got the refusal all the same.
A record cancelled because the client left before the answer writes no such line.

## Audit months

The daily job that creates and drops months of the audit trail writes one line, with `error.type` and
`error.message`, only when it could not finish: `WARN` when an open change kept it waiting too long, `ERROR` for any
other failure. The next run tries again; the alert `AuditMonthsNotMaintained` tells when none succeeds.

## Storage counters

The daily repair writes one `WARN` line for each counter it corrects, with `companyId`, `recordedBytes`,
`actualBytes` and, for a user's counter, `user.id`. Any such line means that something changed versions or
counters past the triggers. A company whose repair failed writes one `WARN` line with `companyId`,
`error.type` and `error.message`, and waits for the next run.

A failed refresh of the storage gauges writes one `WARN` line with `error.type` and `error.message`. The gauges keep
their last values; the alert `WorkspaceUsageRefreshFailing` tells when they are old.

## Security events

| Refusal | Level | `event.action` |
|---|---|---|
| 401, a refused token | `WARN` | `authn_login_fail` |
| 403, a refused authorization, not a reached storage limit | `WARN` | `authz_fail` |
| 400 answered by the application | `INFO` | `input_validation_fail` |

A 400 answered before the application's handlers, such as a malformed path, writes no line. Neither does a 404,
which also hides other companies' items, nor a 429, nor a 403 `quota-exceeded`: the caller had the right to write.

Anyone can send refusals without a valid token, at any rate. Requests without a token and refused tokens
therefore get separate shares: `workspace.security-events.unauthenticated-lines-per-minute` lines (10) each per
clock minute, for the whole instance. The first line after a minute that dropped lines reports how many in
`heldBackLines`. The `http_server_requests_seconds_count` metric counts every refusal by `status`.

Only the application's own reason is logged as written. A token rejected by the resource server or the
framework is named by one word, never by the framework's message.

## Keys

| Key | Meaning |
|---|---|
| `queryName` | the repository query a `query` line belongs to |
| `sqlPreview` | the statement with every bound value redacted, then one line per binding |
| `companyId` | the company a query reads for, or whose item, image or storage counter a job's line is about |
| `nodeId` | the item read by id, or the one a purge job could not remove |
| `versionId` | the version of an image that gets no thumbnail, or whose thumbnail could not be recorded |
| `operationId` | the operation read by id, or the accepted purge that failed |
| `folderId` | the folder a query reads below, or checks the caller may list |
| `storageKey` | the store's key of a file's bytes that are missing, left behind, or could not be deleted |
| `deletedObjects` | how many objects no row names a sweep deleted |
| `foreignObjects` | how many objects a sweep left because the application did not make them |
| `abortedUploads` | how many unfinished uploads in parts a sweep aborted |
| `rowsWithoutTheirBytes` | how many rows a sweep found whose bytes are missing from the store or were changed there |
| `recordedBytes` | the bytes a storage counter held before the repair corrected it |
| `actualBytes` | the bytes of the stored versions, which the counter was set to |
| `depth` | how many levels below that folder are read |
| `scope` | the listing a page belongs to: top level, a folder's children, a subtree, or shared items |
| `limit` | the most rows a listing page asks for |
| `fileId` | the file whose versions are read |
| `page` | the zero-based page asked for, of versions or of users with their storage |
| `size` | the most rows such a page holds |
| `http.request.id` | the request's id, also `requestId` in an error response |
| `http.response.status_code` | the status of a server error response |
| `event.action` | the security event, see the table above |
| `event.outcome` | always `failure` |
| `event.reason` | `no bearer token`, `expired`, `claims`, `invalid`, or the application's own reason (such as `the user is disabled`); on a thumbnail line, why the image gets none: `too-many-pixels`, `side-too-long`, `too-many-scans`, `unreadable`, `source-too-large`, `content-missing` or `attempts-used-up`; on a sweep's line about a row, `content-missing`, `content-changed` or `content-refused`; on a `heldBackLines` line, the share: `no bearer token` or `refused token` |
| `heldBackLines` | lines of one share that an earlier minute dropped |
| `user.id` | the token's subject when the request carried a valid token; absent when a web filter raises the 400 or 403, which the application does not do. On a corrected storage counter, the user it counts; absent for the company's own |
| `url.path` | the path of a refused authorization, without its query string |
| `error.type` | the exception class behind a server error, or behind the failure a line reports |
| `error.message` | the failure's message |
| `error.code` | the last segment of the problem `type`, else the status, as in `service-unavailable` |
| `error.stack_trace` | the stack trace, root cause first |

A unit test fails when the code logs a key this table does not list, or the table lists one the code no longer
logs.

## Never logged

Bearer tokens, `Authorization` values, cookies, passwords, request or response bodies, email addresses, people's
names, query strings. A user is identified by the token's subject only.
