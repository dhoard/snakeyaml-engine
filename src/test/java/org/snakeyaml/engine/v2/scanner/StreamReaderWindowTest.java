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
package org.snakeyaml.engine.v2.scanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.SizeLimiter;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * The code point window of StreamReader must grow without copying the whole window on every read.
 */
class StreamReaderWindowTest {

  @Test
  void longTokenLoadsInLinearTime() {
    String yaml = "\"" + "A".repeat(16_000_000) + "\"";
    Load load = new Load(LoadSettings.builder().setCodePointLimit(Integer.MAX_VALUE)
        .setSizeLimiter(SizeLimiter.unlimited()).build());
    Object result = assertTimeoutPreemptively(Duration.ofSeconds(5),
        () -> load.loadFromReader(new StringReader(yaml)));
    assertEquals(16_000_000, ((String) result).length());
  }

  @Test
  void peekAcrossManyUpdatesIsCorrect() {
    String data = "0123456789".repeat(10_000);
    StreamReader reader =
        new StreamReader(LoadSettings.builder().setBufferSize(16).build(), new StringReader(data));
    // peek one step further at a time, like the scanner does (one read per call)
    for (int i = 0; i < 100_000; i++) {
      assertEquals('0' + i % 10, reader.peek(i), "at " + i);
    }
    reader.forward(50_000);
    assertEquals('0', reader.peek());
    assertEquals('5', reader.peek(49_995));
  }

  @Test
  void windowBoundedByScalarLimit() {
    LoadSettings settings = LoadSettings.builder()
        .setSizeLimiter(SizeLimiter.defaults().withScalarLimit(1000)).setBufferSize(16).build();
    StreamReader reader = new StreamReader(settings, new StringReader("a".repeat(100_000)));
    reader.startToken(LimitedToken.SCALAR);
    YamlEngineException e = assertThrows(YamlEngineException.class, () -> {
      // one read per call, like the scanner
      for (int i = 0; i < 100_000; i++) {
        reader.peek(i);
      }
    });
    assertEquals("The incoming YAML scalar exceeds the limit: 1000 code points.", e.getMessage());
    assertTrue(reader.windowCapacity() <= 1000 + StreamReader.LOOKAHEAD_SLACK + 16 + 2,
        "capacity " + reader.windowCapacity());
  }

  @Test
  void windowBoundedByCommentLimit() {
    LoadSettings settings = LoadSettings.builder()
        .setSizeLimiter(SizeLimiter.defaults().withCommentLimit(1000)).setBufferSize(16).build();
    StreamReader reader = new StreamReader(settings, new StringReader("#".repeat(100_000)));
    reader.startToken(LimitedToken.COMMENT);
    YamlEngineException e = assertThrows(YamlEngineException.class, () -> {
      for (int i = 0; i < 100_000; i++) {
        reader.peek(i);
      }
    });
    assertEquals("The incoming YAML comment exceeds the limit: 1000 code points.", e.getMessage());
    assertTrue(reader.windowCapacity() <= 1000 + StreamReader.LOOKAHEAD_SLACK + 16 + 2,
        "capacity " + reader.windowCapacity());
  }

  @Test
  void endTokenChecksTheLimitAndClears() {
    LoadSettings settings =
        LoadSettings.builder().setSizeLimiter(SizeLimiter.defaults().withAnchorLimit(3)).build();
    StreamReader reader = new StreamReader(settings, "abcdef");
    reader.startToken(LimitedToken.ALIAS);
    assertTrue(reader.isTokenOpen());
    reader.forward(4);
    YamlEngineException e =
        assertThrows(YamlEngineException.class, () -> reader.endToken(reader.getIndex()));
    assertEquals("The incoming YAML alias exceeds the limit: 3 code points.", e.getMessage());
    assertFalse(reader.isTokenOpen());
  }

  @Test
  void windowDoesNotOutgrowCodePointLimit() {
    int limit = 1000;
    LoadSettings settings =
        LoadSettings.builder().setCodePointLimit(limit).setBufferSize(16).build();
    StreamReader reader = new StreamReader(settings, new StringReader("a".repeat(10_000)));
    // no scalar: only the document limit applies; one read per peek call
    for (int i = 0; i < limit + StreamReader.LOOKAHEAD_SLACK; i++) {
      assertEquals('a', reader.peek(i), "at " + i);
    }
    assertTrue(reader.windowCapacity() <= limit + StreamReader.LOOKAHEAD_SLACK + 16 + 2,
        "capacity " + reader.windowCapacity());
    // the limit is checked when more data has to be read (the rest of the last buffer is allowed)
    assertThrows(YamlEngineException.class, () -> {
      for (int i = limit + StreamReader.LOOKAHEAD_SLACK; i < 10_000; i++) {
        reader.peek(i);
      }
    });
  }

  @Test
  void errorSnippetAfterManyUpdates() {
    String yaml = "a: " + "b".repeat(10_000) + "\n- x\n";
    Load load = new Load(LoadSettings.builder().setBufferSize(16).build());
    MarkedYamlEngineException e = assertThrows(MarkedYamlEngineException.class,
        () -> load.loadFromReader(new StringReader(yaml)));
    assertTrue(e.getMessage().contains("- x"), e.getMessage());
  }
}
