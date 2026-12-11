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
package org.cibseven.connect.ai.agent.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Both AI templates offer the model settings in a group of their own, last, so the fields a
 * process developer fills most stay where they were. Each setting is a connector input with no
 * default value: a modeler writes an empty field as an input without a value, and nothing is sent.
 * Each field has a pattern, so the modeler shows a value the connector would refuse while it is
 * typed; the deployment refuses it as well.
 */
public class ElementTemplateModelSettingsTest {

  private static final List<String> TEMPLATES =
      List.of("cibseven-ai-agent.json", "cibseven-ai-agent-adhoc.json");

  private static final List<String> SETTINGS = List.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS,
      AgentConnector.PARAM_NAME_TIMEOUT, AgentConnector.PARAM_NAME_TEMPERATURE);

  private static JsonNode read(String file) throws IOException {
    try (InputStream in = ElementTemplateModelSettingsTest.class
        .getResourceAsStream("/element-templates/" + file)) {
      assertThat(in).as(file + " on the classpath").isNotNull();
      return new ObjectMapper().readTree(in);
    }
  }

  /** The properties of the connector's scope, in the template's order. */
  private static List<JsonNode> connectorFields(JsonNode template) {
    List<JsonNode> fields = new ArrayList<>();
    template.path("scopes").forEach(scope -> {
      if ("camunda:Connector".equals(scope.path("type").asText())) {
        scope.path("properties").forEach(fields::add);
      }
    });
    return fields;
  }

  private static String inputName(JsonNode field) {
    JsonNode binding = field.path("binding");
    return "camunda:inputParameter".equals(binding.path("type").asText())
        ? binding.path("name").asText() : null;
  }

  @Test
  public void theModelSettingsGroupIsLast() throws IOException {
    for (String file : TEMPLATES) {
      JsonNode groups = read(file).path("groups");
      JsonNode last = groups.get(groups.size() - 1);
      assertThat(last.path("id").asText()).as(file).isEqualTo("model");
      assertThat(last.path("label").asText()).as(file).isEqualTo("Model settings");
    }
  }

  @Test
  public void eachSettingIsAnEmptyConnectorInputOfThatGroup() throws IOException {
    for (String file : TEMPLATES) {
      List<JsonNode> fields = connectorFields(read(file));
      for (String setting : SETTINGS) {
        JsonNode field = fields.stream().filter(f -> setting.equals(inputName(f))).findFirst()
            .orElse(null);
        assertThat(field).as(file + ": the input " + setting).isNotNull();
        assertThat(field.path("group").asText()).as(file + ": " + setting).isEqualTo("model");
        assertThat(field.path("type").asText()).as(file + ": " + setting).isEqualTo("String");
        assertThat(field.has("value")).as(file + ": " + setting + " has no default value").isFalse();
        assertThat(field.path("description").asText()).as(file + ": " + setting)
            .isNotBlank()
            .hasSizeLessThanOrEqualTo(ElementTemplateTextTest.MAX_DESCRIPTION);
      }
    }
  }

  /**
   * As the modeler applies a pattern: JavaScript's RegExp.test, which finds a match anywhere and
   * whose \s is Unicode. Empty, an expression, or a literal the connector takes, white space
   * around it allowed; anything else is shown as wrong while it is typed.
   */
  @Test
  public void eachSettingHasAPatternOfWhatTheConnectorTakes() throws IOException {
    Map<String, List<String>> accepted = new LinkedHashMap<>();
    accepted.put(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS,
        Arrays.asList("", " ", "  1600 ", "1600.0", "800", "\u00a0800\u00a0", "${tokens}",
            "#{x}"));
    accepted.put(AgentConnector.PARAM_NAME_TEMPERATURE,
        Arrays.asList("", "0.7", "0", ".5", " 1 ", "${temperature}", "#{x}"));
    accepted.put(AgentConnector.PARAM_NAME_TIMEOUT,
        Arrays.asList("", "PT30S", "PT1M30S", "PT2M", "P1D", "pt90s", "PT0.5S", " PT90S ",
            "${timeout}", "#{x}"));
    Map<String, List<String>> refused = new LinkedHashMap<>();
    refused.put(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS,
        Arrays.asList("abc", "0", "-1", "1.5", "0.0", "800 tokens"));
    refused.put(AgentConnector.PARAM_NAME_TEMPERATURE, Arrays.asList("abc", "-1", "0,7", "warm"));
    refused.put(AgentConnector.PARAM_NAME_TIMEOUT,
        Arrays.asList("abc", "30s", "30", "PT0S", "P0D", "PT", "P1DT", "-PT30S", "PT30S x"));

    for (String file : TEMPLATES) {
      List<JsonNode> fields = connectorFields(read(file));
      for (String setting : SETTINGS) {
        JsonNode field = fields.stream().filter(f -> setting.equals(inputName(f))).findFirst()
            .orElseThrow();
        JsonNode pattern = field.path("constraints").path("pattern");
        assertThat(pattern.path("message").asText()).as(file + ": " + setting).isNotBlank();
        Pattern compiled = Pattern.compile(pattern.path("value").asText(),
            Pattern.UNICODE_CHARACTER_CLASS);
        for (String value : accepted.get(setting)) {
          assertThat(compiled.matcher(value).find()).as(file + ": " + setting + " '" + value + "'")
              .isTrue();
        }
        for (String value : refused.get(setting)) {
          assertThat(compiled.matcher(value).find()).as(file + ": " + setting + " '" + value + "'")
              .isFalse();
        }
      }
    }
  }

  @Test
  public void theSettingsComeAfterEveryOtherInput() throws IOException {
    for (String file : TEMPLATES) {
      List<String> inputs = new ArrayList<>();
      for (JsonNode field : connectorFields(read(file))) {
        String name = inputName(field);
        if (name != null) {
          inputs.add(name);
        }
      }
      assertThat(inputs.subList(inputs.size() - SETTINGS.size(), inputs.size())).as(file)
          .containsExactlyElementsOf(SETTINGS);
    }
  }
}
