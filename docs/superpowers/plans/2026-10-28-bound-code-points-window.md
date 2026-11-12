# Scalar Size Limit Implementation Plan

> **Superseded:** `scalarCodePointLimit` and `startScalar()/endScalar()` were replaced by `SizeLimiter` and a generic token region, see `2026-11-12-size-limiter.md`.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Reject any single scalar longer than a configurable number of source code points (default 64 KB), checked while reading, so a malicious document with a huge scalar fails early and `StreamReader.codePointsWindow` stays small.

**Architecture:** `ScannerImpl` tells `StreamReader` when a scalar starts and ends (`startScalar()` / `endScalar()`). While a scalar is open, `StreamReader.ensureEnoughData` refuses any look-ahead past `scalarCodePointLimit + LOOKAHEAD_SLACK` from the scalar start. This early check runs only when new data must be read, so it costs nothing per character, and it keeps the window under `scalarCodePointLimit + LOOKAHEAD_SLACK + buffer`. `endScalar(endIndex)` then does the exact check against the scalar's real end. A second task caps the window by `codePointLimit` for non-scalar tokens (comments, whitespace).

**Tech Stack:** Java 11, JUnit 5, Maven (`./mvnw`).

**Spec:** this file. Decisions from the user (2026-10-28): the limit is separate from `codePointLimit`, the default is 64 KB, and it counts **source** code points (the scalar as written, including quotes, escapes, line breaks, and the block scalar header and indentation).

## Global Constraints

- Setting name: `LoadSettingsBuilder.setScalarCodePointLimit(int)` / `LoadSettings.getScalarCodePointLimit()`; default `64 * 1024`.
- Error message (exact): `"The incoming YAML scalar exceeds the limit: " + limit + " code points."`, thrown as `YamlEngineException` (same type as the document limit).
- The limit applies to every scalar: plain, single-quoted, double-quoted, literal, and folded, whether a key or a value. It does not replace the existing 1024-char simple key rule.
- This changes behavior for users with scalars over 64 KB. `changes.xml` must say how to raise the limit.
- Google Java Style (`./mvnw verify` validates formatting); license headers on new files.
- Keep `Mark` semantics in `StreamReader`: never compact the window in place.

## Review Focus

1. A scalar of exactly `limit` source code points must load, and `limit + 1` must fail. This holds for every style, and the closing quote counts toward the length.
2. A scalar made of many short chunks (`"a a a …"`, a multi-line plain scalar, a long block scalar) must fail too, not only a single long run. The `index - scalarStart` part of the check covers this.
3. An exception thrown in the middle of a scalar must not leave `scalarStart` set. A `finally` calls `clearScalar()`, which never throws, so it cannot hide the original exception.
6. Trailing whitespace or a line break after a plain scalar is not part of the scalar: `k: <100 a's>\n` and `k: <100 a's>   # c` must load with limit 100.
4. Many scalars that are each under the limit but larger than it in total must load (the limit applies to each scalar).
5. Existing tests with scalars over 64 KB (for example `StreamReaderWindowTest.longTokenLoadsInLinearTime`, 16M chars) must set the new limit explicitly. Do not raise the default to make them pass.

---

### Task 1: `scalarCodePointLimit` setting, enforced in StreamReader

**Files:**
- Modify: `src/main/java/org/snakeyaml/engine/v2/api/LoadSettingsBuilder.java` (field near line 53, default near line 81, setter after `setCodePointLimit` ~line 278, `build()` ~line 319)
- Modify: `src/main/java/org/snakeyaml/engine/v2/api/LoadSettings.java` (field, constructor parameter after `codePointLimit`, getter after `getCodePointLimit`)
- Modify: `src/main/java/org/snakeyaml/engine/v2/scanner/StreamReader.java`
- Modify: `src/main/java/org/snakeyaml/engine/v2/scanner/ScannerImpl.java`: `scanFlowScalar` (~1853), `scanPlain` (~2008), and the block scalar scan called from `fetchBlockScalar` (~974)
- Create: `src/test/java/org/snakeyaml/engine/usecases/untrusted/ScalarSizeLimitTest.java`
- Modify: `src/test/java/org/snakeyaml/engine/v2/scanner/StreamReaderWindowTest.java` (`longTokenLoadsInLinearTime`: add `.setScalarCodePointLimit(Integer.MAX_VALUE)`)
- Modify: `src/changes/changes.xml` (new `<action dev="asomov" type="add">` in the 3.3-SNAPSHOT release)

