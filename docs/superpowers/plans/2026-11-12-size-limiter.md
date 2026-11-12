# SizeLimiter (per-token size limits) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the unreleased `scalarCodePointLimit` setting with one immutable `SizeLimiter` value class that limits the size of every unbounded token read from untrusted input: scalars, comments, tags (incl. directive parts) and anchors/aliases.

**Architecture:** `SizeLimiter` (package `api`) holds four limits and is passed through `LoadSettingsBuilder.setSizeLimiter()`. `StreamReader` generalises the current "scalar region" (`scalarStart`, `startScalar/endScalar/clearScalar/resumeScalar`) into a single "token region" that carries its own limit and kind; the look-ahead check in `ensureEnoughData()` and the window cap in `maxWindowCapacity()` use the region's limit. `ScannerImpl` opens a region around each token kind through one helper.

**Tech Stack:** Java 11, JUnit 5, Maven (`./mvnw`), Google Java Style (formatter plugin), license headers.

**Spec:** the user request on branch `scalar-code-point-limit`: "restrict the size for all — scalars, comments, tags, aliases. The setting must be a single data class like SizeLimiter with all the settings to reduce the API." Builds on commits `73e964e`, `386f8cb`, `6a5ed46` and `docs/superpowers/plans/2026-10-28-bound-code-points-window.md`.

## Global Constraints

- `scalarCodePointLimit` was never released (3.3-SNAPSHOT): remove `LoadSettingsBuilder.setScalarCodePointLimit` and `LoadSettings.getScalarCodePointLimit` outright, no deprecation.
- The document limit `codePointLimit` (released API) stays where it is, unchanged.
- Java 11: no records. `SizeLimiter` is a `public final` immutable class with `with*` copy methods (no extra builder class).
- Defaults: scalar `64 * 1024`, comment `64 * 1024`, tag `512`, anchor/alias `512` code points.
- Every limit must be `>= 1`; otherwise `IllegalArgumentException("<name> must be positive: <value>")`.
- Size is counted in code points as written in the source, including indicators (`#`, `&`, `*`, `!`, `!<`/`>`, quotes) — same rule as today's scalar count.
- Error type and text: `YamlEngineException("The incoming YAML <kind> exceeds the limit: <N> code points.")` with `<kind>` ∈ `scalar`, `comment`, `tag`, `anchor`, `alias`. The scalar message must stay byte-identical to today's.
- Limits apply whether or not `parseComments` is enabled (comments are scanned into a String either way).
- Run `./mvnw clean verify` (formatter + license + all tests) before the final commit.

## Review Focus

1. **Comment in a block scalar header** (`|  # very long…`) — scanned while the scalar region is open. Expected: the nested comment counts toward the enclosing scalar (no second region, no reset of the scalar start). Test: `TokenSizeLimitTest.commentInBlockScalarHeaderCountsTowardScalar` (Task 3).
2. **Huge comment streamed from a Reader** with a huge document limit — must fail fast, not buffer the whole comment. Test: `TokenSizeLimitTest.hugeStreamedCommentFailsEarly` (Task 3).
3. **Reserved directive with a huge rest-of-line** (`%FOO aaaa…`) and huge `%TAG` prefix — previously unbounded skip loops. Test: `TokenSizeLimitTest.reservedDirectiveParametersLimitedAsComment`, `tagDirectivePrefixOverLimitFails` (Task 5).
4. **Reader reused after a limit failure** for each new kind — the region must be cleared in `finally`, so the next load succeeds. Test: `TokenSizeLimitTest.readerStateResetAfterAnchorFailure` (Task 4).
5. **`SizeLimiter.unlimited()`** (all `Integer.MAX_VALUE`) — no `int` overflow in `index - start + size` / `limit + LOOKAHEAD_SLACK`. Test: `StreamReaderWindowTest` already loads with MAX_VALUE; keep it via `unlimited()` (Task 2).

---

### Task 1: `SizeLimiter` value class and settings wiring

