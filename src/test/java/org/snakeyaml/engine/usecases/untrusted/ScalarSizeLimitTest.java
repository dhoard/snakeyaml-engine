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

import java.io.FilterReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.SizeLimiter;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * A single huge scalar may indicate a malicious document. The size of every scalar is limited
 * separately from the size of the document.
 */
class ScalarSizeLimitTest {

  private static final int LIMIT = 100;
  private static final String MESSAGE =
      "The incoming YAML scalar exceeds the limit: " + LIMIT + " code points.";

  private final Load load = new Load(
      LoadSettings.builder().setSizeLimiter(SizeLimiter.defaults().withScalarLimit(LIMIT)).build());

  private void assertFails(String yaml) {
    YamlEngineException e =
        assertThrows(YamlEngineException.class, () -> load.loadFromString(yaml));
    assertEquals(MESSAGE, e.getMessage());
  }

  @Test
  void defaultIs64K() {
    assertEquals(64 * 1024, LoadSettings.builder().build().getSizeLimiter().getScalarLimit());
  }

  @Test
  void plainAtLimitLoads() {
    assertEquals("a".repeat(LIMIT), load.loadFromString("a".repeat(LIMIT)));
  }

  @Test
  void plainOverLimitFails() {
    assertFails("a".repeat(LIMIT + 1));
  }

  @Test
  void doubleQuotedCountsQuotes() {
    assertEquals("a".repeat(LIMIT - 2), load.loadFromString("\"" + "a".repeat(LIMIT - 2) + "\""));
    assertFails("\"" + "a".repeat(LIMIT - 1) + "\"");
  }

  @Test
  void singleQuotedOverLimitFails() {
    assertFails("'" + "a".repeat(200) + "'");
  }

  @Test
  void manySmallChunksFail() {
    assertFails("\"" + "a ".repeat(100) + "\"");
  }

  @Test
  void multiLinePlainFails() {
    assertFails("k: " + "word\n  ".repeat(30));
  }

  @Test
  void literalBlockFails() {
    assertFails("|\n" + "  line\n".repeat(30));
  }

  @Test
  void foldedBlockFails() {
    assertFails(">\n" + "  line\n".repeat(30));
  }

  @Test
  void longExplicitKeyFails() {
    assertFails("? " + "k".repeat(200) + "\n: v");
  }

  @Test
  void manyScalarsUnderLimitLoad() {
    StringBuilder yaml = new StringBuilder();
    for (int i = 0; i < 1000; i++) {
      yaml.append("k").append(i).append(": ").append("v".repeat(90)).append('\n');
    }
    Map<?, ?> map = (Map<?, ?>) load.loadFromString(yaml.toString());
    assertEquals(1000, map.size());
  }

  @Test
  void trailingSpaceNotCounted() {
    Map<?, ?> map = (Map<?, ?>) load.loadFromString("k: " + "a".repeat(LIMIT) + "   # c\n");
    assertEquals("a".repeat(LIMIT), map.get("k"));
  }

  @Test
  void longWhitespaceAfterShortPlainLoads() {
    // the whitespace after a plain scalar is consumed while scanning it, but does not belong to it
    Load defaults = new Load(LoadSettings.builder().build());
    Map<?, ?> map = (Map<?, ?>) defaults.loadFromString("k: a" + " ".repeat(100_000) + "\nn: b\n");
    assertEquals("a", map.get("k"));
    assertEquals("b", map.get("n"));
  }

  @Test
  void hugeStreamedScalarFailsEarly() {
    Load strict = new Load(
        LoadSettings.builder().setSizeLimiter(SizeLimiter.defaults().withScalarLimit(64 * 1024))
            .setCodePointLimit(Integer.MAX_VALUE).build());
    CodePointLimitStreamingTest.CountingReader reader =
        new CodePointLimitStreamingTest.CountingReader("k: ", 'a', 100_000_000L, "\n");
    YamlEngineException e = assertTimeoutPreemptively(Duration.ofSeconds(1),
        () -> assertThrows(YamlEngineException.class, () -> strict.loadFromReader(reader)));
    assertEquals("The incoming YAML scalar exceeds the limit: 65536 code points.", e.getMessage());
  }

  @Test
  void readerStateResetAfterFailure() {
    assertFails("a".repeat(LIMIT + 1));
    assertEquals(Map.of("ok", 1), load.loadFromString("ok: 1"));
  }

  @Test
  void longWhitespaceAfterShortPlainLoadsFromSlowReader() {
    // the reader delivers one char per read: the char after the whitespace is never pre-buffered
    String yaml = "k: a" + " ".repeat(5000) + "\nn: b\n";
    Reader slow = new FilterReader(new StringReader(yaml)) {
      @Override
      public int read(char[] cbuf, int off, int len) throws IOException {
        return super.read(cbuf, off, Math.min(len, 1));
      }
    };
    Map<?, ?> map = (Map<?, ?>) load.loadFromReader(slow);
    assertEquals("a", map.get("k"));
    assertEquals("b", map.get("n"));
  }
}