**Interfaces:**
- Produces: `LoadSettingsBuilder setScalarCodePointLimit(int scalarCodePointLimit)`. The javadoc says it counts source code points, applies to each scalar, defaults to 64 KB, and protects against malicious documents.
- Produces: `int LoadSettings.getScalarCodePointLimit()`.
- Produces (public, on `StreamReader`): `void startScalar()` records `scalarStart = index`. `void endScalar(int endIndex)` clears the state, then throws if `endIndex - start > scalarCodePointLimit`. It is called on the normal path just before the token is built. `void clearScalar()` sets `scalarStart = -1` and never throws; it is called from `finally`.
- Produces (package-private, for tests): `int windowCapacity()` returns `codePointsWindow.length`.

- [ ] **Step 1: Write the failing tests** in `ScalarSizeLimitTest`. Each case loads with `Load` built from `LoadSettings.builder().setScalarCodePointLimit(100).build()`, unless noted otherwise.

```java
@Test void defaultIs64K()          // assertEquals(64 * 1024, LoadSettings.builder().build().getScalarCodePointLimit())
@Test void plainAtLimitLoads()     // "a".repeat(100) -> loads, length 100
@Test void plainOverLimitFails()   // "a".repeat(101) -> YamlEngineException, message equals
                                   //   "The incoming YAML scalar exceeds the limit: 100 code points."
@Test void doubleQuotedCountsQuotes()   // "\"" + "a".repeat(98) + "\"" loads; 99 a's fails
@Test void singleQuotedOverLimitFails() // "'" + "a".repeat(200) + "'" fails
@Test void manySmallChunksFail()        // "\"" + "a ".repeat(100) + "\"" fails (multi-chunk)
@Test void multiLinePlainFails()        // "k: " + "word\n  ".repeat(30) fails
@Test void literalBlockFails()          // "|\n" + "  line\n".repeat(30) fails
@Test void foldedBlockFails()           // ">\n" + "  line\n".repeat(30) fails
@Test void longExplicitKeyFails()       // "? " + "k".repeat(200) + "\n: v" fails
@Test void manyScalarsUnderLimitLoad()  // 1000 entries "kN: " + "v".repeat(90) -> loads, map size 1000
@Test void hugeStreamedScalarFailsEarly() // setScalarCodePointLimit(64 * 1024), setCodePointLimit(Integer.MAX_VALUE);
                                          // a Reader yielding 'a' for 100_000_000 chars (no String in memory);
                                          // assertTimeoutPreemptively(1s) + assertThrows
@Test void readerStateResetAfterFailure() // after one failing load, the same Load instance loads "ok: 1"
@Test void trailingSpaceNotCounted()      // "k: " + "a".repeat(100) + "   # c\n" loads
```

Add to `StreamReaderWindowTest`:

```java
@Test
void windowBoundedByScalarLimit() {
  LoadSettings s = LoadSettings.builder().setScalarCodePointLimit(1000).setBufferSize(16).build();
  StreamReader reader = new StreamReader(s, new StringReader("a".repeat(100_000)));
  reader.startScalar();
  int i = 0;
  try {
    while (true) { reader.peek(i++); } // one read per call, like the scanner
  } catch (YamlEngineException e) {
    assertEquals("The incoming YAML scalar exceeds the limit: 1000 code points.", e.getMessage());
  }
  assertTrue(reader.windowCapacity() <= 1000 + StreamReader.LOOKAHEAD_SLACK + 16 + 2,
      "capacity " + reader.windowCapacity());
}
```

- [ ] **Step 2: Run the tests and check that they fail**

Run: `./mvnw test -Dtest='ScalarSizeLimitTest,StreamReaderWindowTest'`
Expected: compile errors (`setScalarCodePointLimit`, `startScalar`, `windowCapacity` are not defined).

- [ ] **Step 3: Add the setting** to `LoadSettingsBuilder` / `LoadSettings`, with the name, default, and javadoc from Global Constraints and Interfaces.

- [ ] **Step 4: Enforce it in `StreamReader`**

