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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.impl.cfg.ProcessEnginePlugin;
import org.cibseven.bpm.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.bpm.engine.variable.Variables;
import org.cibseven.bpm.engine.variable.value.ObjectValue;
import org.cibseven.connect.plugin.impl.ConnectProcessEnginePlugin;
import org.cibseven.spin.DataFormats;
import org.cibseven.spin.plugin.impl.SpinProcessEnginePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import dev.langchain4j.agent.tool.Tool;

/**
 * A structured answer (CIB7-2170): the agent asked for JSON, with a schema, hands the process a
 * value whose fields a gateway reads; an answer that is not that JSON ends in a BPMN error on a
 * service task and in the outcome {@code invalidResponse} for the agent of an agentic ad hoc sub
 * process, never in an incident. Without the parameter the answer is text, as before. An answer
 * the output token limit cut says so.
 *
 * <p>The model is an HTTP stub of the chat completions endpoint, and of the Responses API's, so the
 * request the connector sends is what OpenAI would get.
 */
public class StructuredAnswerEngineTest {

  private static final ObjectMapper JSON = new ObjectMapper();

  private static final String SCHEMA = "{\"type\": \"object\","
      + " \"properties\": {\"decision\": {\"enum\": [\"approve\", \"reject\"]},"
      + " \"amount\": {\"type\": \"number\"}}, \"required\": [\"decision\"]}";

