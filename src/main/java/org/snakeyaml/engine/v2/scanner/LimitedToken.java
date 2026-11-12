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

import org.snakeyaml.engine.v2.api.SizeLimiter;

/**
 * The kinds of tokens which size is limited by {@link SizeLimiter}
 */
enum LimitedToken {
  SCALAR("scalar"), COMMENT("comment"), TAG("tag"), ANCHOR("anchor"), ALIAS("alias");

  private final String label;

  LimitedToken(String label) {
    this.label = label;
  }

  /**
   * @param limiter - the configured limits
   * @return the max code points for this kind of token
   */
  int limit(SizeLimiter limiter) {
    switch (this) {
      case SCALAR:
        return limiter.getScalarLimit();
      case COMMENT:
        return limiter.getCommentLimit();
      case TAG:
        return limiter.getTagLimit();
      default: // anchor and alias share the name grammar
        return limiter.getAnchorLimit();
    }
  }

  /**
   * @return the name used in the error message
   */
  String label() {
    return label;
  }
}
