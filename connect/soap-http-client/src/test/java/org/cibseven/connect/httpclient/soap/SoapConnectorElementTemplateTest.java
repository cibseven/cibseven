/*
 * Copyright CIB software GmbH and/or licensed to CIB software GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. CIB software licenses this file to you under the Apache License,
 * Version 2.0; you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.cibseven.connect.httpclient.soap;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * A modeler's template chooser that groups templates by their category lists this template with
 * the other templates of CIB seven, under "CIB seven".
 */
public class SoapConnectorElementTemplateTest {

  @Test
  public void theTemplateIsInTheCibSevenCategory() throws IOException {
    try (InputStream in = SoapConnectorElementTemplateTest.class
        .getResourceAsStream("/element-templates/cibseven-soap-connector.json")) {
      assertThat(in).as("the template on the classpath").isNotNull();
      String template = new String(in.readAllBytes(), StandardCharsets.UTF_8);

      assertThat(template).containsPattern(
          "\"category\"\\s*:\\s*\\{\\s*\"id\"\\s*:\\s*\"cibseven\"\\s*,\\s*\"name\"\\s*:\\s*\"CIB seven\"\\s*\\}");
    }
  }
}
