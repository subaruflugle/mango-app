# Account sync API (v2)

What the accounts server (`server/src/index.js`, deployed as `mango-accounts`) offers for keeping reading
progress in step between the two apps. Everything here is on the branch `feat/history-sync` and is not
deployed yet.

Two problems it fixes:

1. Both apps used the same single saved blob (`/api/progress`), so Koma's backup zip and kone's `.tachibk`
   overwrote each other. Koma keeps `/api/progress` exactly as it was; kone moves to `/api/backup/tachibk`.
2. There was no per-record history: the only way to see what the other app read was to open its whole
   backup. `/api/history` is a real record store, one record per work, that either app can read and write
   without knowing anything about the other's backup format.

Base URL: `https://mango-accounts.adhm60160.workers.dev`

## Auth

Every call below needs the account token the same way the rest of the API does:

```
Authorization: Bearer <token from /api/register or /api/login>
Content-Type: application/json
```

No `X-Koma` header is needed. (Only `/api/status` checks that header, and it still does.)

Errors keep the existing shape: `{"error": "..."}` with status 401 (`Sign in first`, `Sign in again`),
400, 404, 413 or 500.

## 1. Saved blobs

The old slot is untouched, same paths, same JSON, same stored keys.

| Method | Path | Body | Answer |
| --- | --- | --- | --- |
| GET | `/api/progress` | – | `{"data": "<base64>", "updated": 1700000000000}` |
| PUT | `/api/progress` | `{"data": "<base64>"}` | `{"ok": true, "updated": 1700000000000}` |
| DELETE | `/api/progress` | – | `{"ok": true}` |

Koma's backup lives here. Nothing about it changes.

kone's `.tachibk` backup moves to its own slot, with the same three calls and the same JSON:

| Method | Path | Body | Answer |
| --- | --- | --- | --- |
| GET | `/api/backup/tachibk` | – | `{"data": "<base64>", "updated": 1700000000000}` |
| PUT | `/api/backup/tachibk` | `{"data": "<base64>"}` | `{"ok": true, "updated": 1700000000000}` |
| DELETE | `/api/backup/tachibk` | – | `{"ok": true}` |

`data` is `null` and `updated` is `null` when the slot is empty, the same as `/api/progress` always did.
Each slot holds up to 8 MiB of base64 (a little over 6 MB of `.tachibk`). Slots are separate: writing one
never touches the other. `tachibk` is the only extra slot for now; any other name answers
`404 {"error": "Unknown backup slot"}`.

| Method | Path | Answer |
| --- | --- | --- |
| GET | `/api/backup` | `{"slots": [{"name": "progress", "updated": 1700000000000, "chunks": 3}, {"name": "tachibk", "updated": null, "chunks": 0}]}` |

`chunks` is how many storage pieces the blob is split into (informational; do not rely on it).

### Telling the two apps apart

| Method | Path | Answer |
| --- | --- | --- |
| GET | `/api/sync` | `{"version": 2, "slots": ["progress", "tachibk"], "history": {"max_records": 2000, "page_max": 100, "bulk_max": 200}, "limits": {"max_blob_bytes": 8388608, "chunk_bytes": 102400}}` |

An app can call this after sign-in to know the server supports the new slot and the history API. A server
without it answers `404 Not Found` on that path.

## 2. History records

One record per work per user. A record is small JSON:

```json
{
  "work_id": "w3f2a91c0b7d4e65",
  "title": "One Piece",
  "source": "mangadex",
  "source_id": "/manga/a1c2c3d4-e5f6-7890-abcd-ef1234567890",
  "chapter": {
    "id": "local-42",
    "name": "Chapter 12: The Duel",
    "number": "12.5",
    "url": "https://example.org/chapter/12"
  },
  "page": 7,
  "pages": 20,
  "percent": 0.35,
  "read": true,
  "updated_at": 1700000000000,
  "server_updated_at": 1700000000123,
  "created_at": 1699990000000
}
```

