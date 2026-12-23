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
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * A modeler writes the template's id and version into every element made from it and finds the
 * template again by both. When the fields of a template change, its version goes up, so a modeler
 * that knows both versions tells them apart and can offer the update.
 *
 * <p>This test keeps the bindings of each template's current version. A field added, removed or
 * bound elsewhere makes it fail until the version goes up and the list below is written for the
 * new version. Changes of texts, groups or the category keep the version.
 */
public class ElementTemplateVersionTest {

  private record Expected(String file, int version, List<String> bindings) {
  }

  private static final List<Expected> TEMPLATES = List.of(
      new Expected("cibseven-ai-agent.json", 5, List.of(
          "camunda:Connector/camunda:inputParameter:agentDescription",
          "camunda:Connector/camunda:inputParameter:agentName",
          "camunda:Connector/camunda:inputParameter:apiKey",
          "camunda:Connector/camunda:inputParameter:baseUrl",
          "camunda:Connector/camunda:inputParameter:chatMemoryMaxMessages",
          "camunda:Connector/camunda:inputParameter:contextVariables",
          "camunda:Connector/camunda:inputParameter:customHeaders",
          "camunda:Connector/camunda:inputParameter:documentDetailLevel",
          "camunda:Connector/camunda:inputParameter:documentMimeTypes",
          "camunda:Connector/camunda:inputParameter:documents",
          "camunda:Connector/camunda:inputParameter:embeddingDimension",
          "camunda:Connector/camunda:inputParameter:embeddingModelName",
          "camunda:Connector/camunda:inputParameter:instruction",
          "camunda:Connector/camunda:inputParameter:instructionMode",
          "camunda:Connector/camunda:inputParameter:maxOutputTokens",
          "camunda:Connector/camunda:inputParameter:maxRagResults",
          "camunda:Connector/camunda:inputParameter:mcpServers",
          "camunda:Connector/camunda:inputParameter:memoryId",
          "camunda:Connector/camunda:inputParameter:message",
          "camunda:Connector/camunda:inputParameter:minRagScore",
          "camunda:Connector/camunda:inputParameter:model",
          "camunda:Connector/camunda:inputParameter:onModelRefusal",
          "camunda:Connector/camunda:inputParameter:optionalContextVariables",
          "camunda:Connector/camunda:inputParameter:persistChatLog",
          "camunda:Connector/camunda:inputParameter:pgDatabase",
          "camunda:Connector/camunda:inputParameter:pgHost",
          "camunda:Connector/camunda:inputParameter:pgPassword",
          "camunda:Connector/camunda:inputParameter:pgPort",
          "camunda:Connector/camunda:inputParameter:pgTable",
          "camunda:Connector/camunda:inputParameter:pgUser",
          "camunda:Connector/camunda:inputParameter:reasoningEffort",
          "camunda:Connector/camunda:inputParameter:reasoningSummary",
          "camunda:Connector/camunda:inputParameter:responseSchema",
          "camunda:Connector/camunda:inputParameter:temperature",
          "camunda:Connector/camunda:inputParameter:timeout",
          "camunda:Connector/camunda:inputParameter:toolClasses",
          "camunda:Connector/camunda:inputParameter:useChatMemory",
          "camunda:Connector/camunda:outputParameter:${memoryId}",
          "camunda:Connector/camunda:outputParameter:${outputAiMeta}",
          "camunda:Connector/camunda:outputParameter:${outputJson}",
          "camunda:Connector/camunda:outputParameter:${output}",
          "camunda:Connector/property:connectorId",
          "camunda:property:cibseven.agent.invalidResponse",
          "camunda:property:cibseven.agent.modelRefusal")),
      new Expected("cibseven-ai-agent-adhoc.json", 4, List.of(
          "camunda:Connector/camunda:inputParameter:agentDescription",
          "camunda:Connector/camunda:inputParameter:agentName",
          "camunda:Connector/camunda:inputParameter:apiKey",
          "camunda:Connector/camunda:inputParameter:baseUrl",
          "camunda:Connector/camunda:inputParameter:chatMemoryMaxMessages",
          "camunda:Connector/camunda:inputParameter:contextVariables",
          "camunda:Connector/camunda:inputParameter:customHeaders",
          "camunda:Connector/camunda:inputParameter:embeddingDimension",
          "camunda:Connector/camunda:inputParameter:embeddingModelName",
          "camunda:Connector/camunda:inputParameter:followUp",
          "camunda:Connector/camunda:inputParameter:instruction",
          "camunda:Connector/camunda:inputParameter:instructionMode",
          "camunda:Connector/camunda:inputParameter:maxOutputTokens",
          "camunda:Connector/camunda:inputParameter:maxRagResults",
          "camunda:Connector/camunda:inputParameter:message",
          "camunda:Connector/camunda:inputParameter:minRagScore",
          "camunda:Connector/camunda:inputParameter:model",
          "camunda:Connector/camunda:inputParameter:optionalContextVariables",
          "camunda:Connector/camunda:inputParameter:persistChatLog",
          "camunda:Connector/camunda:inputParameter:pgDatabase",
          "camunda:Connector/camunda:inputParameter:pgHost",
          "camunda:Connector/camunda:inputParameter:pgPassword",
          "camunda:Connector/camunda:inputParameter:pgPort",
          "camunda:Connector/camunda:inputParameter:pgTable",
          "camunda:Connector/camunda:inputParameter:pgUser",
          "camunda:Connector/camunda:inputParameter:reasoningEffort",
          "camunda:Connector/camunda:inputParameter:reasoningSummary",
          "camunda:Connector/camunda:inputParameter:responseSchema",
          "camunda:Connector/camunda:inputParameter:temperature",
          "camunda:Connector/camunda:inputParameter:timeout",
          "camunda:Connector/camunda:outputParameter:${invalidResponseReason}",
          "camunda:Connector/camunda:outputParameter:${modelRefusalReason}",
          "camunda:Connector/camunda:outputParameter:${outcome}",
          "camunda:Connector/camunda:outputParameter:${outputAiMeta}",
          "camunda:Connector/camunda:outputParameter:${outputJson}",
          "camunda:Connector/camunda:outputParameter:${output}",
          "camunda:Connector/property:connectorId",
          "camunda:property:cibseven.agentic.conversation",
          "camunda:property:cibseven.agentic.maxModelCalls",
          "camunda:property:cibseven.agentic.maxTurns",
          "camunda:property:cibseven.agentic.maxTurnsTotal",
          "camunda:property:cibseven.agentic.onLimit",
          "camunda:property:cibseven.agentic.onModelRefusal")),
      new Expected("cibseven-knowledge-ingestor.json", 1, List.of(
          "camunda:Connector/camunda:inputParameter:apiKey",
          "camunda:Connector/camunda:inputParameter:chunkOverlap",
          "camunda:Connector/camunda:inputParameter:chunkSize",
          "camunda:Connector/camunda:inputParameter:content",
          "camunda:Connector/camunda:inputParameter:embeddingDimension",
          "camunda:Connector/camunda:inputParameter:embeddingModelName",
          "camunda:Connector/camunda:inputParameter:metadata",
          "camunda:Connector/camunda:inputParameter:pgDatabase",
          "camunda:Connector/camunda:inputParameter:pgHost",
          "camunda:Connector/camunda:inputParameter:pgPassword",
          "camunda:Connector/camunda:inputParameter:pgPort",
          "camunda:Connector/camunda:inputParameter:pgTable",
          "camunda:Connector/camunda:inputParameter:pgUser",
          "camunda:Connector/camunda:inputParameter:source",
          "camunda:Connector/camunda:outputParameter:${chunksIngested}",
          "camunda:Connector/property:connectorId")));

