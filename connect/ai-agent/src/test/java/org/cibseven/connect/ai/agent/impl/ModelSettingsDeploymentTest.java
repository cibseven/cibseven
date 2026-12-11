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

import java.util.Collections;
import java.util.stream.Stream;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A literal model setting of the AI agent's connector, Max output tokens, Timeout or Temperature,
 * that the connector would refuse when it runs refuses the deployment, on the AI agent task and on
 * an agentic scope alike, in the words the connector would use (CIB7-2941). An expression is read
 * only when the connector runs, and a blank value is not sent. A definition deployed before the
 * check is parsed again with a warning only ({@code AgenticReparseTest}).
 */
public class ModelSettingsDeploymentTest {

  private ProcessEngine engine;

  @AfterEach
  public void close() {
    if (engine != null) {
      engine.close();
    }
  }

  /** The setting, its field in the templates, a literal the connector refuses, and its words. */
  static Stream<Arguments> wrongLiterals() {
    return Stream.of(
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "Max output tokens", "abc",
            "'maxOutputTokens' must be a whole number of at least 1, e.g. 800, but is 'abc'."),
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "Max output tokens", "0",
            "'maxOutputTokens' must be a whole number of at least 1, e.g. 800, but is '0'."),
        Arguments.of(AgentConnector.PARAM_NAME_TEMPERATURE, "Temperature", "-1",
            "'temperature' must be a number of at least 0, e.g. 0.2, but is '-1'."),
        Arguments.of(AgentConnector.PARAM_NAME_TIMEOUT, "Timeout", "PT0S",
            "'timeout' must be an ISO 8601 duration of more than zero, e.g. PT90S, but is"
                + " 'PT0S'."),
        Arguments.of(AgentConnector.PARAM_NAME_TIMEOUT, "Timeout", "30s",
            "'timeout' must be an ISO 8601 duration of more than zero, e.g. PT90S, but is"
                + " '30s'."));
  }

  @ParameterizedTest(name = "{0} = {2}")
  @MethodSource("wrongLiterals")
  public void aWrongLiteralOnTheAgentTaskRefusesTheDeployment(String setting, String field,
      String value, String words) {
    String model = process(task(input(setting, value)), "summarize");

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize', field '" + field + "': " + words);
  }

  @ParameterizedTest(name = "{0} = {2}")
  @MethodSource("wrongLiterals")
  public void aWrongLiteralOnAnAgenticScopeRefusesTheDeployment(String setting, String field,
      String value, String words) {
    String model = process(agentic(input(setting, value)), "agent");

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Ad hoc sub process 'agent', field '" + field + "': " + words);
  }

  /** One refusal names every wrong setting, so the model is not deployed again for the next. */
  @Test
  public void everyWrongSettingOfAnElementIsNamedInOneRefusal() {
    String model = process(task(input(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "viele")
        + input(AgentConnector.PARAM_NAME_TIMEOUT, "30s")), "summarize");

    assertThatThrownBy(() -> deploy(model))
        .isInstanceOf(ProcessEngineException.class)
        .hasMessageContaining("Service task 'summarize', field 'Max output tokens': ")
        .hasMessageContaining("but is 'viele'. Also field 'Timeout': ")
        .hasMessageContaining("but is '30s'.");
  }

  /**
   * A value the connector takes, an expression it reads only when it runs, and a blank value it
   * does not send: each deploys, on the task and on the scope.
   */
  @ParameterizedTest(name = "{0} = ''{1}''")
  @MethodSource("acceptedValues")
  public void aValueTheConnectorTakesOrReadsLaterDeploys(String setting, String value) {
    deploy(process(task(input(setting, value)) + agentic(input(setting, value)), "summarize",
        "agent"));

    assertThat(engine.getRepositoryService().createProcessDefinitionQuery()
        .processDefinitionKey("complaint").count()).isEqualTo(1);
  }

  static Stream<Arguments> acceptedValues() {
    return Stream.of(
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "800"),
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "  1600.0 "),
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "&#160;800&#160;"),
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "${tokens}"),
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "#{tokens}"),
        Arguments.of(AgentConnector.PARAM_NAME_MAX_OUTPUT_TOKENS, "&#160;"),
        Arguments.of(AgentConnector.PARAM_NAME_TEMPERATURE, "0.7"),
        Arguments.of(AgentConnector.PARAM_NAME_TEMPERATURE, "0"),
        Arguments.of(AgentConnector.PARAM_NAME_TEMPERATURE, "${temperature}"),
        Arguments.of(AgentConnector.PARAM_NAME_TIMEOUT, "PT1M30S"),
        Arguments.of(AgentConnector.PARAM_NAME_TIMEOUT, "${timeout}"),
        Arguments.of(AgentConnector.PARAM_NAME_TIMEOUT, " "));
  }

  private void deploy(String bpmn) {
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("model-settings-deployment");
    configuration.setJdbcUrl("jdbc:h2:mem:model-settings-deployment;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistoryTimeToLive("P30D");
    configuration.setProcessEnginePlugins(
        Collections.<ProcessEnginePlugin>singletonList(new ConnectProcessEnginePlugin()));
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("model-settings.bpmn20.xml", bpmn).deploy();
  }

  /** One input parameter of the connector, its value as text. */
  private static String input(String name, String value) {
    return "<camunda:inputParameter name='" + name + "'>" + value + "</camunda:inputParameter>";
  }

  /** The AI agent task 'summarize', with {@code inputs} among its connector's inputs. */
  private static String task(String inputs) {
    return "<serviceTask id='summarize'>"
        + "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Summarize the complaint.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + inputs
        + "<camunda:outputParameter name='summary'>${output}</camunda:outputParameter>"
        + "</camunda:inputOutput>"
        + "</camunda:connector></extensionElements>"
        + "</serviceTask>";
  }

  /** The agentic scope 'agent' with the user task 'review' as its tool, and {@code inputs}. */
  private static String agentic(String inputs) {
    return "<adHocSubProcess id='agent'>"
        + "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='message'>Handle the complaint.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub-model</camunda:inputParameter>"
        + inputs
        + "</camunda:inputOutput>"
        + "</camunda:connector></extensionElements>"
        + "<userTask id='review' name='Review' />"
        + "</adHocSubProcess>";
  }

  /** {@code elements}, whose ids {@code order} names, one after the other from start to end. */
  private static String process(String elements, String... order) {
    StringBuilder flows = new StringBuilder();
    String from = "start";
    for (int i = 0; i < order.length; i++) {
      flows.append("<sequenceFlow id='f").append(i).append("' sourceRef='").append(from)
          .append("' targetRef='").append(order[i]).append("' />");
      from = order[i];
    }
    flows.append("<sequenceFlow id='fEnd' sourceRef='").append(from).append("' targetRef='end' />");
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/model-settings'>"
        + "<process id='complaint' isExecutable='true'>"
        + "<startEvent id='start' />"
        + elements
        + flows
        + "<endEvent id='end' />"
        + "</process>"
        + "</definitions>";
  }
}