- New fields: `private final int scalarCodePointLimit;` (from settings) and `private int scalarStart = -1;` (an absolute `index`).
- In `ensureEnoughData(size)`, inside the existing `if (!eof && pointer + size >= dataLength)` block and before `update()`: if `scalarStart >= 0 && (long) index - scalarStart + size > (long) scalarCodePointLimit + LOOKAHEAD_SLACK`, throw with the exact message. The slack lets the scanner peek at the whitespace and terminator after a scalar of exactly `limit`.
- Add `startScalar()`, `endScalar(int)`, `clearScalar()`, and `windowCapacity()` as specified in Interfaces.

- [ ] **Step 5: Mark scalar boundaries in `ScannerImpl`**

In `scanFlowScalar`, `scanPlain`, and the block scalar scan method: call `reader.startScalar()` as the first statement (for flow scalars, before the opening quote is consumed, so the quotes count). Wrap the rest of the body in `try { … } finally { reader.clearScalar(); }`, and call `reader.endScalar(end)` just before the token is created. `end` is:
- flow scalars: `reader.getIndex()` after the closing quote;
- block scalars: `reader.getIndex()` at the end of the scan;
- `scanPlain`: a local `int end` set to `reader.getIndex()` right after each `chunks.append(reader.prefixForward(length))`, so trailing spaces and line breaks are not counted.

- [ ] **Step 6: Run the tests and check that they pass**

Run: `./mvnw test -Dtest='ScalarSizeLimitTest,StreamReaderWindowTest,CodePointLimitStreamingTest,DocumentSizeLimitTest'`
Expected: all PASS.

- [ ] **Step 7: Run the full build and fix existing tests that need large scalars**

Run: `./mvnw clean verify`
Expected: BUILD SUCCESS. If a test fails with "exceeds the limit: 65536", add `.setScalarCodePointLimit(Integer.MAX_VALUE)` to that test's settings. Do not change the default. List those tests in the commit message.

- [ ] **Step 8: Add a changes.xml entry and commit**

The entry text: "Add LoadSettings.scalarCodePointLimit (default 64 KB) to reject huge scalars from untrusted input. Use setScalarCodePointLimit() to allow larger scalars."

```bash
git add -A src/main src/test src/changes/changes.xml
git commit -m "Limit the size of a single scalar (scalarCodePointLimit, default 64K)"
```

---

### Task 2: Cap window growth by `codePointLimit` for non-scalar tokens

Comments, long runs of whitespace, anchors, and tags are not scalars, so after Task 1 the window can still grow up to ~2x `codePointLimit` (the doubling at `StreamReader.java:289-290` is capped only at `Integer.MAX_VALUE - 8`).

**Files:**
- Modify: `src/main/java/org/snakeyaml/engine/v2/scanner/StreamReader.java` (constructor, `prepareWindowFor`)
- Test: `src/test/java/org/snakeyaml/engine/v2/scanner/StreamReaderWindowTest.java`

**Interfaces:**
- Consumes: `windowCapacity()` from Task 1.
- Produces: `private final int maxWindowCapacity = (int) Math.min(Integer.MAX_VALUE - 8, (long) codePointLimit + LOOKAHEAD_SLACK + buffer.length + 1)`.

- [ ] **Step 1: Write the failing test** `windowDoesNotOutgrowCodePointLimit`: settings `codePointLimit=1000`, `bufferSize=16`, input `"a".repeat(10_000)`, no `startScalar()`. Loop `peek(i)` for `i` in `[0, 1000 + LOOKAHEAD_SLACK)` and assert `'a'` each time. Then assert `windowCapacity() <= 1000 + LOOKAHEAD_SLACK + 16 + 2` (it is 2176 today), and assert `peek(1000 + LOOKAHEAD_SLACK + 1)` throws `YamlEngineException`.

- [ ] **Step 2: Run it and check that it fails:** `./mvnw test -Dtest=StreamReaderWindowTest#windowDoesNotOutgrowCodePointLimit`. Expected failure: "capacity 2176".

- [ ] **Step 3: Implement:** in `prepareWindowFor`, use `Math.min(maxWindowCapacity, Math.max((long) needed, 2L * codePointsWindow.length))`, and throw `IllegalStateException` if `needed > maxWindowCapacity` (a broken invariant: `ensureEnoughData` guarantees `needed <= limit + SLACK + buffer.length`).

- [ ] **Step 4: Run the tests and check that they pass:** `./mvnw clean verify`, expecting BUILD SUCCESS. `longTokenLoadsInLinearTime` must still finish in under 5s.

- [ ] **Step 5: Commit:** `git commit -am "StreamReader: cap codePointsWindow growth by codePointLimit"`
