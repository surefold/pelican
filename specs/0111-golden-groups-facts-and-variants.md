# 0111 — Golden operations by group, with caller facts, across variants

## Problem

Doorlist records its API contract by hand rather than with `Golden`. Its
`ApiByAreaGoldensSuite` stores a SHA-256 per area of each published document,
plus one line per operation naming the audience, host and sign-in it needs. A
hash shows *that* something changed, but not what changed or whether it
breaks a caller, so an agent regenerates the file and nobody reviews it.
`Golden.operations` already does the contract half properly: one readable
file per endpoint, compared for breaking changes.

There are three reasons Doorlist cannot switch:

- **One folder for everything.** A few hundred operation files in one
  directory means unrelated changes touch the same folder. Doorlist splits
  its goldens by area so a change touches only its own area.
- **No room for the service's own facts.** Doorlist's audience, host and
  sign-in per operation are the access review. They are not part of
  OpenAPI, so `Golden` cannot record them.
- **One spec per run.** Doorlist builds the same API in three variants:
  identity on or off, and local or production. Recording each variant
  separately triples every file, and most are the same in every variant.

## Not doing

- Doorlist's own migration. That is a Doorlist spec once this ships.
- Changing what counts as breaking (`Compatibility`), or the `_new` and
  `_changed` workflow.
- Hashing anything. Every file stays readable JSON.

## Shape

```kotlin
golden.operations(
    api,
    groupBy = { endpoint -> endpoint.tags.firstOrNull() ?: "unowned" }, // folder per group
    facts = { endpoint -> mapOf("audience" to "Staff", "host" to "Admin") },
)

// Several variants of one API: a file that is the same in all of them is kept
// once in `common/`, and the others in each variant's own folder.
golden.operations(
    mapOf("local-identity-off" to a, "local-identity-on" to b, "production" to c),
    groupBy = …, facts = …,
)
```

- **`groupBy`** puts each operation file in `operations/<group>/`. Leaving
  it out keeps today's flat layout. A deleted endpoint still shows as a
  retirement in its own group.
- **`facts`** records the map under `x-facts` in the operation's file.
  Facts are compared as text, so any change to them fails, like
  `request`.
- **Variants** are checked one by one, each against its own folder and then
  `common/`. A file that is now in the wrong place fails and names it, and
  updating moves it.

## Why this shape

`groupBy` takes a function rather than needing tags, because a service may
group by something it doesn't publish. Tags are just the obvious default.
`facts` sit in the operation's own file so one review covers what the
endpoint does and who can call it. A separate facts file per group would
split that review in two again. The other option for facts is to publish
them as `x-` extensions on the endpoint. That puts service-internal data in
the public document, so I recommend keeping facts test-side.

## Stack

- [ ] **`spec-0111-golden-groups`**: `groupBy` on `operations`, retirement
      per group. Done when: a test with two tags writes two folders, and
      deleting an endpoint fails in its group.
- [ ] **`spec-0111-golden-facts`**: `facts` recorded under `x-facts`.
      Done when: changing one fact fails with the endpoint and fact named.
- [ ] **`spec-0111-golden-variants`**: the variant-map overload and
      `common/`. Done when: three identical variants write only to
      `common/`, a variant that differs writes its own copy, and a stray
      copy fails.
- [ ] **`spec-0111-golden-docs`**: `docs/golden-testing.md` sections and an
      example. Done when: the docs build and the example runs.

## Acceptance

```bash
./gradlew :pelican-test-golden:check
./gradlew build
```

## Open questions

1. Should `groupBy` default to the first tag? Recommend no: keep the flat
   layout by default so existing goldens don't move.
2. Should facts be strings only? Recommend yes. Doorlist's facts are names,
   and a typed map adds a codec for no current need.
3. Should a variant be allowed to drop an endpoint that others have?
   Recommend yes, and then the file is stored per variant, not in common.
   Doorlist's identity-off build has fewer routes.
4. Should variants also cover `document`, not just `operations`? Recommend
   not yet. Doorlist's whole-document hashes go away once per-operation
   files exist.