| Field | Type | Sent by client | Meaning |
| --- | --- | --- | --- |
| `work_id` | string `w` + 8–40 hex | optional | The work's identity. Optional on write: leave it out and send `title` and the server makes the same id (see below). |
| `title` | string, ≤300 | recommended | The work's title. Kept so the other app can show and search the record. |
| `source` | string, ≤64 | optional | Which source the read happened on (`"kone"`, `"mangadex"`, …). Not part of the identity. |
| `source_id` | string, ≤512 | optional | The source's own id for the work. Not part of the identity. |
| `chapter.id` | string, ≤64 | optional | The chapter's id **in the client's own database**. Opaque to the server and to the other app. |
| `chapter.name` | string, ≤200 | optional | Chapter title as shown to the reader. |
| `chapter.number` | string, ≤32 | optional | Chapter number as text, so `"12.5"` and `"Extra"` both work. |
| `chapter.url` | string, ≤2048 | optional | Chapter URL on the source, if the client has one. |
| `page` | integer ≥0 | optional | Page index the client stopped on, exactly as the client numbers it (0-based). `null` when unknown. |
| `pages` | integer ≥0 | optional | Number of pages in the chapter, if known. |
| `percent` | number 0–1 | optional | How far through the chapter. Computed from `page`/`pages` when the client leaves it out. |
| `read` | boolean | optional | `true` (default) for a normal history entry; `false` for a record that only remembers a position. |
| `updated_at` | integer ms | optional | When the read happened, from the client's clock. Defaults to the server's time. Future times are pulled back to the server's time. |
| `server_updated_at` | integer ms | server only | When the server last stored this record. Ignored if sent. This is what `since` compares against. |
| `created_at` | integer ms | server only | When the server first stored it. Ignored if sent. |

Everything about the chapter is optional, and so are `page`, `pages` and `percent`. A client that only
knows "this person read this work at this time" can send `{"title": "...", "updated_at": 1700000000000}`
and it is a valid record.

Flat chapter fields are accepted as an alias: `chapter_id`, `chapter_name`, `chapter_number`,
`chapter_url`. Koma's own history entry shape is accepted too: a `manga.title` object is read as `title`.

### The work id

The id is the one kone already makes for ratings and comments, so history lines up with them:

```
normalized = title.lowercase() with everything that is not a letter or a digit removed
            (if that leaves nothing, the trimmed title is used)
work_id    = "w" + first 8 bytes of sha1(utf8(normalized)), as 16 lowercase hex characters
```

Kotlin:

```kotlin
val normalized = title.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.ifEmpty { title.trim() }
val digest = MessageDigest.getInstance("SHA-1").digest(normalized.toByteArray())
"w" + digest.take(8).joinToString("") { "%02x".format(it) }
```

JavaScript:

```js
const normalized = title.toLowerCase().replace(/[^\p{L}\p{N}]/gu, "") || title.trim();
const digest = await crypto.subtle.digest("SHA-1", new TextEncoder().encode(normalized));
"w" + [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("").slice(0, 16);
```

The title is the identity, not the source: the same work read in either app, from any source, is one
record. That matches how ratings and comments already work. If the title changes on a source, the id
changes with it and the old record is left behind; clients should send the id they already store once
they have one.

### Endpoints

| Method | Path | Body | Answer |
| --- | --- | --- | --- |
| GET | `/api/history?limit=50&cursor=&since=` | – | `{"records": [...], "next": "<cursor>"}` (`deleted` appears when `since` is used) |
| GET | `/api/history/<work_id>` | – | `{"record": {...}}`, or `404 {"error": "No history for this work"}` |
| PUT | `/api/history` | a record | `{"record": {...}, "stale": false}` |
| PUT | `/api/history/<work_id>` | a record | `{"record": {...}, "stale": false}` |
| POST | `/api/history` | `{"records": [record, ...]}` or a bare array | `{"saved": 12, "stale": 1, "records": [...]}` |
| DELETE | `/api/history/<work_id>` | – | `{"ok": true}` |
| DELETE | `/api/history` | – | `{"ok": true, "deleted": 12}` |

