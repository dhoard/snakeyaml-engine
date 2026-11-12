/*
 * Copyright (c) 2018, SnakeYAML
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except
 * in compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License
 * is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express
 * or implied. See the License for the specific language governing permissions and limitations under
 * the License.
 */
package org.snakeyaml.engine.usecases.untrusted;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.SizeLimiter;
import org.snakeyaml.engine.v2.api.lowlevel.Parse;
import org.snakeyaml.engine.v2.events.Event;
import org.snakeyaml.engine.v2.events.ScalarEvent;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * Comments, tags, directives, anchors and aliases are limited by SizeLimiter like scalars.
 */
class TokenSizeLimitTest {

  private static final int LIMIT = 100;
  private static final SizeLimiter LIMITER = SizeLimiter.defaults().withScalarLimit(1000)
      .withCommentLimit(LIMIT).withTagLimit(LIMIT).withAnchorLimit(LIMIT);

  private final Load load = new Load(LoadSettings.builder().setSizeLimiter(LIMITER).build());

  private static void assertFails(Load load, String yaml, String kind) {
    YamlEngineException e =
        assertThrows(YamlEngineException.class, () -> load.loadFromString(yaml));
    assertEquals("The incoming YAML " + kind + " exceeds the limit: " + LIMIT + " code points.",
        e.getMessage());
  }

  private void assertFails(String yaml, String kind) {
    assertFails(load, yaml, kind);
  }

  // comments

  @Test
  void commentAtLimitLoads() {
    // '#' counts
    assertEquals(Map.of("k", "v"), load.loadFromString("k: v #" + "c".repeat(LIMIT - 1)));
  }

  @Test
  void commentOverLimitFails() {
    assertFails("k: v #" + "c".repeat(LIMIT), "comment");
  }

  @Test
  void blockCommentOverLimitFails() {
    assertFails("#" + "c".repeat(LIMIT) + "\nk: v", "comment");
  }

  @Test
  void commentOverLimitFailsWithParseComments() {
    Load withComments =
        new Load(LoadSettings.builder().setSizeLimiter(LIMITER).setParseComments(true).build());
    assertFails(withComments, "k: v #" + "c".repeat(LIMIT), "comment");
  }

  @Test
  void commentInBlockScalarHeaderCountsTowardScalar() {
    // the comment is longer than the comment limit, the whole block scalar is under the scalar
    // limit
    assertEquals("x\n", load.loadFromString("|  #" + "c".repeat(150) + "\n  x\n"));
  }

  @Test
  void hugeStreamedCommentFailsEarly() {
    Load strict = new Load(LoadSettings.builder().setCodePointLimit(Integer.MAX_VALUE).build());
    CodePointLimitStreamingTest.CountingReader reader =
        new CodePointLimitStreamingTest.CountingReader("#", 'c', 100_000_000L, "\n");
    YamlEngineException e = assertTimeoutPreemptively(Duration.ofSeconds(1),
        () -> assertThrows(YamlEngineException.class, () -> strict.loadFromReader(reader)));
    assertEquals("The incoming YAML comment exceeds the limit: 65536 code points.", e.getMessage());
  }

  // anchors and aliases

  @Test
  void anchorAndAliasAtLimitLoad() {
    // '&' and '*' count
    String name = "a".repeat(LIMIT - 1);
    assertEquals(List.of("v", "v"), load.loadFromString("- &" + name + " v\n- *" + name));
  }

  @Test
  void anchorOverLimitFails() {
    assertFails("&" + "a".repeat(LIMIT) + " v", "anchor");
  }

  @Test
  void aliasOverLimitFails() {
    assertFails("- &a v\n- *" + "a".repeat(LIMIT), "alias");
  }

  @Test
  void readerStateResetAfterAnchorFailure() {
    assertFails("&" + "a".repeat(LIMIT) + " v", "anchor");
    assertEquals(Map.of("ok", 1), load.loadFromString("ok: 1"));
  }

  // tags and directives

  private static String parsedScalarTag(String yaml) {
    Parse parse = new Parse(LoadSettings.builder().setSizeLimiter(LIMITER).build());
    for (Event event : parse.parseString(yaml)) {
      if (event instanceof ScalarEvent) {
        return ((ScalarEvent) event).getTag().orElse(null);
      }
    }
    return null;
  }

  @Test
  void shorthandTagAtLimitParses() {
    // '!' counts
    String tag = "!" + "t".repeat(LIMIT - 1);
    assertEquals(tag, parsedScalarTag(tag + " v"));
  }

  @Test
  void shorthandTagOverLimitFails() {
    assertFails("!" + "t".repeat(LIMIT) + " v", "tag");
  }

  @Test
  void verbatimTagOverLimitFails() {
    assertFails("!<" + "t".repeat(LIMIT) + "> v", "tag");
  }

  @Test
  void tagDirectivePrefixAtLimitParses() {
    String prefix = "tag:" + "p".repeat(LIMIT - 4);
    assertEquals(prefix + "x", parsedScalarTag("%TAG !e! " + prefix + "\n---\n!e!x v"));
  }

  @Test
  void tagDirectivePrefixOverLimitFails() {
    assertFails("%TAG !e! tag:" + "p".repeat(LIMIT) + "\n---\n!e!x v", "tag");
  }

  @Test
  void directiveNameOverLimitFails() {
    assertFails("%" + "D".repeat(LIMIT + 1) + "\n---\nv", "tag");
  }

  @Test
  void reservedDirectiveParametersLimitedAsComment() {
    assertFails("%FOO " + "p".repeat(LIMIT + 1) + "\n---\nv", "comment");
  }
}