  private HttpServer stub;
  private ProcessEngine engine;
  /** What the stub model answers; read by the stub's thread. */
  private volatile String answer = "{\"decision\": \"approve\", \"amount\": 120}";
  /**
   * What the stub model answers first, one reply per request, before {@link #answer}: a
   * {@code tool:<name>} reply is a call of that tool.
   */
  private final Deque<String> replies = new ArrayDeque<String>();
  /**
   * Why the stub model stopped answering in text: "stop", "length" at its token limit, or
   * "content_filter".
   */
  private volatile String finishReason = "stop";
  /** The request bodies the stub received. */
  private final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<JsonNode>());
  /** The paths the stub received them on. */
  private final List<String> paths = Collections.synchronizedList(new ArrayList<String>());

  @AfterEach
  public void stopEverything() {
    if (engine != null) {
      engine.close();
      engine = null;
    }
    if (stub != null) {
      stub.stop(0);
      stub = null;
    }
    DataFormats.loadDataFormats(SpinProcessEnginePlugin.class.getClassLoader());
  }

  // ── service task ───────────────────────────────────────────────────────────

  /**
   * The model gets the schema as structured output and the system prompt says JSON; the process
   * gets the answer as a map, which the gateway reads in the same command and every later read
   * reads back, whatever the engine's default format.
   */
  @ParameterizedTest(name = "default format {0}")
  @ValueSource(strings = {"java", "json"})
  public void aServiceTaskHandsTheParsedAnswerToTheGateway(String defaultFormat)
      throws IOException {
    start(defaultFormat, () -> serviceTask(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "approved");
    Object result = engine.getRuntimeService().getVariable(pi.getId(), "agentResult");
    assertThat(result).isInstanceOf(Map.class);
    assertThat(((Map<?, ?>) result).get("decision")).isEqualTo("approve");
    assertThat(((Map<?, ?>) result).get("amount")).isEqualTo(120);
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .as("all of the instance's variables read back").containsKey("agentResult");
    ObjectValue stored = (ObjectValue) engine.getRuntimeService()
        .getVariableTyped(pi.getId(), "agentResult", false);
    assertThat(stored.getSerializationDataFormat())
        .isEqualTo(Variables.SerializationDataFormats.JAVA.getName());
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .as("the text stays available").isEqualTo(answer);

    JsonNode format = requests.get(0).get("response_format");
    assertThat(format.get("type").asText()).isEqualTo("json_schema");
    assertThat(format.get("json_schema").get("name").asText()).isEqualTo("response");
    assertThat(format.get("json_schema").get("schema")).isEqualTo(JSON.readTree(SCHEMA));
    assertThat(format.get("json_schema").path("strict").asBoolean(false))
        .as("not strict: OpenAI's strict mode refuses most schemas").isFalse();
    assertThat(systemMessage(requests.get(0))).contains("JSON").contains("\"decision\"");
  }

  /**
   * The schema text of an input parameter is an expression: <code>\#&#123;</code> and
   * <code>\$&#123;</code> stand for <code>#&#123;</code> and <code>$&#123;</code>; backslashes not
   * followed by one of these, such as JSON's {@code \\} in a pattern, stay as they are. As the
   * javadoc of {@code PARAM_NAME_RESPONSE_SCHEMA} says.
   */
  @Test
  public void theSchemaTextIsAnExpression() throws IOException {
    answer = "{\"decision\": \"approve\", \"code\": \"42\", \"title\": \"## Antrag\"}";
    start("java", () -> serviceTask("<camunda:inputParameter name='responseSchema'>"
        + "{\"type\": \"object\", \"properties\": {"
        + "\"code\": {\"type\": \"string\", \"pattern\": \"^\\\\d+$\"},"
        + "\"title\": {\"type\": \"string\", \"pattern\": \"^\\#{1,6} \"},"
        + "\"note\": {\"type\": \"string\", \"pattern\": \"^[^\\${]*$\"}}}"
        + "</camunda:inputParameter>"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    JsonNode properties = requests.get(0).get("response_format").get("json_schema")
        .get("schema").get("properties");
    assertThat(properties.get("code").get("pattern").asText()).isEqualTo("^\\d+$");
    assertThat(properties.get("title").get("pattern").asText()).isEqualTo("^#{1,6} ");
    assertThat(properties.get("note").get("pattern").asText()).isEqualTo("^[^${]*$");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "why")).isNull();
    assertWaitsIn(pi, "approved");
  }

  /** An answer that does not match the schema is a BPMN error the boundary event catches. */
  @Test
  public void anAnswerThatDoesNotMatchTheSchemaIsACaughtBpmnError() throws IOException {
    answer = "{\"decision\": \"maybe\"}";
    start("java", () -> serviceTask(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .contains("does not match the JSON Schema")
        .contains("maybe");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * The log names why an answer is invalid, never what the agent answered: its values may be
   * process data. At WARN and above, on a service task and in an agentic turn alike.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"service task", "ad hoc sub process"})
  public void theLogNamesWhyAnAnswerIsInvalidWithoutItsValues(String where) throws IOException {
    answer = "{\"decision\": \"secret-x\"}";
    start("java", () -> where.equals("service task") ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA)));
    // Every logger, the engine's and the job executor's as well.
    Logger logger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    try {
      ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
      TurnSteps.runToTheEnd(engine, pi.getId());
      assertWaitsIn(pi, "invalid");
    } finally {
      logger.detachAppender(appender);
    }

    List<String> logged = new ArrayList<String>();
    for (ILoggingEvent event : appender.list) {
      if (event.getLevel().isGreaterOrEqual(Level.WARN)) {
        StringBuilder line = new StringBuilder(event.getFormattedMessage());
        for (ch.qos.logback.classic.spi.IThrowableProxy thrown = event.getThrowableProxy();
            thrown != null; thrown = thrown.getCause()) {
          line.append(' ').append(thrown.getMessage());
          for (ch.qos.logback.classic.spi.IThrowableProxy suppressed : thrown.getSuppressed()) {
            line.append(' ').append(suppressed.getMessage());
          }
        }
        logged.add(line.toString());
      }
    }
    assertThat(logged).anySatisfy(line -> assertThat(line).contains("enum at schema")
        .contains("activity 'agent'").contains("process instance"));
    assertThat(logged).noneSatisfy(line -> assertThat(line).contains("secret-x"));
  }

  /**
   * A schema whose root is a string makes the answer a String, stored as a plain value, not
   * Java-serialized: a gateway compares it, and Cockpit shows it.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"service task", "ad hoc sub process without output parameters"})
  public void anAnswerOfAStringIsStoredAsAPlainValue(String where) throws IOException {
    String schema = jsonInputs("{\"type\": \"string\", \"enum\": [\"approve\", \"reject\"]}");
    boolean serviceTask = where.equals("service task");
    String variable = serviceTask ? "agentResult" : "agentOutputJson";
    answer = "\"approve\"";
    start("json", () -> serviceTask
        ? process("<serviceTask id='agent' name='Agent'>" + connector(schema, false).replace(
            "</camunda:inputOutput>",
            "<camunda:outputParameter name='agentResult'>${outputJson}</camunda:outputParameter>"
            + "</camunda:inputOutput>") + "</serviceTask>" + INVALID_ANSWER_CAUGHT,
            "${agentResult == 'approve'}")
        : process("<adHocSubProcess id='agent' name='Agent'>" + connector(schema, false)
            + "<userTask id='worker' name='Worker' /></adHocSubProcess>",
            "${agentOutputJson == 'approve'}"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "approved");
    assertThat(engine.getRuntimeService().getVariableTyped(pi.getId(), variable, false)
        .getType()).isEqualTo(org.cibseven.bpm.engine.variable.type.ValueType.STRING);
  }

  /**
   * A string answer longer than a String variable's column holds is stored as an object in an
   * agentic turn (AgenticTurnRunner.storable), and reads back as the String.
   */
  @Test
  public void aLongAnswerOfAStringFitsTheAgentsVariable() throws IOException {
    String schema = jsonInputs("{\"type\": \"string\"}");
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < 5000; i++) {
      text.append('x');
    }
    answer = "\"" + text + "\"";
    start("java", () -> process("<adHocSubProcess id='agent' name='Agent'>"
        + connector(schema, false) + "<userTask id='worker' name='Worker' /></adHocSubProcess>",
        "${agentOutputJson.length() == 5000}"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "approved");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutputJson"))
        .isEqualTo(text.toString());
    assertThat(engine.getRuntimeService().getVariableTyped(pi.getId(), "agentOutputJson", false)
        .getType()).as("not a String, whose column holds 4000 characters at most")
        .isEqualTo(org.cibseven.bpm.engine.variable.type.ValueType.OBJECT);
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /** So is an answer that is no JSON at all. */
  @Test
  public void anAnswerThatIsNoJsonIsACaughtBpmnError() throws IOException {
    answer = "I would approve it.";
    start("java", () -> serviceTask(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .contains("not valid JSON").contains("I would approve it.");
  }

  /** Without the parameter the answer is text, and the model is asked for nothing else. */
  @Test
  public void withoutTheParameterTheAnswerIsText() throws IOException {
    answer = "Approve.";
    start("java", () -> serviceTask(""));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "approved");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .isEqualTo("Approve.");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentResult")).isNull();
    assertThat(requests.get(0).has("response_format")).isFalse();
    assertThat(systemMessage(requests.get(0))).doesNotContain("Give your final answer as JSON");
  }

  /** A schema that is no JSON fails the task before the model is asked. */
  @Test
  public void aSchemaThatIsNoJsonFailsBeforeTheModelIsAsked() throws IOException {
    start("java", () -> serviceTask(jsonInputs("{\"type\": ")));

    assertThatThrownBy(() -> engine.getRuntimeService().startProcessInstanceByKey("structured"))
        .hasMessageContaining("'responseSchema' is not valid JSON");
    assertThat(requests).isEmpty();
  }

  /**
   * The schema may come from a variable, as Spin JSON: it reaches the model and checks the answer
   * as the same schema written out.
   */
  @Test
  public void aSchemaFromASpinJsonVariableIsUsed() throws IOException {
    answer = "{\"decision\": \"maybe\"}";
    start("java", () -> serviceTask("<camunda:inputParameter name='responseSchema'>"
        + "${S(schemaText)}</camunda:inputParameter>"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured",
        Collections.<String, Object>singletonMap("schemaText", SCHEMA));

    assertWaitsIn(pi, "invalid");
    assertThat(requests.get(0).get("response_format").get("json_schema").get("schema"))
        .isEqualTo(JSON.readTree(SCHEMA));
  }

  /**
   * A part of the answer an output parameter takes, such as its list of items, is stored
   * Java-serialized too: under JSON, a map whose first value is a Boolean would not read back.
   */
  @Test
  public void aPartOfTheAnswerAnOutputParameterTakesReadsBack() throws IOException {
    answer = "{\"decision\": \"approve\", \"items\": [{\"approved\": true, \"amount\": 3}]}";
    start("json", () -> serviceTask(jsonInputs(SCHEMA)
        + "<camunda:outputParameter name='items'>${outputJson.items}</camunda:outputParameter>"
        + "<camunda:outputParameter name='first'>${outputJson.items[0]}</camunda:outputParameter>"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "approved");
    assertStoredJavaSerialized(pi, "agentResult", "items", "first");
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .as("all of the instance's variables read back").containsKeys("items", "first");
    assertThat(((Map<?, ?>) engine.getRuntimeService().getVariable(pi.getId(), "first"))
        .get("approved")).isEqualTo(true);
  }

  /**
   * A model asked for JSON is asked for it with every call, also the one that follows the result
   * of a tool it called.
   */
  @Test
  public void theModelIsAskedForJsonAfterAToolResultAsWell() throws IOException {
    replies.add("tool:lookUp");
    start("java", () -> serviceTask(jsonInputs(SCHEMA)
        + "<camunda:inputParameter name='toolClasses'>" + LookUp.class.getName()
        + "</camunda:inputParameter>"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "approved");
    assertThat(requests).hasSize(2);
    for (JsonNode request : requests) {
      assertThat(request.get("response_format").get("type").asText()).isEqualTo("json_schema");
      assertThat(toolNames(request)).as("the tools stay offered with the format")
          .contains("lookUp");
    }
    assertThat(requests.get(1).toString()).as("the second call carries the tool's result")
        .contains("record 42");
  }

  /** A tool of the service task's agent. */
  public static class LookUp {
    @Tool("Looks the application up.")
    public String lookUp() {
      return "record 42";
    }
  }

  // ── agentic ad hoc sub process ─────────────────────────────────────────────

  /** The scope's agent answers in JSON: its fields reach the gateway after the scope. */
  @Test
  public void theAgentOfAnAdHocSubProcessHandsTheParsedAnswerToTheGateway() throws IOException {
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "approved");
    Object result = engine.getRuntimeService().getVariable(pi.getId(), "agentResult");
    assertThat(((Map<?, ?>) result).get("decision")).isEqualTo("approve");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("ended");
    assertThat(requests.get(0).get("response_format").get("type").asText())
        .isEqualTo("json_schema");
    assertThat(engine.getRuntimeService().getVariables(pi.getId())).containsKey("why");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "why")).isNull();
  }

  /**
   * An invalid answer is in the chat log all the same, as the javadoc of
   * {@code PARAM_NAME_RESPONSE_SCHEMA} says: the BPMN error of a service task and the outcome
   * invalidResponse of an agentic turn leave the record of the answer that failed the check.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"service task", "ad hoc sub process"})
  public void anInvalidAnswerIsInTheChatLog(String where) throws IOException {
    answer = "{\"decision\": \"maybe-in-the-log\"}";
    start("java", () -> where.equals("service task") ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    if (!where.equals("service task")) {
      TurnSteps.runToTheEnd(engine, pi.getId());
    }

    assertWaitsIn(pi, "invalid");
    List<org.cibseven.bpm.engine.history.HistoricVariableInstance> chunks = engine
        .getHistoryService().createHistoricVariableInstanceQuery().processInstanceId(pi.getId())
        .variableNameLike(org.cibseven.connect.ai.agent.AgentConnectorConstants
            .AGENT_CONNECTOR_LOG_PREFIX + "agent%")
        .orderByVariableName().asc()
        .list();
    assertThat(chunks).as("the activity's chat log").isNotEmpty();
    StringBuilder log = new StringBuilder();
    for (org.cibseven.bpm.engine.history.HistoricVariableInstance variable : chunks) {
      log.append(variable.getValue());
    }
    assertThat(log.toString()).as("the chat log").contains("maybe-in-the-log");
  }

  /**
   * An answer the model cut off at its output token limit is incomplete JSON: the reason says it
   * was cut off, so nobody looks for the fault in the schema.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"service task", "ad hoc sub process"})
  public void anAnswerCutOffAtTheTokenLimitSaysSo(String where) throws IOException {
    answer = "{\"decision\": \"appr";
    finishReason = "length";
    start("java", () -> where.equals("service task") ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .startsWith(AgentConnectorImpl.CUT_OFF)
        .as("the start of the answer, as for any invalid one")
        .contains("Answer: " + answer);
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * A cut-off answer is incomplete even where what came back parses and matches the schema: it
   * is invalid all the same, and the process does not get it as the answer. On a service task the
   * BPMN error says so; in an agentic turn the outcome is invalidResponse, and the agent's answer
   * variable stays empty.
   */
  @ParameterizedTest(name = "finish reason {0}, {1}")
  @org.junit.jupiter.params.provider.CsvSource({"length, service task",
      "length, ad hoc sub process"})
  public void anAnswerCutOffIsInvalidEvenWhereItMatches(String reason, String where)
      throws IOException {
    answer = "{\"decision\": \"approve\", \"amount\": 120}";
    finishReason = reason;
    boolean serviceTask = where.equals("service task");
    start("java", () -> serviceTask ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .startsWith(AgentConnectorImpl.CUT_OFF).contains("Answer: " + answer);
    if (serviceTask) {
      assertThat(engine.getRuntimeService().getVariables(pi.getId()))
          .as("no answer reached the process").doesNotContainKey("agentResult");
    } else {
      assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentResult")).isNull();
      assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
          .isEqualTo("invalidResponse");
      assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
          .as("the text stays available").isEqualTo(answer);
    }
  }

  /**
   * Only a stop at the token limit or by a content filter counts as cut off: no finish reason, as
   * some OpenAI-compatible servers send, leaves a matching answer valid. (LangChain4j reads a
   * finish reason it does not know as none as well.)
   */
  @ParameterizedTest(name = "finish reason {0}")
  @org.junit.jupiter.params.provider.NullSource
  @ValueSource(strings = {"max_tokens", "eos"})
  public void noFinishReasonLeavesAMatchingAnswerValid(String reason) throws IOException {
    finishReason = reason;
    start("java", () -> serviceTask(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "approved");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "why")).isNull();
  }

  /**
   * An answer while work runs is text, unchecked: cut off, it ends the turn waiting all the same,
   * not with invalidResponse.
   */
  @Test
  public void anAnswerWhileWorkRunsCutOffStillWaits() throws IOException {
    replies.add("tool:worker");
    replies.add("The worker looks");
    finishReason = "length";
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("waiting");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "why")).isNull();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentResult")).isNull();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .as("the cut-off text reached the turn").isEqualTo("The worker looks");
    assertThat(requests).hasSize(2);
    assertThat(requests.get(1).has("response_format")).as("the worker runs").isFalse();
  }

  /** A model that used the whole limit before it answered gives no answer to quote. */
  @ParameterizedTest(name = "{0}, answer \"{1}\"")
  @org.junit.jupiter.params.provider.CsvSource(value = {"service task|", "service task|'  '",
      "ad hoc sub process|", "ad hoc sub process|'  '"}, delimiter = '|')
  public void anEmptyAnswerCutOffAtTheTokenLimitSaysSo(String where, String blank)
      throws IOException {
    answer = (blank == null) ? "" : blank;
    finishReason = "length";
    start("java", () -> where.equals("service task") ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .isEqualTo(AgentConnectorImpl.CUT_OFF);
  }

  /**
   * A reasoning model may spend the whole output token limit thinking and leave no content at
   * all, {@code "content": null}: the reason says it was cut off, with no answer to quote.
   */
  @ParameterizedTest(name = "finish reason {0}, {1}")
  @org.junit.jupiter.params.provider.CsvSource({"length, service task",
      "length, ad hoc sub process"})
  public void anAnswerWithoutContentCutOffSaysSo(String reason, String where) throws IOException {
    answer = null;
    finishReason = reason;
    start("java", () -> where.equals("service task") ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .isEqualTo(AgentConnectorImpl.CUT_OFF);
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * An answer a content filter stopped is a refusal of the provider, responseBlocked, also with
   * an answer JSON Schema: not an invalid answer. By default the call fails like any refused one,
   * and nothing catches invalidResponse.
   */
  @ParameterizedTest(name = "{0}, {1}")
  @org.junit.jupiter.params.provider.CsvSource({"content, service task",
      "no content, service task", "content, ad hoc sub process",
      "no content, ad hoc sub process"})
  public void anAnswerAContentFilterStoppedIsResponseBlocked(String content, String where)
      throws IOException {
    answer = content.equals("content") ? "{\"decision\": \"appr" : null;
    finishReason = "content_filter";
    start("java", () -> where.equals("service task") ? serviceTask(jsonInputs(SCHEMA))
        : adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
      ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
      TurnSteps.runToTheEnd(engine, pi.getId());
    }).hasMessageContaining(org.cibseven.connect.ai.agent.AgentConnector.ERROR_CODE_RESPONSE_BLOCKED)
        .hasMessageNotContaining(AgentConnectorImpl.CUT_OFF);
  }

  /** An answer that does not match ends the turn with the outcome invalidResponse, no incident. */
  @Test
  public void anInvalidAnswerOfTheAgentIsTheOutcomeInvalidResponse() throws IOException {
    answer = "{\"decision\": \"maybe\"}";
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("invalidResponse");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentResult")).isNull();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .isEqualTo(answer);
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .contains("does not match the JSON Schema");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * An invalid answer is no limit: with onLimit=error the scope still ends with the outcome, for the
   * gateway, and no BPMN error reaches the boundary event that catches every error.
   */
  @Test
  public void withOnLimitErrorAnInvalidAnswerIsStillTheOutcome() throws IOException {
    answer = "{\"decision\": \"maybe\"}";
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA) + WHY)
        .replaceFirst("<extensionElements>", "<extensionElements><camunda:properties>"
            + "<camunda:property name='cibseven.agentic.onLimit' value='error' />"
            + "</camunda:properties>")
        .replace("</adHocSubProcess>", "</adHocSubProcess>"
            + "<boundaryEvent id='anyError' attachedToRef='agent'><errorEventDefinition />"
            + "</boundaryEvent>"
            + "<sequenceFlow id='f8' sourceRef='anyError' targetRef='errored' />"
            + "<userTask id='errored' name='Errored' />"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("invalidResponse");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
    // The setting took effect on the scope, so the test does not pass for want of it.
    String definitionId = pi.getProcessDefinitionId();
    Object properties = ((org.cibseven.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl)
        engine.getProcessEngineConfiguration()).getCommandExecutorTxRequired().execute(
            context -> context.getProcessEngineConfiguration().getDeploymentCache()
                .findDeployedProcessDefinitionById(definitionId).findActivity("agent")
                .getProperty(org.cibseven.bpm.engine.impl.bpmn.helper.BpmnProperties
                    .EXTENSION_PROPERTIES.getName()));
    assertThat(((Map<?, ?>) properties).get("cibseven.agentic.onLimit")).isEqualTo("error");
  }

  /** Without output parameters the parsed answer goes to agentOutputJson. */
  @Test
  public void withoutOutputParametersTheParsedAnswerGoesToAgentOutputJson() throws IOException {
    start("json", () -> adHocSubProcessWithoutOutputs(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    Object result = engine.getRuntimeService().getVariable(pi.getId(), "agentOutputJson");
    assertThat(((Map<?, ?>) result).get("decision")).isEqualTo("approve");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("ended");
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .as("there, and null for a valid answer").containsEntry("agentInvalidResponseReason", null);
  }

  /** Without output parameters the reason an answer is invalid goes to its own variable. */
  @Test
  public void withoutOutputParametersTheReasonGoesToAgentInvalidResponseReason()
      throws IOException {
    answer = "{\"decision\": \"maybe\"}";
    start("json", () -> adHocSubProcessWithoutOutputs(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("invalidResponse");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutputJson")).isNull();
    String reason = (String) engine.getRuntimeService()
        .getVariable(pi.getId(), "agentInvalidResponseReason");
    assertThat(reason).isNotNull().contains(" Answer: ");
    assertThat(reason.substring(0, reason.indexOf(" Answer: ")))
        .as("the schema's complaint itself, before the excerpt of the answer")
        .contains("does not match the JSON Schema").contains("#/decision");
    assertThat(reason).as("the start of the answer").endsWith(" Answer: " + answer);
  }

  /**
   * The answer and a part of it reach their variables Java-serialized, so they read back under
   * JSON even with a Boolean as the first value.
   */
  @Test
  public void theAgentsAnswerIsStoredJavaSerialized() throws IOException {
    answer = "{\"approved\": true, \"decision\": \"approve\", \"items\": [{\"approved\": true}]}";
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA)
        + "<camunda:outputParameter name='items'>${outputJson.items}</camunda:outputParameter>"));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "approved");
    assertStoredJavaSerialized(pi, "agentResult", "items");
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .as("all of the instance's variables read back").containsKeys("agentResult", "items");
  }

  @Test
  public void withoutOutputParametersTheAnswerIsStoredJavaSerialized() throws IOException {
    answer = "{\"approved\": true, \"decision\": \"approve\"}";
    start("json", () -> adHocSubProcessWithoutOutputs(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "approved");
    assertStoredJavaSerialized(pi, "agentOutputJson");
    assertThat(engine.getRuntimeService().getVariables(pi.getId())).containsKey("agentOutputJson");
  }

  /**
   * Without output parameters, agentOutputJson is there and null after a turn that ends in text
   * while work runs, and holds the answer of the turn that ends the work.
   */
  @Test
  public void agentOutputJsonIsNullWhileWorkRunsAndHoldsTheFinalAnswer() throws IOException {
    replies.add("tool:worker");
    replies.add("The worker looks at it.");
    start("json", () -> adHocSubProcessWithoutOutputs(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("waiting");
    assertThat(engine.getRuntimeService().getVariables(pi.getId())).containsKey("agentOutputJson");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutputJson")).isNull();

    engine.getTaskService().complete(engine.getTaskService().createTaskQuery()
        .processInstanceId(pi.getId()).taskDefinitionKey("worker").singleResult().getId());
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("ended");
    assertWaitsIn(pi, "approved");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
    // JSON, text, JSON again: the system message changed twice and stayed first.
    assertThat(requests).hasSize(3);
    assertThat(requests.get(0).has("response_format")).isTrue();
    assertThat(systemMessage(requests.get(0))).contains("Give your final answer as JSON");
    assertThat(requests.get(1).has("response_format")).isFalse();
    assertThat(systemMessage(requests.get(1))).doesNotContain("Give your final answer as JSON");
    assertThat(requests.get(2).has("response_format")).isTrue();
    assertThat(systemMessage(requests.get(2))).contains("Give your final answer as JSON");
    for (JsonNode request : requests) {
      assertThat(request.get("messages").get(0).get("role").asText()).isEqualTo("system");
      int systemMessages = 0;
      for (JsonNode message : request.get("messages")) {
        if ("system".equals(message.get("role").asText())) {
          systemMessages++;
        }
      }
      assertThat(systemMessages).isEqualTo(1);
    }
  }

  /**
   * Only the answer that ends the agent's work is JSON (variant A): while work it started runs,
   * the model is not asked for JSON, its text answer is not checked, and the turn is waiting.
   */
  @Test
  public void anAnswerWhileWorkRunsIsTextAndTheTurnWaits() throws IOException {
    replies.add("tool:worker");
    replies.add("The worker looks at it.");
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA) + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("waiting");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .isEqualTo("The worker looks at it.");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentResult")).isNull();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "why")).isNull();
    assertThat(requests).hasSize(2);
    assertThat(requests.get(0).has("response_format"))
        .as("nothing ran yet: the answer could end the work").isTrue();
    assertThat(toolNames(requests.get(0))).as("the scope's tools stay offered with the format")
        .contains("worker");
    assertThat(requests.get(1).has("response_format")).as("the worker runs").isFalse();
    assertThat(systemMessage(requests.get(1))).doesNotContain("Give your final answer as JSON");
    // The system message changes with the format, and stays first: a chat template such as
    // Llama's or Mistral's refuses one after other messages.
    for (JsonNode request : requests) {
      assertThat(request.get("messages").get(0).get("role").asText()).isEqualTo("system");
    }
  }

  /**
   * agentOutputJson is the variable of the agent with a schema: a later agentic scope of the
   * instance without one, or with the parameter left empty, leaves it alone.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"no parameter", "an empty parameter"})
  public void aLaterScopeWithoutASchemaLeavesAgentOutputJsonAlone(String second)
      throws IOException {
    ProcessInstance pi = runTwoScopes(second.equals("no parameter") ? ""
        : "<camunda:inputParameter name='responseSchema'></camunda:inputParameter>");

    assertWaitsIn(pi, "approved");
  }

  /**
   * A schema in an expression counts from the model on, whatever it resolves to: a later scope
   * whose expression resolves to no schema answers in text, and its agentOutputJson is null.
   */
  @Test
  public void aLaterScopeWithASchemaExpressionOfNoSchemaClearsAgentOutputJson()
      throws IOException {
    ProcessInstance pi = runTwoScopes(
        "<camunda:inputParameter name='responseSchema'>${noSchema}</camunda:inputParameter>");

    assertWaitsIn(pi, "rejected");
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .containsEntry("agentOutputJson", null);
  }

  /** A scope with a schema that answers, then a second scope with {@code secondInputs}. */
  private ProcessInstance runTwoScopes(String secondInputs) throws IOException {
    replies.add("{\"decision\": \"approve\"}");
    answer = "Done.";
    start("json", () -> process("<adHocSubProcess id='agent' name='Agent'>"
        + connector(jsonInputs(SCHEMA), false)
        + "<userTask id='worker' name='Worker' /></adHocSubProcess>"
        + "<sequenceFlow id='f0' sourceRef='agent' targetRef='second' />"
        + "<adHocSubProcess id='second' name='Second'>" + connector(secondInputs, false)
        + "<userTask id='worker2' name='Worker' /></adHocSubProcess>",
        "${agentOutputJson.decision == 'approve'}").replace("sourceRef='agent' targetRef='decided'",
        "sourceRef='second' targetRef='decided'"));

    Map<String, Object> variables = new LinkedHashMap<String, Object>();
    variables.put("noSchema", null);
    ProcessInstance pi =
        engine.getRuntimeService().startProcessInstanceByKey("structured", variables);
    TurnSteps.runToTheEnd(engine, pi.getId());
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .isEqualTo("Done.");
    return pi;
  }

  /** After completeScope as well: the scope completes, and the outcome says the answer is bad. */
  @Test
  public void anInvalidAnswerAfterCompleteScopeIsInvalidResponse() throws IOException {
    replies.add("tool:completeScope");
    answer = "{\"decision\": \"maybe\"}";
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("invalidResponse");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /** At a limit, ${outputJson} resolves to null: no incident, and the outcome is the limit. */
  @Test
  public void atALimitTheParsedAnswerIsNull() throws IOException {
    replies.add("tool:worker");
    start("json", () -> withModelCallLimit(adHocSubProcess(jsonInputs(SCHEMA) + WHY)));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("callLimit");
    assertThat(engine.getRuntimeService().getVariables(pi.getId()))
        .containsKeys("agentResult", "why");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentResult")).isNull();
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "why")).isNull();
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * Without output parameters, agentOutputJson is there from the first turn on, null at a limit,
   * so a gateway that reads it finds it.
   */
  @Test
  public void atALimitInTheFirstTurnAgentOutputJsonIsThereAndNull() throws IOException {
    replies.add("tool:worker");
    start("json", () -> withModelCallLimit(adHocSubProcessWithoutOutputs(jsonInputs(SCHEMA))));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("callLimit");
    assertThat(engine.getRuntimeService().getVariables(pi.getId())).containsKey("agentOutputJson");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutputJson")).isNull();
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  // ── an answer cut at the output token limit ────────────────────────────────

  /** The start of a JSON answer, where the output token limit cut it. */
  private static final String CUT_ANSWER = "{\"decision\": \"appr";

  private static final String MAX_OUTPUT_TOKENS_5 =
      "<camunda:inputParameter name='maxOutputTokens'>5</camunda:inputParameter>";

  /** Asks the Responses API. */
  private static final String RESPONSES_API =
      "<camunda:inputParameter name='reasoningSummary'>auto</camunda:inputParameter>";

  /**
   * A JSON answer the output token limit cut is no JSON. The BPMN error says first that the limit
   * cut it, with the field and its value, so the modeler sees what to change; then the parser's
   * reason.
   */
  @Test
  public void aJsonAnswerCutAtTheTokenLimitSaysSoInTheBpmnError() throws IOException {
    answer = CUT_ANSWER;
    finishReason = "length";
    start("java", () -> serviceTask(jsonInputs(SCHEMA) + MAX_OUTPUT_TOKENS_5));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .startsWith(AgentConnectorImpl.CUT_OFF);
    assertThat(requests.get(0).get("max_completion_tokens").asInt()).isEqualTo(5);
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /**
   * On the Responses API the answer is incomplete for its output limit. Without a limit set, the
   * model's own cut it, and the field alone is named.
   */
  @Test
  public void aJsonAnswerCutAtTheTokenLimitOnTheResponsesApiSaysSo() throws IOException {
    answer = CUT_ANSWER;
    finishReason = "length";
    start("java", () -> serviceTask(jsonInputs(SCHEMA) + RESPONSES_API));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");

    assertWaitsIn(pi, "invalid");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .startsWith(AgentConnectorImpl.CUT_OFF);
    assertThat(paths).containsExactly("/v1/responses");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /** The agent of an agentic ad hoc sub process: the reason of its outcome says so. */
  @Test
  public void anAgentsJsonAnswerCutAtTheTokenLimitSaysSoInItsReason() throws IOException {
    answer = CUT_ANSWER;
    finishReason = "length";
    start("json", () -> adHocSubProcess(jsonInputs(SCHEMA) + MAX_OUTPUT_TOKENS_5 + WHY));

    ProcessInstance pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    TurnSteps.runToTheEnd(engine, pi.getId());

    assertWaitsIn(pi, "invalid");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutcome"))
        .isEqualTo("invalidResponse");
    assertThat((String) engine.getRuntimeService().getVariable(pi.getId(), "why"))
        .startsWith(AgentConnectorImpl.CUT_OFF);
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
  }

  /** A text answer the limit cut goes on as it is; the log says it was cut, and where. */
  @Test
  public void aTextAnswerCutAtTheTokenLimitGoesOnAndTheLogSaysSo() throws IOException {
    answer = "Appro";
    finishReason = "length";
    start("java", () -> serviceTask(MAX_OUTPUT_TOKENS_5));
    Logger logger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
    appender.start();
    logger.addAppender(appender);
    ProcessInstance pi;
    try {
      pi = engine.getRuntimeService().startProcessInstanceByKey("structured");
    } finally {
      logger.detachAppender(appender);
    }

    assertWaitsIn(pi, "rejected");
    assertThat(engine.getRuntimeService().getVariable(pi.getId(), "agentOutput"))
        .isEqualTo("Appro");
    assertThat(engine.getRuntimeService().createIncidentQuery().count()).isZero();
    List<String> warnings = new ArrayList<String>();
    for (ILoggingEvent event : appender.list) {
      if (event.getLevel() == Level.WARN) {
        warnings.add(event.getFormattedMessage());
      }
    }
    assertThat(warnings).anySatisfy(line -> assertThat(line)
        .startsWith("The model's answer was cut at the output token limit (Max output tokens: 5):"
            + " the task gets it as it is")
        .contains("activity 'agent'").contains("process instance '" + pi.getId() + "'"));
  }

  // ── helpers ────────────────────────────────────────────────────────────────

  /** Maps why the answer is invalid, null when it is not. */
  private static final String WHY =
      "<camunda:outputParameter name='why'>${invalidResponseReason}</camunda:outputParameter>";

  /** The scope allows the model one call per turn. */
  private static String withModelCallLimit(String model) {
    return model.replaceFirst("<extensionElements>", "<extensionElements><camunda:properties>"
        + "<camunda:property name='cibseven.agentic.maxModelCalls' value='1' />"
        + "</camunda:properties>");
  }

  private void assertStoredJavaSerialized(ProcessInstance pi, String... names) {
    for (String name : names) {
      ObjectValue stored = (ObjectValue) engine.getRuntimeService()
          .getVariableTyped(pi.getId(), name, false);
      assertThat(stored.getSerializationDataFormat()).as(name)
          .isEqualTo(Variables.SerializationDataFormats.JAVA.getName());
    }
  }

  private static String jsonInputs(String schema) {
    return "<camunda:inputParameter name='responseSchema'>" + xml(schema)
        + "</camunda:inputParameter>";
  }

  private static String xml(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  private String connector(String moreInputs, boolean withOutputs) {
    return "<extensionElements><camunda:connector>"
        + "<camunda:connectorId>cibseven-ai-agent</camunda:connectorId>"
        + "<camunda:inputOutput>"
        + "<camunda:inputParameter name='agentName'>Pruefer</camunda:inputParameter>"
        + "<camunda:inputParameter name='message'>Entscheide den Antrag.</camunda:inputParameter>"
        + "<camunda:inputParameter name='model'>stub</camunda:inputParameter>"
        + "<camunda:inputParameter name='apiKey'>stub-key</camunda:inputParameter>"
        + "<camunda:inputParameter name='baseUrl'>http://127.0.0.1:"
        + stub.getAddress().getPort() + "/v1</camunda:inputParameter>"
        + moreInputs
        + (withOutputs
            ? "<camunda:outputParameter name='agentOutput'>${output}</camunda:outputParameter>"
              + "<camunda:outputParameter name='agentResult'>${outputJson}</camunda:outputParameter>"
              + "<camunda:outputParameter name='agentOutcome'>${outcome}</camunda:outputParameter>"
            : "")
        + "</camunda:inputOutput>"
        + "</camunda:connector></extensionElements>";
  }

  /** The boundary event on the service task that catches invalidResponse, to the task Invalid. */
  private static final String INVALID_ANSWER_CAUGHT =
      "<boundaryEvent id='invalidAnswer' attachedToRef='agent'>"
      + "<errorEventDefinition errorRef='invalidResponse' camunda:errorMessageVariable='why' />"
      + "</boundaryEvent>"
      + "<sequenceFlow id='f9' sourceRef='invalidAnswer' targetRef='invalid' />";

  /** A service task, a boundary event for invalidResponse, and a gateway on the decision. */
  private String serviceTask(String moreInputs) {
    String connector = connector(moreInputs, false).replace("</camunda:inputOutput>",
        "<camunda:outputParameter name='agentOutput'>${output}</camunda:outputParameter>"
        + "<camunda:outputParameter name='agentResult'>${outputJson}</camunda:outputParameter>"
        + "</camunda:inputOutput>");
    return process("<serviceTask id='agent' name='Agent'>" + connector + "</serviceTask>"
        + INVALID_ANSWER_CAUGHT,
        "${agentResult == null ? agentOutput == 'Approve.' : agentResult.decision == 'approve'}");
  }

  private String adHocSubProcess(String moreInputs) {
    return process("<adHocSubProcess id='agent' name='Agent'>" + connector(moreInputs, true)
        + "<userTask id='worker' name='Worker' /></adHocSubProcess>",
        "${agentOutcome == 'invalidResponse' ? false : agentResult.decision == 'approve'}",
        "${agentOutcome == 'invalidResponse'}");
  }

  private String adHocSubProcessWithoutOutputs(String moreInputs) {
    return process("<adHocSubProcess id='agent' name='Agent'>" + connector(moreInputs, false)
        + "<userTask id='worker' name='Worker' /></adHocSubProcess>",
        "${agentOutputJson.decision == 'approve'}");
  }

  private static String process(String agent, String approved) {
    return process(agent, approved, "${false}");
  }

  /** The agent, then a gateway: approved, invalid, or rejected by default. */
  private static String process(String agent, String approved, String invalid) {
    return "<?xml version='1.0' encoding='UTF-8'?>"
        + "<definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL'"
        + " xmlns:xsi='http://www.w3.org/2001/XMLSchema-instance'"
        + " xmlns:camunda='http://camunda.org/schema/1.0/bpmn'"
        + " targetNamespace='http://cibseven.org/structured-answer'>"
        + "<error id='invalidResponse' errorCode='invalidResponse' />"
        + "<process id='structured' isExecutable='true'>"
        + "<startEvent id='start' />"
        + "<sequenceFlow id='f1' sourceRef='start' targetRef='agent' />"
        + agent
        + "<sequenceFlow id='f2' sourceRef='agent' targetRef='decided' />"
        + "<exclusiveGateway id='decided' default='f5' />"
        + "<sequenceFlow id='f3' sourceRef='decided' targetRef='approved'>"
        + "<conditionExpression xsi:type='tFormalExpression'>" + approved
        + "</conditionExpression></sequenceFlow>"
        + "<sequenceFlow id='f4' sourceRef='decided' targetRef='invalid'>"
        + "<conditionExpression xsi:type='tFormalExpression'>" + invalid
        + "</conditionExpression></sequenceFlow>"
        + "<sequenceFlow id='f5' sourceRef='decided' targetRef='rejected' />"
        + "<userTask id='approved' name='Approved' />"
        + "<userTask id='rejected' name='Rejected' />"
        + "<userTask id='invalid' name='Invalid' />"
        + "</process>"
        + "</definitions>";
  }

  private void assertWaitsIn(ProcessInstance pi, String taskKey) {
    assertThat(engine.getTaskService().createTaskQuery().processInstanceId(pi.getId())
        .singleResult().getTaskDefinitionKey()).isEqualTo(taskKey);
  }

  /** The names of the tools a request to the chat completions endpoint offers. */
  private static List<String> toolNames(JsonNode request) {
    List<String> names = new ArrayList<String>();
    for (JsonNode tool : request.path("tools")) {
      names.add(tool.path("function").path("name").asText());
    }
    return names;
  }

  private static String systemMessage(JsonNode request) {
    for (JsonNode message : request.get("messages")) {
      if ("system".equals(message.get("role").asText())) {
        return message.get("content").asText();
      }
    }
    return "";
  }

  private void start(String defaultFormat, java.util.function.Supplier<String> modelOf)
      throws IOException {
    stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    stub.createContext("/v1/chat/completions", this::answer);
    stub.createContext("/v1/responses", this::answerOnTheResponsesApi);
    stub.start();
    // Built now, with the stub's port in it.
    String model = modelOf.get();
    StandaloneInMemProcessEngineConfiguration configuration =
        new StandaloneInMemProcessEngineConfiguration();
    configuration.setProcessEngineName("structured-answer");
    configuration.setJdbcUrl("jdbc:h2:mem:structured-answer;DB_CLOSE_DELAY=-1");
    configuration.setJobExecutorActivate(false);
    configuration.setHistory(ProcessEngineConfiguration.HISTORY_FULL);
    configuration.setHistoryTimeToLive("P30D");
    if ("json".equals(defaultFormat)) {
      configuration.setDefaultSerializationFormat(Variables.SerializationDataFormats.JSON.getName());
    }
    List<ProcessEnginePlugin> plugins = new ArrayList<ProcessEnginePlugin>();
    plugins.add(new ConnectProcessEnginePlugin());
    plugins.add(new AiOutputMarkerReadBackTest.SpinWithMapTypeDetector());
    configuration.setProcessEnginePlugins(plugins);
    engine = configuration.buildProcessEngine();
    engine.getRepositoryService().createDeployment()
        .addString("structured.bpmn20.xml", model).deploy();
  }

  private void answer(HttpExchange exchange) throws IOException {
    requests.add(JSON.readTree(exchange.getRequestBody()));
    paths.add(exchange.getRequestURI().getPath());
    String reply;
    synchronized (replies) {
      reply = replies.isEmpty() ? answer : replies.poll();
    }
    Map<String, Object> message = new LinkedHashMap<String, Object>();
    message.put("role", "assistant");
    Map<String, Object> choice = new LinkedHashMap<String, Object>();
    choice.put("index", 0);
    if (reply != null && reply.startsWith("tool:")) {
      Map<String, Object> function = new LinkedHashMap<String, Object>();
      function.put("name", reply.substring("tool:".length()));
      function.put("arguments", "{}");
      Map<String, Object> call = new LinkedHashMap<String, Object>();
      call.put("id", "call-" + requests.size());
      call.put("type", "function");
      call.put("function", function);
      message.put("content", null);
      message.put("tool_calls", Collections.singletonList(call));
      choice.put("finish_reason", "tool_calls");
    } else {
      message.put("content", reply);
      choice.put("finish_reason", finishReason);
    }
    choice.put("message", message);
    Map<String, Object> usage = new LinkedHashMap<String, Object>();
    usage.put("prompt_tokens", 1);
    usage.put("completion_tokens", 1);
    usage.put("total_tokens", 2);
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("id", "c");
    body.put("object", "chat.completion");
    body.put("created", 1);
    body.put("model", "stub");
    body.put("choices", Collections.singletonList(choice));
    body.put("usage", usage);
    byte[] payload = JSON.writeValueAsBytes(body);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }

  /**
   * The answer on the Responses API: text only. An answer the limit cut is {@code incomplete}, for
   * {@code max_output_tokens}.
   */
  private void answerOnTheResponsesApi(HttpExchange exchange) throws IOException {
    requests.add(JSON.readTree(exchange.getRequestBody()));
    paths.add(exchange.getRequestURI().getPath());
    boolean cut = "length".equals(finishReason);
    String status = cut ? "incomplete" : "completed";
    Map<String, Object> text = new LinkedHashMap<String, Object>();
    text.put("type", "output_text");
    text.put("text", answer);
    text.put("annotations", Collections.emptyList());
    Map<String, Object> message = new LinkedHashMap<String, Object>();
    message.put("type", "message");
    message.put("id", "m1");
    message.put("status", status);
    message.put("role", "assistant");
    message.put("content", Collections.singletonList(text));
    Map<String, Object> usage = new LinkedHashMap<String, Object>();
    usage.put("input_tokens", 1);
    usage.put("output_tokens", 1);
    usage.put("total_tokens", 2);
    Map<String, Object> body = new LinkedHashMap<String, Object>();
    body.put("id", "resp_1");
    body.put("object", "response");
    body.put("created_at", 1);
    body.put("status", status);
    if (cut) {
      body.put("incomplete_details", Collections.singletonMap("reason", "max_output_tokens"));
    }
    body.put("model", "stub");
    body.put("output", Collections.singletonList(message));
    body.put("usage", usage);
    byte[] payload = JSON.writeValueAsBytes(body);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, payload.length);
    try (OutputStream out = exchange.getResponseBody()) {
      out.write(payload);
    }
  }
}