- **PUT** is an upsert: same work id again replaces the record. On `PUT /api/history/<work_id>` the id in
  the path wins over one in the body.
- **POST** saves up to 200 records in one call, in order. `saved` counts the ones that were stored,
  `stale` the ones that lost to a newer record already on the server, and `records` holds what the server
  now has for the saved ones.
- **DELETE `/api/history`** clears the whole history for the account. Clients should clear their own copy
  and their `since` marker with it.

### Conflicts

The newest `updated_at` wins. If a pushed record is older than the one already stored, nothing is
overwritten, the stored record comes back with `"stale": true`, and the client should take that copy.
Equal timestamps overwrite (the later write wins).

### Paging and "what changed"

`GET /api/history` returns records newest first, by the server's clock.

- `limit` is 50 by default, 100 at most.
- `next` is a cursor for the next page, or `null` when the page was the last one. Pass it back as
  `cursor=<next>`. Treat it as opaque; do not build one.
- Page until `next` is `null`. The server does not return a total count.
- `since=<server_updated_at>` narrows the list to records stored at or after that moment, which is what a
  device needs to catch up: send the newest `server_updated_at` it has seen, keep the returned records,
  and remember the newest one for next time. `since` is inclusive of that millisecond, so a client should
  treat the records it gets as an upsert by `work_id` (getting one it already has again is harmless).
- With `since`, the answer also carries `deleted`: `[{"work_id": "w…", "deleted_at": 1700000000000}]`.
  Those are records removed since that moment; a client should drop them. Tombstones are kept for 90
  days, then dropped.

### Limits

- 2000 records per user. Past that the oldest are dropped as new ones arrive.
- 200 records per `POST /api/history`.
- 100 records per page.
- Field lengths as in the table above; longer text is cut, not refused.

### Examples

```bash
B=https://mango-accounts.adhm60160.workers.dev
T=<token>

# one record, no chapter information at all
curl -s -XPUT "$B/api/history" -H "Authorization: Bearer $T" \
  -d '{"title":"One Piece","page":3,"pages":20,"source":"koma"}'

# a record with chapter identity
curl -s -XPUT "$B/api/history" -H "Authorization: Bearer $T" \
  -d '{"title":"Berserk","chapter":{"id":"41","name":"Chapter 41","number":"41"},"page":12,"pages":24}'

# push a batch
curl -s -XPOST "$B/api/history" -H "Authorization: Bearer $T" \
  -d '{"records":[{"title":"Vagabond","page":1},{"title":"20th Century Boys","page":9,"pages":18}]}'

# newest 50, then catch up from a marker
curl -s "$B/api/history?limit=50" -H "Authorization: Bearer $T"
curl -s "$B/api/history?since=1700000000000" -H "Authorization: Bearer $T"

# one record, then remove it
curl -s "$B/api/history/w3f2a91c0b7d4e65" -H "Authorization: Bearer $T"
curl -s -XDELETE "$B/api/history/w3f2a91c0b7d4e65" -H "Authorization: Bearer $T"
```

## What the apps send

- **Koma** (today) has history entries with `updated_at` and `manga.title`, and chapter rows that only
  carry a local `chapter_id`. It can post each entry as it is, or add `chapter.number` / `chapter.name`
  when it has them. Nothing else is required.
- **kone** has the work id, the title, the chapter row (id, name, number) and the page. It can send all of
  them; its `chapter.id` is only meaningful on that device, which is why the server stores it untouched
  and never tries to match it.

## What is unchanged

- `/api/progress`: same paths, same request and response JSON, same stored keys (`p:<user>` and
  `p:<user>:<n>`), same 8 MiB cap. Koma's client keeps working as it is.
- Auth, error shapes, and every other route (`/api/status`, `/api/me`, badges, works, comments, groups,
  DM, notifications, admin) are untouched.
- No new binding, no D1, no new dependency: the same single Durable Object and its storage.