**Files:**
- Create: `src/main/java/org/snakeyaml/engine/v2/api/SizeLimiter.java`
- Modify: `src/main/java/org/snakeyaml/engine/v2/api/LoadSettings.java` (replace `scalarCodePointLimit` field/ctor arg/getter)
- Modify: `src/main/java/org/snakeyaml/engine/v2/api/LoadSettingsBuilder.java` (replace field, default, setter, `build()`)
- Modify: `src/main/java/org/snakeyaml/engine/v2/scanner/StreamReader.java:96` (read `getSizeLimiter().getScalarLimit()`)
- Modify tests: `ScalarSizeLimitTest`, `CodePointLimitStreamingTest:90,138`, `StreamReaderWindowTest:38,61`
- Test: `src/test/java/org/snakeyaml/engine/v2/api/SizeLimiterTest.java`

**Interfaces:**
- Produces:
  - `public final class SizeLimiter`
    - `public static final int DEFAULT_SCALAR_LIMIT = 64 * 1024`, `DEFAULT_COMMENT_LIMIT = 64 * 1024`, `DEFAULT_TAG_LIMIT = 512`, `DEFAULT_ANCHOR_LIMIT = 512`
    - `public static SizeLimiter defaults()`, `public static SizeLimiter unlimited()` (all `Integer.MAX_VALUE`)
    - `public int getScalarLimit()`, `getCommentLimit()`, `getTagLimit()`, `getAnchorLimit()` (anchor limit covers aliases)
    - `public SizeLimiter withScalarLimit(int)`, `withCommentLimit(int)`, `withTagLimit(int)`, `withAnchorLimit(int)` — return a new instance
    - `equals`/`hashCode`/`toString` over the four fields
  - `LoadSettingsBuilder setSizeLimiter(SizeLimiter)` (`Objects.requireNonNull`), default `SizeLimiter.defaults()`
  - `SizeLimiter LoadSettings.getSizeLimiter()`

- [ ] **Step 1: Write the failing test `SizeLimiterTest`**

```java
@Test void defaults() {
  SizeLimiter l = LoadSettings.builder().build().getSizeLimiter();
  assertEquals(SizeLimiter.defaults(), l);
  assertEquals(65536, l.getScalarLimit()); assertEquals(65536, l.getCommentLimit());
  assertEquals(512, l.getTagLimit());      assertEquals(512, l.getAnchorLimit());
}
@Test void withersCopy() {
  SizeLimiter d = SizeLimiter.defaults();
  SizeLimiter c = d.withTagLimit(10);
  assertEquals(10, c.getTagLimit()); assertEquals(512, d.getTagLimit());
  assertEquals(d.getScalarLimit(), c.getScalarLimit());
}
@Test void unlimited() { assertEquals(Integer.MAX_VALUE, SizeLimiter.unlimited().getCommentLimit()); }
@Test void rejectsNonPositive() {
  IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
      () -> SizeLimiter.defaults().withAnchorLimit(0));
  assertEquals("anchorLimit must be positive: 0", e.getMessage());
}
@Test void rejectsNull() {
  assertThrows(NullPointerException.class, () -> LoadSettings.builder().setSizeLimiter(null));
}
```

- [ ] **Step 2: Run** `./mvnw test -Dtest=SizeLimiterTest` — Expected: compilation failure (`SizeLimiter` missing).
- [ ] **Step 3: Implement** `SizeLimiter` (private 4-arg ctor validating each value, Javadoc stating the counting rule from Global Constraints) and the settings wiring; delete `setScalarCodePointLimit`/`getScalarCodePointLimit`. `StreamReader` keeps its scalar-only logic for now, sourcing the value from `getSizeLimiter().getScalarLimit()`.
- [ ] **Step 4: Migrate existing tests** — replace `.setScalarCodePointLimit(x)` with `.setSizeLimiter(SizeLimiter.defaults().withScalarLimit(x))`, and `Integer.MAX_VALUE` uses with `SizeLimiter.unlimited()`; change `ScalarSizeLimitTest.defaultIs64K` to read `getSizeLimiter().getScalarLimit()`.
- [ ] **Step 5: Run** `./mvnw test -Dtest='SizeLimiterTest,ScalarSizeLimitTest,CodePointLimitStreamingTest,StreamReaderWindowTest'` — Expected: all PASS.
- [ ] **Step 6: Commit** `git commit -m "Replace scalarCodePointLimit with the SizeLimiter setting"`

