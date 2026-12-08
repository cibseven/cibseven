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
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.runtime.Job;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The model settings of an agentic ad hoc sub process are the inputs of its connector, as on a
 * service task: each step of a turn evaluates them again and sends them with its model call.
 */
public class AgenticModelSettingsHttpTest {

  private HttpServer stub;
  private int port;
  private final List<String> bodies = new CopyOnWriteArrayList<>();
  private ProcessEngine engine;
  private ServerDefaultsIsolation serverDefaults;

  @BeforeEach
  public void startStub() throws IOException {
    serverDefaults = ServerDefaultsIsolation.isolate();
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/", this::respond);
    stub.start();
    port = stub.getAddress().getPort();
  }

  @AfterEach
  public void stop() {
    if (engine != null) {
      engine.close();
    }
    stub.stop(0);
    serverDefaults.restore();
  }

  /** An answer without tool calls: the turn ends after this one step. */
  private void respond(HttpExchange exchange) throws IOException {
    bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    byte[] payload = ("{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"stub\","
        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"Done.\"},"
        + "\"finish_reason\":\"stop\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}")
        .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  @Test
  public void aStepSendsTheModelSettingsOfTheScopesConnector() throws IOException {
    runFirstStep("<camunda:inputParameter name='maxOutputTokens'>800</camunda:inputParameter>"
        + "<camunda:inputParameter name='temperature'>${0.2}</camunda:inputParameter>");

    JsonNode body = new ObjectMapper().readTree(bodies.get(0));
    assertThat(body.path("max_completion_tokens").asInt()).isEqualTo(800);
    assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
  }

  @Test
  public void aStepWithoutModelSettingsSendsNone() throws IOException {
    runFirstStep("");

    JsonNode body = new ObjectMapper().readTree(bodies.get(0));
    assertThat(body.has("max_completion_tokens")).isFalse();
    assertThat(body.has("max_tokens")).isFalse();
    assertThat(body.has("temperature")).isFalse();
  }

  /** A modeler writes an empty field of the template as an input without a value. */
  @Test
  public void theEmptyInputsAModelerWritesSendNone() throws IOException {
    runFirstStep("<camunda:inputParameter name='maxOutputTokens' />"
        + "<camunda:inputParameter name='timeout' />"
        + "<camunda:inputParameter name='temperature' />");

    JsonNode body = new ObjectMapper().readTree(bodies.get(0));
    assertThat(body.has("max_completion_tokens")).isFalse();
    assertThat(body.has("temperature")).isFalse();
  }

  private void runFirstStep(String moreInputs) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("agentic-model-settings-http");
    configuration.setJdbcUrl("jdbc:h2:mem:agentic-model-settings-http;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setProcessEnginePlugins(
        Collections.<ProcessEnginePlugin>singletonList(new ConnectProcessEnginePlugin()));
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("agentic-model-settings.bpmn20.xml", model(moreInputs)).deploy();
    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");
    for (int steps = 0; steps < 10 && bodies.isEmpty(); steps++) {
      List<Job> jobs = engine.getManagementService().createJobQuery()
          .processInstanceId(instance.getId()).list();
      if (jobs.isEmpty()) {
        break;
      }
      engine.getManagementService().executeJob(jobs.get(0).getId());
    }
    assertThat(bodies).as("a step called the model").isNotEmpty();
  }

  private String model(String moreInputs) {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + "             xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + "             targetNamespace='http://cibseven.org/agentic-model-settings'>"
        + "  <process id='complaint' isExecutable='true'>"
        + "    <startEvent id='start' />"
        + "    <sequenceFlow id='f1' sourceRef='start' targetRef='handleComplaint' />"
        + "    <adHocSubProcess id='handleComplaint'>"
        + "      <extensionElements><camunda:connector>"
        + "        <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "        <camunda:inputOutput>"
        + "          <camunda:inputParameter name='message'>Handle the complaint.</camunda:inputParameter>"
        + "          <camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + "          <camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "          <camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + port
        + "/v1</camunda:inputParameter>"
        + moreInputs
        + "        </camunda:inputOutput>"
        + "      </camunda:connector></extensionElements>"
        + "      <serviceTask id='lookUpOrder' name='Look up the order'"
        + "                   camunda:expression='${\"found\"}' camunda:resultVariable='order' />"
        + "    </adHocSubProcess>"
        + "    <sequenceFlow id='f2' sourceRef='handleComplaint' targetRef='end' />"
        + "    <endEvent id='end' />"
        + "  </process>"
        + "</definitions>";
  }
}
