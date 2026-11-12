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
package org.snakeyaml.engine.v2.api;

import java.util.Objects;

/**
 * Immutable limits for the size of single tokens of the incoming YAML. A huge token may indicate a
 * malicious document, that is why every token is limited separately from the size of the whole
 * document (see {@link LoadSettingsBuilder#setCodePointLimit(int)}).
 * <p>
 * Every limit is the max number of code points of the token as it is written in the source,
 * including its indicators (quotes, '#', '&amp;', '*', '!'), escape sequences, line breaks and the
 * indentation of block scalars. The limits are enforced while reading, so a huge token fails before
 * it is fully buffered.
 * <p>
 * Use {@link #defaults()} and the {@code with*} methods to change a limit, or {@link #unlimited()}
 * for trusted input.
 */
public final class SizeLimiter {

  /**
   * Default max size of a scalar (plain, quoted or block; key or value)
   */
  public static final int DEFAULT_SCALAR_LIMIT = 64 * 1024;
  /**
   * Default max size of a comment
   */
  public static final int DEFAULT_COMMENT_LIMIT = 64 * 1024;
  /**
   * Default max size of a tag (also of a directive name and of the handle and the prefix of a %TAG
   * directive)
   */
  public static final int DEFAULT_TAG_LIMIT = 512;
  /**
   * Default max size of an anchor or an alias
   */
  public static final int DEFAULT_ANCHOR_LIMIT = 512;

  private static final SizeLimiter DEFAULTS = new SizeLimiter(DEFAULT_SCALAR_LIMIT,
      DEFAULT_COMMENT_LIMIT, DEFAULT_TAG_LIMIT, DEFAULT_ANCHOR_LIMIT);
  private static final SizeLimiter UNLIMITED =
      new SizeLimiter(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE);

  private final int scalarLimit;
  private final int commentLimit;
  private final int tagLimit;
  private final int anchorLimit;

  private SizeLimiter(int scalarLimit, int commentLimit, int tagLimit, int anchorLimit) {
    this.scalarLimit = positive("scalarLimit", scalarLimit);
    this.commentLimit = positive("commentLimit", commentLimit);
    this.tagLimit = positive("tagLimit", tagLimit);
    this.anchorLimit = positive("anchorLimit", anchorLimit);
  }

  private static int positive(String name, int value) {
    if (value < 1) {
      throw new IllegalArgumentException(name + " must be positive: " + value);
    }
    return value;
  }

  /**
   * @return the default limits, suitable for untrusted input
   */
  public static SizeLimiter defaults() {
    return DEFAULTS;
  }

  /**
   * @return no limits (only for trusted input)
   */
  public static SizeLimiter unlimited() {
    return UNLIMITED;
  }

  /**
   * @return max code points of a scalar (plain, quoted or block; key or value)
   */
  public int getScalarLimit() {
    return scalarLimit;
  }

  /**
   * @return max code points of a comment
   */
  public int getCommentLimit() {
    return commentLimit;
  }

  /**
   * @return max code points of a tag, of a directive name and of the handle and the prefix of a
   *         %TAG directive
   */
  public int getTagLimit() {
    return tagLimit;
  }

  /**
   * @return max code points of an anchor or an alias
   */
  public int getAnchorLimit() {
    return anchorLimit;
  }

  /**
   * @param scalarLimit - max code points of a scalar
   * @return a copy with the provided value
   */
  public SizeLimiter withScalarLimit(int scalarLimit) {
    return new SizeLimiter(scalarLimit, commentLimit, tagLimit, anchorLimit);
  }

  /**
   * @param commentLimit - max code points of a comment
   * @return a copy with the provided value
   */
  public SizeLimiter withCommentLimit(int commentLimit) {
    return new SizeLimiter(scalarLimit, commentLimit, tagLimit, anchorLimit);
  }

  /**
   * @param tagLimit - max code points of a tag
   * @return a copy with the provided value
   */
  public SizeLimiter withTagLimit(int tagLimit) {
    return new SizeLimiter(scalarLimit, commentLimit, tagLimit, anchorLimit);
  }

  /**
   * @param anchorLimit - max code points of an anchor or an alias
   * @return a copy with the provided value
   */
  public SizeLimiter withAnchorLimit(int anchorLimit) {
    return new SizeLimiter(scalarLimit, commentLimit, tagLimit, anchorLimit);
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof SizeLimiter)) {
      return false;
    }
    SizeLimiter that = (SizeLimiter) o;
    return scalarLimit == that.scalarLimit && commentLimit == that.commentLimit
        && tagLimit == that.tagLimit && anchorLimit == that.anchorLimit;
  }

  @Override
  public int hashCode() {
    return Objects.hash(scalarLimit, commentLimit, tagLimit, anchorLimit);
  }

  @Override
  public String toString() {
    return "SizeLimiter{scalar=" + scalarLimit + ", comment=" + commentLimit + ", tag=" + tagLimit
        + ", anchor=" + anchorLimit + "}";
  }
}
