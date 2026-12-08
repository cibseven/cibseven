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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import org.cibseven.connect.ai.agent.AgentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.model.chat.ChatModel;

/**
 * What the model built by {@link AgentConnectorImpl#createChatModel} sends over HTTP, on the Chat
 * Completions API and on the Responses API (a filled {@code reasoningSummary}), checked against a
 * local stub that answers in either format and records each request.
 */
public class ModelRequestHttpTest {

  private static final String CHAT_ANSWER = "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,"
      + "\"model\":\"stub\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
      + "\"content\":\"Done.\"},\"finish_reason\":\"stop\"}],"
      + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

  private static final String RESPONSES_ANSWER = "{\"id\":\"resp_1\",\"object\":\"response\","
      + "\"created_at\":1,\"status\":\"completed\",\"model\":\"stub\",\"output\":[{\"type\":\"message\","
      + "\"id\":\"m1\",\"status\":\"completed\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\","
      + "\"text\":\"Done.\",\"annotations\":[]}]}],"
      + "\"usage\":{\"input_tokens\":1,\"output_tokens\":1,\"total_tokens\":2}}";

  private AgentConnectorImpl connector;
  private ServerDefaultsIsolation serverDefaults;
  private HttpServer stub;
  private String baseUrl;
  private final List<String> paths = new CopyOnWriteArrayList<>();
  private final List<Map<String, List<String>>> headers = new CopyOnWriteArrayList<>();
  private final List<String> bodies = new CopyOnWriteArrayList<>();

  @BeforeEach
  public void startStub() throws IOException {
    connector = new AgentConnectorImpl();
    serverDefaults = ServerDefaultsIsolation.isolate();
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/", this::respond);
    stub.setExecutor(Executors.newFixedThreadPool(4));
    stub.start();
    baseUrl = "http://127.0.0.1:" + stub.getAddress().getPort() + "/v1";
  }

  @AfterEach
  public void stopStub() {
    stub.stop(0);
    serverDefaults.restore();
    ProcessStarterToolContext.clear();
  }

  private void respond(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    paths.add(path);
    headers.add(Map.copyOf(exchange.getRequestHeaders()));
    bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    byte[] payload = (path.endsWith("/responses") ? RESPONSES_ANSWER : CHAT_ANSWER)
        .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  private void chat(AgentRequest request, Map<String, String> customHeaders) {
    ChatModel model = connector.createChatModel(request, "test-key", baseUrl, customHeaders);
    model.chat("Summarize the complaint.");
  }

  /** The JDK server capitalises header names: x-litellm-tags arrives as X-litellm-tags. */
  private static List<String> header(Map<String, List<String>> received, String name) {
    return received.entrySet().stream()
        .filter(e -> e.getKey().equalsIgnoreCase(name))
        .map(Map.Entry::getValue)
        .findFirst().orElse(List.of());
  }

  // -- custom headers -----------------------------------------------------------------------------

  @Test
  public void customHeadersReachTheChatCompletionsApi() {
    chat(connector.createRequest().model("gpt-6-luna"),
        Map.of("x-litellm-tags", "system=complaints"));

    assertThat(paths).containsExactly("/v1/chat/completions");
    assertThat(header(headers.get(0), "x-litellm-tags")).containsExactly("system=complaints");
    assertThat(header(headers.get(0), "Authorization")).containsExactly("Bearer test-key");
  }

  @Test
  public void customHeadersReachTheResponsesApi() {
    chat(connector.createRequest().model("gpt-6-luna").reasoningSummary("auto"),
        Map.of("x-litellm-tags", "system=complaints"));

    assertThat(paths).containsExactly("/v1/responses");
    assertThat(header(headers.get(0), "x-litellm-tags")).containsExactly("system=complaints");
    assertThat(header(headers.get(0), "Authorization")).containsExactly("Bearer test-key");
  }

  // -- max output tokens and temperature ----------------------------------------------------------

  private JsonNode body(int i) throws IOException {
    return new ObjectMapper().readTree(bodies.get(i));
  }

  /** As the template writes them: a text, maybe empty, set by name. */
  private static AgentRequest withSettings(AgentRequest request, Object maxOutputTokens,
      Object temperature) {
    request.setRequestParameter("maxOutputTokens", maxOutputTokens);
    request.setRequestParameter("temperature", temperature);
    return request;
  }

  @Test
  public void emptyModelSettingsAreNotSentOnChatCompletions() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), "", "  "), Map.of());

    JsonNode body = body(0);
    assertThat(body.has("max_completion_tokens")).isFalse();
    assertThat(body.has("max_tokens")).isFalse();
    assertThat(body.has("temperature")).isFalse();
  }

  @Test
  public void emptyModelSettingsAreNotSentOnTheResponsesApi() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna").reasoningSummary("auto"), "", null),
        Map.of());

    JsonNode body = body(0);
    assertThat(paths).containsExactly("/v1/responses");
    assertThat(body.has("max_output_tokens")).isFalse();
    assertThat(body.has("temperature")).isFalse();
  }

  @Test
  public void modelSettingsReachTheChatCompletionsApi() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), "800", " 0.2 "), Map.of());

    JsonNode body = body(0);
    assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(800);
    assertThat(body.has("max_tokens")).as("the older name, refused by reasoning models").isFalse();
    assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
  }

  @Test
  public void modelSettingsReachTheResponsesApi() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna").reasoningSummary("auto"), "800", "0.2"),
        Map.of());

    JsonNode body = body(0);
    assertThat(paths).containsExactly("/v1/responses");
    assertThat(body.path("max_output_tokens").asInt()).isEqualTo(800);
    assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
  }

  @Test
  public void modelSettingsFromAnExpressionKeepTheirValue() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), 800L, 0.2d), Map.of());

    JsonNode body = body(0);
    assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(800);
    assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
  }

  @Test
  public void aWrongModelSettingNamesTheFieldAndSendsNothing() {
    for (String wrong : List.of("abc", "0", "-5", "1.5")) {
      AgentRequest request = withSettings(connector.createRequest().model("gpt-6-luna"), wrong, null);
      assertThatThrownBy(() -> connector.createChatModel(request, "test-key", baseUrl, Map.of()))
          .as("maxOutputTokens '%s'", wrong)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("maxOutputTokens")
          .hasMessageContaining(wrong);
    }
    for (String wrong : List.of("warm", "-0.1", "0,2")) {
      AgentRequest request = withSettings(connector.createRequest().model("gpt-6-luna"), null, wrong);
      assertThatThrownBy(() -> connector.createChatModel(request, "test-key", baseUrl, Map.of()))
          .as("temperature '%s'", wrong)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("temperature")
          .hasMessageContaining(wrong);
    }
    assertThat(paths).isEmpty();
  }
}
