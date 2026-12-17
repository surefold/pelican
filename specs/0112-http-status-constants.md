# 0112 - Names for HTTP status codes

## Problem

Endpoint authors can write `errorJson<Problem>(429, "...")`, but finding the
number for "Too Many Requests" takes a lookup. The editor could offer that
name wherever Pelican takes a status.

## Not doing

No new status type, overloads, lookup table, reason phrases or dependencies.
Keep the existing validation and allow numeric literals throughout the DSL.

## Shape

`dev.surefold.pelican.HttpStatus` in `pelican-core` is a Kotlin object with
one `const val` of type `Int` per named, permanent HTTP status in the
[IANA registry](https://www.iana.org/assignments/http-status-codes/).
Use the registered names in upper snake case, such as `UNPROCESSABLE_CONTENT`.

```kotlin
json<Order>(status = HttpStatus.CREATED)
empty(status = HttpStatus.NO_CONTENT)
errorJson<Problem>(HttpStatus.TOO_MANY_REQUESTS, "Try again later")
errorJson<Problem>(419, "Session expired")
```

## Why this shape

An enum would require conversion at existing call sites or a second set
of overloads. Integer constants give callers completion and leave room for
unregistered statuses such as 419.

## Stack

- [x] **`spec-0112-http-status`** ([#522](https://github.com/surefold/pelican/pull/522)) adds the constants, core API dump, declaration tests and reference.
      Done when named and numeric statuses obey the same declaration rules.

## Acceptance

```bash
./gradlew :pelican-core:test --tests '*OutputDeclarationTest' :pelican-core:apiCheck
./gradlew spotlessApply && ./gradlew build
```

## Open questions

- Include temporary, unused or obsolete entries? Recommend leaving 104, 306,
  418 and 510 numeric. Adding a permanent name later is compatible.
- Add older names for 413 and 422? Recommend one name per code, following
  RFC 9110 (`CONTENT_TOO_LARGE` and `UNPROCESSABLE_CONTENT`).
