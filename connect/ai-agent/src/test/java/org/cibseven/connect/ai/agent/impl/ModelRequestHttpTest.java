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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.cibseven.connect.ai.agent.AgentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.exception.TimeoutException;
import dev.langchain4j.http.client.HttpClientBuilder;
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
  private ExecutorService stubThreads;
  private String baseUrl;
  private final List<String> paths = new CopyOnWriteArrayList<>();
  private final List<Map<String, List<String>>> headers = new CopyOnWriteArrayList<>();
  private final List<String> bodies = new CopyOnWriteArrayList<>();
  /** How long the stub waits before it answers: a slow or stuck model. */
  private volatile long delayMs;

  @BeforeEach
  public void startStub() throws IOException {
    connector = new AgentConnectorImpl();
    serverDefaults = ServerDefaultsIsolation.isolate();
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/", this::respond);
    stubThreads = Executors.newFixedThreadPool(4);
    stub.setExecutor(stubThreads);
    stub.start();
    baseUrl = "http://127.0.0.1:" + stub.getAddress().getPort() + "/v1";
  }

  @AfterEach
  public void stopStub() {
    stub.stop(0);
    // The server does not stop an executor it was given; a handler may still sleep in it.
    stubThreads.shutdownNow();
    serverDefaults.restore();
    ProcessStarterToolContext.clear();
  }

  private void respond(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    paths.add(path);
    headers.add(Map.copyOf(exchange.getRequestHeaders()));
    bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    if (delayMs > 0) {
      try {
        Thread.sleep(delayMs);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    byte[] payload = (path.endsWith("/responses") ? RESPONSES_ANSWER : CHAT_ANSWER)
        .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    try {
      exchange.sendResponseHeaders(200, payload.length);
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(payload);
      }
    } catch (IOException clientGaveUp) {
      // the client timed out and closed the connection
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

  /** A gateway's own key in a custom Authorization header replaces the model's, on both APIs. */
  @Test
  public void aCustomHeaderOfTheSameNameReplacesTheModelsOwn() {
    Map<String, String> gatewayKey = Map.of("Authorization", "Bearer gateway-key");
    chat(connector.createRequest().model("gpt-6-luna"), gatewayKey);
    chat(connector.createRequest().model("gpt-6-luna").reasoningSummary("auto"), gatewayKey);

    assertThat(paths).containsExactly("/v1/chat/completions", "/v1/responses");
    assertThat(header(headers.get(0), "Authorization")).as("Chat Completions").containsExactly("Bearer gateway-key");
    assertThat(header(headers.get(1), "Authorization")).as("Responses API").containsExactly("Bearer gateway-key");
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

  /** An expression such as ${1600 / 2} gives a Double; a script or a JSON value may give a BigDecimal. */
  @Test
  public void aWholeNumberGivenAsADecimalIsAccepted() throws IOException {
    for (Object whole : List.of(800.0d, new java.math.BigDecimal("800.00"), "8E+2", "800.0")) {
      chat(withSettings(connector.createRequest().model("gpt-6-luna"), whole, null), Map.of());
    }

    for (int i = 0; i < 4; i++) {
      assertThat(body(i).path("max_completion_tokens").asInt()).as("request %d", i).isEqualTo(800);
    }
  }

  @Test
  public void aBlankOfAnyKindIsNotSent() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), "\u2003", "\t\u2003"), Map.of());
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), "\u00A0", " \u00A0 "), Map.of());

    assertThat(body(0).has("max_completion_tokens")).isFalse();
    assertThat(body(0).has("temperature")).isFalse();
    assertThat(body(1).has("max_completion_tokens")).as("a no-break space").isFalse();
    assertThat(body(1).has("temperature")).as("a no-break space").isFalse();
  }

  /** A value copied from a page may carry a no-break space at either end. */
  @Test
  public void aValueBorderedBySpacesOfAnyKindIsRead() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), "\u00A0800\u00A0", "0.2\u202F"), Map.of());

    assertThat(body(0).path("max_completion_tokens").asInt()).isEqualTo(800);
    assertThat(body(0).path("temperature").asDouble()).isEqualTo(0.2);
  }

  @Test
  public void aTemperatureOfZeroIsSent() throws IOException {
    chat(withSettings(connector.createRequest().model("gpt-6-luna"), null, "0"), Map.of());

    assertThat(body(0).has("temperature")).isTrue();
    assertThat(body(0).path("temperature").asDouble()).isEqualTo(0.0);
  }

  @Test
  public void aWrongModelSettingNamesTheFieldAndSendsNothing() {
    for (String wrong : List.of("abc", "0", "-5", "1.5", "0.0", "2147483648")) {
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

  // -- timeout ------------------------------------------------------------------------------------

  private static AgentRequest withTimeout(AgentRequest request, Object timeout) {
    request.setRequestParameter("timeout", timeout);
    return request;
  }

  /** Runs the call and returns how long it took, in milliseconds, with what it threw. */
  private Object[] timedChat(AgentRequest request) {
    long start = System.nanoTime();
    Throwable thrown = catchThrowable(() -> chat(request, Map.of()));
    return new Object[] {(System.nanoTime() - start) / 1_000_000L, thrown};
  }

  @Test
  public void aTimeoutCutsAStuckCallOnTheResponsesApi() {
    delayMs = 30_000;
    Object[] run = timedChat(withTimeout(
        connector.createRequest().model("gpt-6-luna").reasoningSummary("auto"), "PT1S"));

    assertThat((Throwable) run[1]).isInstanceOf(TimeoutException.class);
    assertThat((long) run[0]).as("ms until the call was cut").isLessThan(20_000L);
    assertThat(paths).as("the Responses API is tried once").hasSize(1);
  }

  @Test
  public void aTimeoutCutsEachAttemptOnChatCompletions() {
    delayMs = 30_000;
    Object[] run = timedChat(withTimeout(connector.createRequest().model("gpt-6-luna"), " PT1S "));

    assertThat((Throwable) run[1]).isInstanceOf(TimeoutException.class);
    assertThat(paths).as("Chat Completions tries a call up to three times").hasSize(3);
    assertThat((long) run[0]).as("ms for three cut attempts").isLessThan(20_000L);
  }

  @Test
  public void anEmptyTimeoutLeavesAQuickCallAlone() {
    delayMs = 300;
    Object[] run = timedChat(withTimeout(
        connector.createRequest().model("gpt-6-luna").reasoningSummary("auto"), ""));

    assertThat((Throwable) run[1]).isNull();
    assertThat(paths).hasSize(1);
  }

  @Test
  public void theResponsesApiWaitsFourMinutesAtMostWhenTheTimeoutIsEmpty() {
    HttpClientBuilder byDefault = AgentConnectorImpl.responsesApiHttpClient(Map.of(), null);
    assertThat(byDefault.readTimeout()).isEqualTo(Duration.ofMinutes(4));
    assertThat(byDefault.connectTimeout()).isEqualTo(Duration.ofSeconds(15));

    HttpClientBuilder set = AgentConnectorImpl.responsesApiHttpClient(Map.of(), Duration.ofSeconds(90));
    assertThat(set.readTimeout()).isEqualTo(Duration.ofSeconds(90));
    assertThat(set.connectTimeout()).isEqualTo(Duration.ofSeconds(90));
  }

  @Test
  public void aWrongTimeoutNamesTheFieldAndSendsNothing() {
    for (String wrong : List.of("90", "abc", "PT0S", "-PT5S", "2 minutes")) {
      AgentRequest request = withTimeout(connector.createRequest().model("gpt-6-luna"), wrong);
      assertThatThrownBy(() -> connector.createChatModel(request, "test-key", baseUrl, Map.of()))
          .as("timeout '%s'", wrong)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("timeout")
          .hasMessageContaining(wrong);
    }
    assertThat(paths).isEmpty();
  }
}
