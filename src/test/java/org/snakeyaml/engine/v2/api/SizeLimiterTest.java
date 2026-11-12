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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SizeLimiterTest {

  @Test
  void defaults() {
    SizeLimiter limiter = LoadSettings.builder().build().getSizeLimiter();
    assertEquals(SizeLimiter.defaults(), limiter);
    assertEquals(64 * 1024, limiter.getScalarLimit());
    assertEquals(64 * 1024, limiter.getCommentLimit());
    assertEquals(512, limiter.getTagLimit());
    assertEquals(512, limiter.getAnchorLimit());
  }

  @Test
  void withersCopy() {
    SizeLimiter defaults = SizeLimiter.defaults();
    SizeLimiter changed = defaults.withTagLimit(10);
    assertEquals(10, changed.getTagLimit());
    assertEquals(512, defaults.getTagLimit());
    assertEquals(defaults.getScalarLimit(), changed.getScalarLimit());
    assertNotEquals(defaults, changed);
    assertEquals(7, defaults.withScalarLimit(7).getScalarLimit());
    assertEquals(8, defaults.withCommentLimit(8).getCommentLimit());
    assertEquals(9, defaults.withAnchorLimit(9).getAnchorLimit());
  }

  @Test
  void unlimited() {
    SizeLimiter limiter = SizeLimiter.unlimited();
    assertEquals(Integer.MAX_VALUE, limiter.getScalarLimit());
    assertEquals(Integer.MAX_VALUE, limiter.getCommentLimit());
    assertEquals(Integer.MAX_VALUE, limiter.getTagLimit());
    assertEquals(Integer.MAX_VALUE, limiter.getAnchorLimit());
  }

  @Test
  void rejectsNonPositive() {
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
        () -> SizeLimiter.defaults().withAnchorLimit(0));
    assertEquals("anchorLimit must be positive: 0", e.getMessage());
    assertThrows(IllegalArgumentException.class, () -> SizeLimiter.defaults().withScalarLimit(-1));
  }

  @Test
  void rejectsNull() {
    LoadSettingsBuilder builder = LoadSettings.builder();
    assertThrows(NullPointerException.class, () -> builder.setSizeLimiter(null));
  }

  @Test
  void settingIsApplied() {
    SizeLimiter limiter = SizeLimiter.defaults().withCommentLimit(5);
    assertEquals(limiter, LoadSettings.builder().setSizeLimiter(limiter).build().getSizeLimiter());
  }
}
