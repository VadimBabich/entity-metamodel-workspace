# Logging

## Format

The application writes to standard output only: no file, no asynchronous appender. In the container,
in CI and in the integration tests, `LOG_FORMAT=ecs` makes every line one JSON object in Elastic Common
Schema form, with `@timestamp` in UTC, `log.level`, `log.logger`, `message` and `service.name`. A dotted
key is written nested: `http.request.id` reads as `jq '.http.request.id'`. JSON escapes line breaks, so a
multi-line value such as a query preview stays one physical line.

With `LOG_FORMAT` empty, a developer's console uses the pattern in `application.yaml`: the message
followed by the key-value pairs as `key="value"`, with every line break written as `\n` so a value
cannot forge a line. `LOG_FORMAT=ecs` reproduces the container's output locally.

## How a line is written

Through SLF4J's fluent API: a constant message and every variable as a key-value pair, so the message
never carries a value and a search on the message finds every occurrence. A value that costs something
to build, such as a query preview, is passed as a supplier, so a disabled level pays nothing.

```java
LOG.atDebug()
    .addKeyValue("queryName", "visibleItem")
    .addKeyValue("nodeId", nodeId)
    .addKeyValue("sqlPreview", () -> renderer.render(visibleItem).preview())
    .log("query");
```

Keys use the Elastic Common Schema name where one exists and this application's own name otherwise,
each with one meaning across the code base.

## Keys

| Key | Meaning |
|---|---|
| `queryName` | the repository query a `query` line belongs to |
| `sqlPreview` | the query's statement with every bound value redacted, then one line per binding |
| `companyId` | the company whose root folder is read |
| `nodeId` | the item read by id |
| `folderId` | the folder a query reads below, or checks the caller may list |
| `depth` | how many levels below that folder are read |
| `scope` | the listing a page belongs to: the top level, a folder's children, a subtree or the shared items |
| `limit` | the largest number of rows a listing page asks for |
| `fileId` | the file whose versions are read |
| `page` | the zero-based number of the version page asked for |
| `size` | the number of versions on a page |
| `http.request.id` | the request's id, also the `requestId` member of an error response |
| `http.response.status_code` | the status of a server error response |
| `problemType` | the `type` of that response's problem |
| `event.reason` | why a valid token was refused |
| `error.message` | why fetching the identity provider's signing keys failed |

A unit test fails when the code logs a key this table does not list, or the table lists one the code no
longer logs.

## What never enters a line

No bearer token, `Authorization` value, cookie, password, request or response body, email address,
person's name or query string. A user is identified by the token's subject only.
