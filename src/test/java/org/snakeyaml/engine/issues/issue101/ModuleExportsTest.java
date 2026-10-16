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
package org.snakeyaml.engine.issues.issue101;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Issue 101: api.lowlevel (Compose, Parse, Present, Serialize) must be exported so it can be used
 * from named modules. Every package of the module is exported unless it is listed as internal.
 */
@Tag("fast")
class ModuleExportsTest {

  private static final Set<String> INTERNAL =
      Set.of("org.snakeyaml.engine.external.com.google.gdata.util.common.base");

  /**
   * Read the module from the compiled classes on disk: the tests may run on the classpath (unnamed
   * module). ModuleFinder scans the directory, so packages() lists all packages, not only the ones
   * named in module-info.
   */
  private static ModuleDescriptor descriptor() {
    Path classes = Path.of("target", "classes");
    assertTrue(Files.exists(classes.resolve("module-info.class")),
        "compiled module-info.class not found in " + classes.toAbsolutePath());
    return ModuleFinder.of(classes).find("org.snakeyaml.engine").orElseThrow().descriptor();
  }

  private static Set<String> exported(ModuleDescriptor d) {
    return d.exports().stream().filter(e -> !e.isQualified()).map(ModuleDescriptor.Exports::source)
        .collect(Collectors.toSet());
  }

  @Test
  void lowLevelApiIsExported() {
    ModuleDescriptor d = descriptor();
    assertEquals("org.snakeyaml.engine", d.name());
    assertTrue(exported(d).contains("org.snakeyaml.engine.v2.api.lowlevel"));
  }

  @Test
  void everyNonInternalPackageIsExported() {
    ModuleDescriptor d = descriptor();
    Set<String> expected = new TreeSet<>(d.packages());
    expected.removeAll(INTERNAL);
    assertEquals(expected, new TreeSet<>(exported(d)));
  }
}