---

### Task 2: Generalise the StreamReader scalar region into a token region

Pure refactoring; behaviour for scalars unchanged.

**Files:**
- Create: `src/main/java/org/snakeyaml/engine/v2/scanner/LimitedToken.java` (package-private enum)
- Modify: `src/main/java/org/snakeyaml/engine/v2/scanner/StreamReader.java` (fields `scalarStart`, `scalarCodePointLimit`; methods `startScalar/resumeScalar/endScalar/clearScalar/scalarLimitExceeded/maxWindowCapacity`, check in `ensureEnoughData`)
- Modify: `src/main/java/org/snakeyaml/engine/v2/scanner/ScannerImpl.java` (`fetchBlockScalar`, `fetchFlowScalar`, `fetchPlain`, `scanPlain`)
- Modify: `src/test/java/org/snakeyaml/engine/v2/scanner/StreamReaderWindowTest.java:63`

**Interfaces:**
- Consumes: `SizeLimiter` getters (Task 1).
- Produces:
  - `enum LimitedToken { SCALAR("scalar"), COMMENT("comment"), TAG("tag"), ANCHOR("anchor"), ALIAS("alias"); int limit(SizeLimiter); String label() }` — `ANCHOR` and `ALIAS` both use `getAnchorLimit()`.
  - `StreamReader`: fields `int tokenStart = -1`, `LimitedToken tokenKind`; `SizeLimiter sizeLimiter` from settings.
    - `void startToken(LimitedToken kind)` — region from current index
    - `void resumeToken(LimitedToken kind, int startIndex)`
    - `void endToken(int endIndex)` — clears, then throws if `endIndex - start > limit`
    - `void clearToken()`
    - `boolean isTokenOpen()`
  - `ScannerImpl`: `private <T> T limited(LimitedToken kind, Supplier<T> scan)` — if `reader.isTokenOpen()` just returns `scan.get()` (nested token counts toward the outer one); else `startToken`, `scan.get()`, `endToken(reader.getIndex())`, `finally clearToken()`.

- [ ] **Step 1: Update `StreamReaderWindowTest`** to call `reader.startToken(LimitedToken.SCALAR)` instead of `startScalar()`, so it fails to compile.
- [ ] **Step 2: Run** `./mvnw test -Dtest=StreamReaderWindowTest` — Expected: compilation failure.
- [ ] **Step 3: Implement** the rename/generalisation. In `ensureEnoughData` and `maxWindowCapacity` use `tokenKind.limit(sizeLimiter)` where `scalarCodePointLimit` was used (keep the `long` arithmetic). Exception text: `"The incoming YAML " + kind.label() + " exceeds the limit: " + limit + " code points."`. Replace the three try/finally blocks in `fetchBlockScalar`/`fetchFlowScalar` with `limited(LimitedToken.SCALAR, ...)`; `fetchPlain`/`scanPlain` keep their special handling (whitespace not counted), but call `startToken/clearToken/resumeToken(SCALAR, startIndex)/endToken`.
- [ ] **Step 4: Run** `./mvnw test -Dtest='ScalarSizeLimitTest,StreamReaderWindowTest,CodePointLimitStreamingTest'` — Expected: PASS, scalar message unchanged.
- [ ] **Step 5: Commit** `git commit -m "StreamReader: generalise the scalar size region to any limited token"`

---

### Task 3: Limit comments

