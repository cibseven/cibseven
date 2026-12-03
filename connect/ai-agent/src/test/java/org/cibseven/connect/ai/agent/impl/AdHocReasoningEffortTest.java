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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.connect.ConnectorSwap;
import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.cibseven.connect.ai.agent.AgentRequest;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * The agent driving an agentic ad hoc sub process always sends tools, so on the default model
 * and the default base URL it gets reasoning effort {@code none} even without
 * {@code toolClasses} or {@code mcpServers} (CIB7-3005). Runs in the engine, because only there
 * is the agentic scope set; the model is a stub, so nothing goes over the network.
 */
public class AdHocReasoningEffortTest {

  private final ConnectorSwap connectorSwap = new ConnectorSwap(AgentConnector.ID);
  private final List<String> seenReasoningEfforts = new ArrayList<>();
  private ServerDefaultsIsolation serverDefaults;
  private ProcessEngine engine;

  @BeforeEach
  public void setUp() {
    // No server default or OPENAI_BASE_URL from the build machine: the 'none' asserted below can
    // only come from the built-in fallback.
    serverDefaults = ServerDefaultsIsolation.isolate();
  }

  @AfterEach
  public void tearDown() {
    try {
      connectorSwap.restore();
      if (engine != null) {
        engine.close();
        engine = null;
      }
    } finally {
      serverDefaults.restore();
    }
  }

  @Test
  public void theDrivingAgentSendsNoneOnTheDefaultModel() {
    assertThat(reasoningEffortsOfEachTurn()).as("reasoning effort of each turn's model")
        .isNotEmpty().containsOnly("none");
  }

  /** Any other value fails there, so a server default does not replace the 'none'. */
  @Test
  public void theDrivingAgentSendsNoneEvenWithAServerDefault() {
    System.setProperty(AgentConnectorConstants.DEFAULT_REASONING_EFFORT_PROPERTY, "low");

    assertThat(reasoningEffortsOfEachTurn()).as("reasoning effort of each turn's model")
        .isNotEmpty().containsOnly("none");
  }

  private List<String> reasoningEffortsOfEachTurn() {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("adhoc-reasoning-effort");
    configuration.setJdbcUrl("jdbc:h2:mem:adhoc-reasoning-effort;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setProcessEnginePlugins(
        Collections.<ProcessEnginePlugin>singletonList(new ConnectProcessEnginePlugin()));
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("reasoningeffort.bpmn20.xml", model())
        .deploy();
    // After buildProcessEngine, which rebuilds the connector registry from the classpath.
    connectorSwap.install(new AgentConnectorImpl() {
      @Override
      protected ChatModel createChatModel(AgentRequest request, String apiKey, String baseUrl,
          Map<String, String> customHeaders) {
        seenReasoningEfforts.add(request.getReasoningEffort());
        return new ChatModel() {
          @Override
          public ChatResponse doChat(ChatRequest chatRequest) {
            return ChatResponse.builder().aiMessage(AiMessage.from("Done.")).build();
          }
        };
      }
    });

    ProcessInstance instance =
        engine.getRuntimeService().startProcessInstanceByKey("reasoningEffortAgent");
    TurnSteps.runToTheEnd(engine, instance.getId());
    return seenReasoningEfforts;
  }

  /** No model, baseUrl, reasoningEffort, toolClasses or mcpServers: only the scope's tools. */
  private static String model() {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/reasoningeffort'>"
        + "<process id='reasoningEffortAgent' isExecutable='true'>"
        + "  <startEvent id='start' />"
        + "  <sequenceFlow id='f1' sourceRef='start' targetRef='adHoc' />"
        + "  <adHocSubProcess id='adHoc'>"
        + "    <extensionElements>"
        + "    <camunda:connector>"
        + "      <camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "      <camunda:inputOutput>"
        + "        <camunda:inputParameter name='agentName'>ReasoningEffort</camunda:inputParameter>"
        + "        <camunda:inputParameter name='message'>Review the queue.</camunda:inputParameter>"
        + "        <camunda:inputParameter name='apiKey'>dummy</camunda:inputParameter>"
        + "      </camunda:inputOutput>"
        + "    </camunda:connector></extensionElements>"
        + "    <serviceTask id='work' name='Work'"
        + "        camunda:expression='${1}' camunda:resultVariable='done' />"
        + "  </adHocSubProcess>"
        + "  <sequenceFlow id='f2' sourceRef='adHoc' targetRef='end' />"
        + "  <endEvent id='end' />"
        + "</process></definitions>";
  }
}