  private static JsonNode read(String file) throws IOException {
    try (InputStream in = ElementTemplateVersionTest.class
        .getResourceAsStream("/element-templates/" + file)) {
      assertThat(in).as(file + " on the classpath").isNotNull();
      return new ObjectMapper().readTree(in);
    }
  }

  private static String binding(JsonNode property, String scope) {
    JsonNode b = property.path("binding");
    String key = "";
    for (String name : List.of("name", "source", "target", "key", "property")) {
      if (b.hasNonNull(name)) {
        key = b.get(name).asText();
        break;
      }
    }
    return scope + b.path("type").asText() + ":" + key;
  }

  /** The bindings of the template's properties and of its scopes' properties, sorted. */
  private static List<String> bindings(JsonNode template) {
    TreeSet<String> result = new TreeSet<>();
    template.path("properties").forEach(p -> result.add(binding(p, "")));
    template.path("scopes").forEach(scope -> scope.path("properties")
        .forEach(p -> result.add(binding(p, scope.path("type").asText() + "/"))));
    return List.copyOf(result);
  }

  @Test
  public void theVersionGoesUpWithTheFields() throws IOException {
    for (Expected expected : TEMPLATES) {
      JsonNode template = read(expected.file());
      assertThat(template.path("version").asInt())
          .as("%s: version; when its fields change, raise it and write their list here", expected.file())
          .isEqualTo(expected.version());
      assertThat(bindings(template))
          .as("%s: fields of version %d; a changed field needs a new version", expected.file(),
              expected.version())
          .containsExactlyElementsOf(expected.bindings());
    }
  }
}