**Files:**
- Modify: `ScannerImpl.scanComment` (≈ line 1268) — wrap its body with `limited(LimitedToken.COMMENT, ...)`.
- Test: create `src/test/java/org/snakeyaml/engine/usecases/untrusted/TokenSizeLimitTest.java` (shared `assertFails(String yaml, String kind, int limit)` helper; `LIMIT = 100`; loader built with `SizeLimiter.defaults().withCommentLimit(LIMIT).withTagLimit(LIMIT).withAnchorLimit(LIMIT)` and scalar limit `1000`).

**Interfaces:**
- Consumes: `limited(...)`, `LimitedToken.COMMENT` (Task 2).

Because `limited` skips nesting, the comment in a block scalar header stays inside the scalar region; comments from `scanToNextToken` and `scanDirectiveIgnoredLine` get their own region.

- [ ] **Step 1: Write failing tests**

```java
@Test void commentAtLimitLoads() { // '#' counts
  assertEquals(Map.of("k", "v"), load.loadFromString("k: v #" + "c".repeat(LIMIT - 1)));
}
@Test void commentOverLimitFails() { assertFails("k: v #" + "c".repeat(LIMIT), "comment", LIMIT); }
@Test void blockCommentOverLimitFails() { assertFails("#" + "c".repeat(LIMIT) + "\nk: v", "comment", LIMIT); }
@Test void commentOverLimitFailsWithParseComments() { /* same input, settings .setParseComments(true) */ }
@Test void commentInBlockScalarHeaderCountsTowardScalar() {
  // 150-char comment > comment limit 100, but whole block scalar < scalar limit 1000
  assertEquals("x\n", load.loadFromString("|  #" + "c".repeat(150) + "\n  x\n"));
}
@Test void hugeStreamedCommentFailsEarly() {
  // CountingReader("#", 'c', 100_000_000L, "\n"), settings with setCodePointLimit(Integer.MAX_VALUE),
  // default SizeLimiter; assertTimeoutPreemptively(1s); message "... comment exceeds the limit: 65536 code points."
}
```

- [ ] **Step 2: Run** `./mvnw test -Dtest=TokenSizeLimitTest` — Expected: the `*Fails*` tests FAIL (no exception).
- [ ] **Step 3: Implement** the wrap in `scanComment`.
- [ ] **Step 4: Run** `./mvnw test -Dtest='TokenSizeLimitTest,ScalarSizeLimitTest'` and the comment-related suites `./mvnw test -Dtest='*Comment*'` — Expected: PASS.
- [ ] **Step 5: Commit** `git commit -m "Limit the size of a comment (SizeLimiter.commentLimit)"`

---

### Task 4: Limit anchors and aliases

**Files:**
- Modify: `ScannerImpl.fetchAlias` / `fetchAnchor` (≈ lines 909–938): `limited(LimitedToken.ALIAS / ANCHOR, () -> scanAnchor(false / true))`.
- Test: `TokenSizeLimitTest`.

- [ ] **Step 1: Write failing tests**

```java
@Test void anchorAtLimitLoads() { // '&' counts
  assertEquals(List.of("v", "v"), load.loadFromString("- &" + "a".repeat(LIMIT - 1) + " v\n- *" + "a".repeat(LIMIT - 1)));
}
@Test void anchorOverLimitFails() { assertFails("&" + "a".repeat(LIMIT) + " v", "anchor", LIMIT); }
@Test void aliasOverLimitFails() { assertFails("- *" + "a".repeat(LIMIT), "alias", LIMIT); }
@Test void readerStateResetAfterAnchorFailure() {
  assertFails("&" + "a".repeat(LIMIT) + " v", "anchor", LIMIT);
  assertEquals(Map.of("ok", 1), load.loadFromString("ok: 1"));
}
```

