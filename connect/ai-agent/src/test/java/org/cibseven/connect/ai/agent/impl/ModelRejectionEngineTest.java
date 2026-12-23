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
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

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

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * The provider refusing a model call, through the engine: on an AI agent service task and on a
 * step of an agentic ad hoc sub process the call fails with a message that names
 * {@code responseBlocked}, like any failed model call, so the job is retried and ends in an
 * incident. Before, an answer the content filter stopped passed on as the model's answer, and a
 * guardrail's error said only what the gateway's body said.
 */
public class ModelRejectionEngineTest {

  private HttpServer stub;
  private ExecutorService stubThreads;
  private int port;
  private ProcessEngine engine;
  private ServerDefaultsIsolation serverDefaults;
  private final AtomicInteger requests = new AtomicInteger();
  private volatile int status;
  private volatile String body;

  @BeforeEach
  public void startStub() throws IOException {
    serverDefaults = ServerDefaultsIsolation.isolate();
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/", this::respond);
    stubThreads = Executors.newFixedThreadPool(4);
    stub.setExecutor(stubThreads);
    stub.start();
    port = stub.getAddress().getPort();
  }

  @AfterEach
  public void stop() {
    if (engine != null) {
      engine.close();
    }
    stub.stop(0);
    stubThreads.shutdownNow();
    serverDefaults.restore();
    ProcessStarterToolContext.clear();
  }

  private void respond(HttpExchange exchange) throws IOException {
    exchange.getRequestBody().readAllBytes();
    requests.incrementAndGet();
    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  /** Before, the task completed, and its answer was null. */
  @Test
  public void anAnswerTheFilterStoppedFailsTheServiceTask() {
    status = 200;
    body = "{\"id\":\"c\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"stub\","
        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":null},"
        + "\"finish_reason\":\"content_filter\"}],"
        + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";
    deploy(serviceTaskModel());

    Throwable failure = catchThrowable(
        () -> engine.getRuntimeService().startProcessInstanceByKey("complaint"));

    assertThat(failure).as("the service task failed").isNotNull();
    assertThat(causes(failure)).anyMatch(c -> c instanceof AgentConnectorException
        && c.getMessage().contains("responseBlocked"));
    assertThat(requests).as("the model was asked once").hasValue(1);
  }

  /** The step fails like any failed model call: its job is retried. */
  @Test
  public void aGuardrailFailsTheStepOfAnAgenticScope() {
    status = 400;
    body = "{\"error\":{\"message\":\"Violated guardrail policy\",\"type\":\"None\","
        + "\"param\":\"None\",\"code\":\"400\"}}";
    deploy(adHocModel());
    ProcessInstance instance = engine.getRuntimeService().startProcessInstanceByKey("complaint");
    List<Job> jobs = engine.getManagementService().createJobQuery()
        .processInstanceId(instance.getId()).list();
    assertThat(jobs).as("the first step's job").hasSize(1);
    Job step = jobs.get(0);

    Throwable failure = catchThrowable(() -> engine.getManagementService().executeJob(step.getId()));

    assertThat(failure).as("the step job failed").isNotNull();
    assertThat(causes(failure)).anyMatch(c -> c instanceof AgentConnectorException
        && c.getMessage().contains("responseBlocked")
        && c.getMessage().contains("Violated guardrail policy"));
    assertThat(requests).as("a bad request is not tried again within the step").hasValue(1);
    Job afterFailure = engine.getManagementService().createJobQuery().jobId(step.getId())
        .singleResult();
    assertThat(afterFailure.getRetries()).as("the step is retried, two attempts left").isEqualTo(2);
  }

  private static List<Throwable> causes(Throwable failure) {
    List<Throwable> chain = new ArrayList<>();
    for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
      chain.add(t);
    }
    return chain;
  }

  private void deploy(String bpmn) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("model-rejection-engine");
    configuration.setJdbcUrl("jdbc:h2:mem:model-rejection-engine;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setProcessEnginePlugins(
        Collections.<ProcessEnginePlugin>singletonList(new ConnectProcessEnginePlugin()));
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("model-rejection.bpmn20.xml", bpmn).deploy();
  }

  private String connection() {
    return "          <camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + "          <camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "          <camunda:inputParameter name='baseUrl'>http://127.0.0.1:" + port
        + "/v1</camunda:inputParameter>";
  }

  private String serviceTaskModel() {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + "             xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + "             targetNamespace='http://cibseven.org/model-rejection'>"
        + "  <process id='complaint' isExecutable='true'>"
        + "    <startEvent id='start' />"
        + "    <sequenceFlow id='f1' sourceRef='start' targetRef='summarize' />"
        + "    <serviceTask id='summarize'>"
        + "      <extensionElements><camunda:connector>"
        + "        <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "        <camunda:inputOutput>"
        + "          <camunda:inputParameter name='agentName'>summarizer</camunda:inputParameter>"
        + "          <camunda:inputParameter name='message'>Summarize the complaint.</camunda:inputParameter>"
        + connection()
        + "          <camunda:outputParameter name='summary'>${output}</camunda:outputParameter>"
        + "        </camunda:inputOutput>"
        + "      </camunda:connector></extensionElements>"
        + "    </serviceTask>"
        + "    <sequenceFlow id='f2' sourceRef='summarize' targetRef='end' />"
        + "    <endEvent id='end' />"
        + "  </process>"
        + "</definitions>";
  }

  private String adHocModel() {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + "             xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + "             targetNamespace='http://cibseven.org/model-rejection'>"
        + "  <process id='complaint' isExecutable='true'>"
        + "    <startEvent id='start' />"
        + "    <sequenceFlow id='f1' sourceRef='start' targetRef='handleComplaint' />"
        + "    <adHocSubProcess id='handleComplaint'>"
        + "      <extensionElements><camunda:connector>"
        + "        <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "        <camunda:inputOutput>"
        + "          <camunda:inputParameter name='message'>Handle the complaint.</camunda:inputParameter>"
        + connection()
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
