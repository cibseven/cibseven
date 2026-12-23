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
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.mcp.McpToolExecutor;
import dev.langchain4j.mcp.client.McpClient;

/**
 * The MCP client the connector builds, over HTTP. It asks for the protocol version first ({@code
 * server/discover}): a server of the newer protocol answers, one of the older does not know the
 * question. What a failed tool call becomes is checked with the real client as well.
 */
public class McpProtocolDetectionTest {

  private static final String UNKNOWN_METHOD =
      "\"error\":{\"code\":-32601,\"message\":\"Method not found\"}";
  private static final String REFUSED_CALL =
      "\"error\":{\"code\":-32603,\"message\":\"Internal error\"}";

  private final List<String> methods = new CopyOnWriteArrayList<>();
  private final List<String> tenants = new CopyOnWriteArrayList<>();
  private final CountDownLatch testIsOver = new CountDownLatch(1);
  private HttpServer server;
  private ExecutorService serverThreads;
  /** Whether the server leaves a request it does not know without an answer. */
  private volatile boolean silent;
  /** Whether the server speaks the protocol of 2026-07-28, the one with server/discover, only. */
  private volatile boolean newer;
  /** Whether the server takes a tool call; the tool then reports an error of its own. */
  private volatile boolean toolRuns;

  @BeforeEach
  public void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/mcp", this::respond);
    serverThreads = Executors.newCachedThreadPool();
    server.setExecutor(serverThreads);
    server.start();
  }

  @AfterEach
  public void stopServer() {
    testIsOver.countDown();
    server.stop(0);
    serverThreads.shutdownNow();
    AgentConnectorImpl.MCP_APPLICATION_ERROR.remove();
  }

  @Test
  public void aServerThatRefusesTheQuestionIsUsedAtOnce() throws Exception {
    assertThat(listTools()).isLessThan(AgentConnectorImpl.MCP_PROTOCOL_DETECTION_TIMEOUT);
    assertThat(methods).containsExactly(
        "server/discover", "initialize", "notifications/initialized", "tools/list");
  }

  /** LangChain4j's own limit is 30 seconds, for every such server and on every agent call. */
  @Test
  public void aServerThatIgnoresTheQuestionHoldsTheCallForSecondsOnly() throws Exception {
    silent = true;

    assertThat(listTools()).isLessThan(Duration.ofSeconds(20));
    assertThat(methods).containsExactly(
        "server/discover", "initialize", "notifications/initialized", "tools/list");
  }

  /** The client lives for one agent call, so it asks for no notice of changed lists. */
  @Test
  public void aServerOfTheNewerProtocolIsUsedWithoutInitializeAndSubscriptions() throws Exception {
    newer = true;

    listTools();

    assertThat(methods).containsExactly("server/discover", "tools/list");
    assertThat(tenants).as("the configured header, on every request").containsExactly("acme", "acme");
  }

  @Test
  public void anOlderServersToolErrorsAreToldApart() throws Exception {
    assertToolErrorsAreToldApart();
  }

  @Test
  public void aNewerServersToolErrorsAreToldApart() throws Exception {
    newer = true;
    assertToolErrorsAreToldApart();
  }

  /**
   * A tool that reports an error answers the model, which can act on it. A call the server refuses
   * is a failure, which the model must not see as an answer (CIB7-2141). One agent call may meet
   * both, in either order.
   */
  private void assertToolErrorsAreToldApart() throws Exception {
    try (McpClient client = connect()) {
      client.listTools();   // the connector asks for the tools before it calls one
      toolRuns = true;
      assertThat(callTool(client)).contains("no task with id 42");
      toolRuns = false;
      assertThatThrownBy(() -> callTool(client)).hasStackTraceContaining("Internal error");
      toolRuns = true;
      assertThat(callTool(client)).contains("no task with id 42");
    }
  }

  /** Calls the tool as an agentic step does. */
  private static String callTool(McpClient client) {
    return new AgentConnectorImpl.FailureAsResult(new McpToolExecutor(client))
        .executeWithContext(ToolExecutionRequest.builder().name("echo").arguments("{}").build(),
            InvocationContext.builder().build())
        .resultText();
  }

  private McpClient connect() {
    String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    return new AgentConnectorImpl().buildMcpClient(url, Map.of("X-Tenant", "acme"));
  }

  /** Connects as an agent call does, reads the tools and returns how long that took. */
  private Duration listTools() throws Exception {
    long start = System.nanoTime();
    try (McpClient client = connect()) {
      assertThat(client.listTools()).extracting(ToolSpecification::name).containsExactly("echo");
      return Duration.ofNanos(System.nanoTime() - start);
    }
  }

  private void respond(HttpExchange exchange) throws IOException {
    try (exchange) {
      if (!"POST".equals(exchange.getRequestMethod())) {
        exchange.sendResponseHeaders(405, -1);
        return;
      }
      JsonNode message = new ObjectMapper().readTree(exchange.getRequestBody());
      String method = message.path("method").asText();
      methods.add(method);
      tenants.add(exchange.getRequestHeaders().getFirst("X-Tenant"));
      if (method.startsWith("notifications/")) {
        exchange.sendResponseHeaders(202, -1);
        return;
      }
      String answer = answer(method, message.path("params").path("name").asText());
      if (answer.equals(UNKNOWN_METHOD) && silent) {
        testIsOver.await();
        return;
      }
      byte[] payload = ("{\"jsonrpc\":\"2.0\",\"id\":" + message.path("id") + "," + answer + "}")
          .getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("Content-Type", "application/json");
      exchange.sendResponseHeaders(200, payload.length);
      exchange.getResponseBody().write(payload);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private String answer(String method, String tool) {
    String complete = newer ? "\"resultType\":\"complete\"," : "";   // the older protocol has no such field
    switch (method) {
      case "server/discover":
        return newer
            ? "\"result\":{" + complete + "\"supportedVersions\":[\"2026-07-28\"],\"capabilities\":{\"tools\":{}}}"
            : UNKNOWN_METHOD;
      case "initialize":
        return newer
            ? UNKNOWN_METHOD
            : "\"result\":{\"protocolVersion\":\"2025-06-18\",\"capabilities\":{\"tools\":{}},"
                + "\"serverInfo\":{\"name\":\"older\",\"version\":\"1\"}}";
      case "tools/list":
        return "\"result\":{" + complete + "\"tools\":[{\"name\":\"echo\",\"description\":\"Says ok\","
            + "\"inputSchema\":{\"type\":\"object\",\"properties\":{}}}]}";
      case "tools/call":
        return toolRuns && "echo".equals(tool)
            ? "\"result\":{" + complete + "\"isError\":true,"
                + "\"content\":[{\"type\":\"text\",\"text\":\"no task with id 42\"}]}"
            : REFUSED_CALL;
      default:
        return UNKNOWN_METHOD;
    }
  }
}