- [ ] **Step 2: Run** `./mvnw test -Dtest=TokenSizeLimitTest` — Expected: new `*Fails*` tests FAIL.
- [ ] **Step 3: Implement** the two wraps.
- [ ] **Step 4: Run** `./mvnw test -Dtest=TokenSizeLimitTest` — Expected: PASS.
- [ ] **Step 5: Commit** `git commit -m "Limit the size of anchors and aliases (SizeLimiter.anchorLimit)"`

---

### Task 5: Limit tags and directives

**Files:**
- Modify: `ScannerImpl.fetchTag` (≈ line 943): `limited(LimitedToken.TAG, this::scanTag)`.
- Modify: `ScannerImpl.scanDirective` (≈ line 1288):
  - `scanDirectiveName(...)` under `TAG`
  - `scanTagDirectiveHandle` and `scanTagDirectivePrefix` (inside `scanTagDirectiveValue`) each under `TAG`
  - reserved-directive rest-of-line skip loop (`else` branch) under `COMMENT` (it is ignored text)
  - `%YAML` numbers are already capped at 3 digits — no change.
- Test: `TokenSizeLimitTest`.

- [ ] **Step 1: Write failing tests**

```java
@Test void shorthandTagAtLimitLoads() { // "!" counts; local tag => no constructor, use Compose/Parse
  // parse "!" + "t".repeat(LIMIT - 1) + " v" with new Parse(settings) and assert a ScalarEvent tag of that length
}
@Test void shorthandTagOverLimitFails() { assertFails("!" + "t".repeat(LIMIT) + " v", "tag", LIMIT); }
@Test void verbatimTagOverLimitFails() { assertFails("!<" + "t".repeat(LIMIT) + "> v", "tag", LIMIT); }
@Test void tagDirectivePrefixOverLimitFails() {
  assertFails("%TAG !e! tag:" + "p".repeat(LIMIT) + "\n---\n!e!x v", "tag", LIMIT);
}
@Test void directiveNameOverLimitFails() { assertFails("%" + "D".repeat(LIMIT + 1) + "\n---\nv", "tag", LIMIT); }
@Test void reservedDirectiveParametersLimitedAsComment() {
  assertFails("%FOO " + "p".repeat(LIMIT + 1) + "\n---\nv", "comment", LIMIT);
}
```

Use the `Parse` low-level API for any assertion that would otherwise need a constructor for an unknown local tag.

- [ ] **Step 2: Run** `./mvnw test -Dtest=TokenSizeLimitTest` — Expected: new `*Fails*` tests FAIL.
- [ ] **Step 3: Implement** the wraps.
- [ ] **Step 4: Run** `./mvnw test -Dtest='TokenSizeLimitTest,*Directive*,*Tag*'` — Expected: PASS.
- [ ] **Step 5: Commit** `git commit -m "Limit the size of tags and directives (SizeLimiter.tagLimit)"`

---

### Task 6: Changelog, docs, full verification

**Files:**
- Modify: `src/changes/changes.xml:10-13` — replace the `scalarCodePointLimit` action with: "Add LoadSettings.sizeLimiter (SizeLimiter) to reject huge scalars (64 KB), comments (64 KB), tags (512) and anchors/aliases (512 code points) from untrusted input. Use setSizeLimiter(SizeLimiter.defaults().withScalarLimit(...)) or SizeLimiter.unlimited() for trusted input."
- Modify: Javadoc of `LoadSettingsBuilder.setSizeLimiter` (what is counted, enforced while reading, document limit is separate).
- Modify (if they reference `scalarCodePointLimit`): `docs/superpowers/plans/2026-10-28-bound-code-points-window.md` — add a one-line note pointing to this plan; do not rewrite history.

- [ ] **Step 1: Check leftovers** `grep -rn "ScalarCodePointLimit\|startScalar\|endScalar\|clearScalar\|resumeScalar" src` — Expected: no output.
- [ ] **Step 2: Run** `./mvnw clean verify` — Expected: BUILD SUCCESS (formatter, license, full YAML test suite).
- [ ] **Step 3: Commit** `git commit -m "Document SizeLimiter"`
