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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.Reader;
import java.io.StringReader;
import java.util.Arrays;
import java.util.Iterator;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.SizeLimiter;
import org.snakeyaml.engine.v2.exceptions.YamlEngineException;

/**
 * The codePointLimit must be enforced while reading, not only between tokens. Otherwise a single
 * huge token (quoted or plain scalar, comment) is fully buffered before the limit is checked.
 */
class CodePointLimitStreamingTest {

  private static final int LIMIT = 100;
  // limit + reader slack + a few read buffers
  private static final long READ_BOUND = LIMIT + 1024 + 3 * 1024;

  /**
   * Streams prefix, then fillCount copies of fill, then suffix, without building it in memory.
   */
  static class CountingReader extends Reader {
    private final String prefix;
    private final char fill;
    private final String suffix;
    private final long total;
    private long position = 0;

    CountingReader(String prefix, char fill, long fillCount, String suffix) {
      this.prefix = prefix;
      this.fill = fill;
      this.suffix = suffix;
      this.total = prefix.length() + fillCount + suffix.length();
    }

    long charsRead() {
      return position;
    }

    @Override
    public int read(char[] buf, int off, int len) {
      if (position >= total) {
        return -1;
      }
      int n = 0;
      long fillEnd = total - suffix.length();
      while (n < len && position < total) {
        if (position < prefix.length()) {
          buf[off + n++] = prefix.charAt((int) position++);
        } else if (position < fillEnd) {
          int chunk = (int) Math.min(len - n, fillEnd - position);
          Arrays.fill(buf, off + n, off + n + chunk, fill);
          n += chunk;
          position += chunk;
        } else {
          buf[off + n++] = suffix.charAt((int) (position++ - fillEnd));
        }
      }
      return n;
    }

    @Override
    public void close() {}
  }

  private static Load load(int limit) {
    // only the document limit is tested here
    return new Load(LoadSettings.builder().setCodePointLimit(limit)
        .setSizeLimiter(SizeLimiter.unlimited()).build());
  }

  private static void assertLimitExceeded(int limit, CountingReader reader, long bound) {
    YamlEngineException e =
        assertThrows(YamlEngineException.class, () -> load(limit).loadFromReader(reader));
    assertEquals("The incoming YAML document exceeds the limit: " + limit + " code points.",
        e.getMessage());
    assertTrue(reader.charsRead() < bound,
        "Too much input was read before the limit fired: " + reader.charsRead());
  }

  @Test
  void unclosedDoubleQuotedFromReader() {
    assertLimitExceeded(LIMIT, new CountingReader("\"", 'A', 1_000_000, ""), READ_BOUND);
  }

  @Test
  void unclosedSingleQuotedFromReader() {
    assertLimitExceeded(LIMIT, new CountingReader("'", 'A', 1_000_000, ""), READ_BOUND);
  }

  @Test
  void closedDoubleQuotedFromReader() {
    assertLimitExceeded(LIMIT, new CountingReader("\"", 'A', 1_000_000, "\"\n"), READ_BOUND);
  }

  @Test
  void longPlainScalarFromReader() {
    assertLimitExceeded(LIMIT, new CountingReader("", 'A', 1_000_000, "\n"), READ_BOUND);
  }

  @Test
  void longCommentFromReader() {
    assertLimitExceeded(LIMIT, new CountingReader("# ", 'A', 1_000_000, "\nfoo\n"), READ_BOUND);
  }

  @Test
  void unclosedDoubleQuotedFromString() {
    String yaml = "\"" + "A".repeat(1_000_000);
    YamlEngineException e =
        assertThrows(YamlEngineException.class, () -> load(LIMIT).loadFromString(yaml));
    assertEquals("The incoming YAML document exceeds the limit: 100 code points.", e.getMessage());
  }

  @Test
  void defaultLimitStopsReadingEarly() {
    CountingReader reader = new CountingReader("\"", 'A', 10_000_000, "");
    Load load = new Load(LoadSettings.builder().setSizeLimiter(SizeLimiter.unlimited()).build());
    YamlEngineException e =
        assertThrows(YamlEngineException.class, () -> load.loadFromReader(reader));
    assertEquals("The incoming YAML document exceeds the limit: 3145728 code points.",
        e.getMessage());
    assertTrue(reader.charsRead() < 3 * 1024 * 1024 + 1024 + 3 * 1024,
        "Too much input was read before the limit fired: " + reader.charsRead());
  }

  @Test
  void maxIntLimitDoesNotOverflow() {
    String yaml = "\"" + "A".repeat(100_000) + "\"";
    Object result = load(Integer.MAX_VALUE).loadFromString(yaml);
    assertEquals(100_000, ((String) result).length());
  }

  @Test
  void exactLimitDocumentsWithTinyBuffer() {
    Load load1 = new Load(LoadSettings.builder().setCodePointLimit(8).setBufferSize(4).build());
    Iterator<Object> iter1 =
        load1.loadAllFromReader(new StringReader("---\nfoo\n---\nbarbar\n")).iterator();
    assertEquals("foo", iter1.next());
    assertEquals("barbar", iter1.next());
    assertFalse(iter1.hasNext());

    Load load2 = new Load(LoadSettings.builder().setCodePointLimit(7).setBufferSize(4).build());
    Iterator<Object> iter2 =
        load2.loadAllFromReader(new StringReader("foo\n...\n---\nbar\n")).iterator();
    assertEquals("foo", iter2.next());
    assertEquals("bar", iter2.next());
    assertFalse(iter2.hasNext());
  }
}
