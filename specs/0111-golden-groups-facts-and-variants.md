# 0111 — Golden operations by group, with caller facts, across variants

## Problem

`Golden.operations` records an API's contract well: one readable file per
endpoint, compared for breaking changes. A large service still can't
adopt it, and so records its contract by hand, often as a hash per
document. A hash shows *that* something changed but not what, or whether
it breaks a caller, so the file gets regenerated and nobody reviews it.

Three gaps stop that service from switching:

- **One folder for everything.** A few hundred operation files in one
  directory means unrelated changes touch the same folder. A service wants
  each part of its API in its own folder, so a change touches only that
  part.
- **No room for the service's own facts.** Who may call an operation,
  which host serves it and how the caller signs in are often reviewed
  together with the contract. They are not part of OpenAPI, so `Golden`
  cannot record them.
- **One spec per run.** A service may build the same API in several
  variants, for example a feature on or off, or local and production.
  Recording each variant separately multiplies every file, and most of
  them are the same in every variant.

## Not doing

- Migrating any particular service.
- Changing what counts as breaking (`Compatibility`), or the `_new` and
  `_changed` workflow.
- Hashing anything. Every file stays readable JSON.

## Shape

```kotlin
golden.operations(
    api,
    groupBy = { endpoint -> endpoint.tags.firstOrNull() ?: "untagged" }, // folder per group
    facts = { endpoint -> mapOf("owner" to "billing", "visibility" to "internal") },
)

// Several variants of one API: a file that is the same in all of them is kept
// once in `common/`, and the others in each variant's own folder.
golden.operations(
    mapOf("feature-off" to a, "feature-on" to b, "production" to c),
    groupBy = …, facts = …,
)
```

- **`groupBy`** puts each operation file in `operations/<group>/`. Leaving
  it out keeps today's flat layout. A group is one folder name. A deleted
  endpoint still shows as a retirement in its own group.
- **`facts`** records the map under `x-facts` in the operation's file.
  Facts are compared as text, so any change to them fails, like
  `request`.
- **Variants** are checked one by one, each against its own folder and then
  `common/`. A file that is now in the wrong place fails and names it, and
  updating moves it.

## Why this shape

`groupBy` takes a function rather than requiring tags, because a service may
group by something it doesn't publish. Tags are just the obvious choice.
`facts` sit in the operation's own file so one review covers what the
endpoint does and who can call it. A separate facts file per group would
split that review in two. The other option for facts is to publish them as
`x-` extensions on the endpoint. That puts service-internal data in the
public document, so I recommend keeping facts test-side.

## Stack

- [x] **`spec-0111-golden-groups`**: `groupBy` on `operations`, retirement
      per group. Done when: a test with two groups writes two folders, and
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
2. Should facts be strings only? Recommend yes. Facts like these are names,
   and a typed map adds a codec for no current need.
3. Should a variant be allowed to drop an endpoint that others have?
   Recommend yes, and then the file is stored per variant, not in common.
   A variant with a feature off often has fewer routes.
4. Should variants also cover `document`, not just `operations`? Recommend
   not yet. Once per-operation files exist, a whole-document golden per
   variant adds little.
