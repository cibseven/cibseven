/*
 * Copyright CIB software GmbH and/or licensed to CIB software GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. CIB software licenses this file to you under the Apache License,
 * Version 2.0; you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.cibseven.connect.ai.agent.agentic;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.cibseven.connect.ai.agent.AgentConnector;

/**
 * How a turn ended, for the process to branch on (CIB7-2151).
 *
 * <p>Every turn that ends writes one of these next to its answer: under {@link #OUTCOME} in the
 * response the output parameters read, so {@code ${outcome}} maps it, and to
 * {@link #DEFAULT_VARIABLE} when the connector has no output parameters. The answer stays the
 * text for people; this is what a gateway after the scope reads.
 *
 * <p>A limit is no failure by default: the scope ends as after any turn, once nothing runs, and
 * the process goes on. With {@link #ON_LIMIT_PROPERTY} set to {@link #ON_LIMIT_ERROR} the scope
 * ends with a BPMN error instead, its code the outcome, which a boundary event on the scope
 * catches.
 *
 * <p>A model call the provider refuses fails the step by default, as any failed model call: the
 * job is retried and ends in an incident. With {@link #ON_MODEL_REFUSAL_PROPERTY} set to
 * {@link #ON_MODEL_REFUSAL_OUTCOME} the turn ends instead, its outcome
 * {@link #RESPONSE_BLOCKED} or {@link #CONTEXT_WINDOW_EXCEEDED}, and the agent is not asked again
 * in this entry of the scope: work it started still finishes, then the scope ends. These two are
 * no limits, so {@link #ON_LIMIT_PROPERTY} does not make them a BPMN error.
 */
public final class AgenticOutcome {

  /** The response key, next to {@code output} and {@code outputAiMeta}. */
  public static final String OUTCOME = "outcome";

  /** Where the outcome goes without output parameters, as the answer goes to agentOutput. */
  public static final String DEFAULT_VARIABLE = "agentOutcome";

  /** The agent called {@code completeScope}: the scope ends now, or once what still runs ends. */
  public static final String COMPLETED = "completed";

  /** The agent answered and nothing it started is running: the scope ends without being asked. */
  public static final String ENDED = "ended";

  /** The agent answered while work it started still runs: the scope waits for the next turn. */
  public static final String WAITING = "waiting";

  /** {@code cibseven.agentic.maxTurns} was reached: the agent is not asked again. */
  public static final String TURN_LIMIT = "turnLimit";

  /** {@code cibseven.agentic.maxTurnsTotal} was reached across the scope's entries. */
  public static final String TOTAL_TURN_LIMIT = "totalTurnLimit";

  /** {@code cibseven.agentic.maxModelCalls} was reached within one turn. */
  public static final String CALL_LIMIT = "callLimit";

  /**
   * The agent answered, but not with the JSON its connector's {@code responseSchema} asked for: no
   * JSON, none that matches {@code responseSchema}, or an answer the model cut off, at its output
   * token limit or by a content filter, also where what came back matches (CIB7-2170). The answer
   * stays the text in {@code output}, {@code outputJson} is null. Only the answer that ends the
   * agent's work is checked, so this takes the place of {@link #COMPLETED} and {@link #ENDED}; an
   * answer while work runs is text, and the outcome {@link #WAITING}. The scope goes on as after
   * them. No limit, so {@link #ON_LIMIT_PROPERTY} does not make it a BPMN error.
   */
  public static final String INVALID_RESPONSE =
      org.cibseven.connect.ai.agent.AgentConnector.ERROR_CODE_INVALID_RESPONSE;

  /**
   * The provider refused a model call of the turn for what it holds: its content filter, a
   * gateway's guardrail, or the model's own refusal. Only with {@link #ON_MODEL_REFUSAL_OUTCOME};
   * the reason the provider gave is under {@code modelRefusalReason}. The answer says the agent
   * was not asked again.
   */
  public static final String RESPONSE_BLOCKED = AgentConnector.ERROR_CODE_RESPONSE_BLOCKED;

  /**
   * A model call of the turn did not fit the model's context window, as the provider said. Only
   * with {@link #ON_MODEL_REFUSAL_OUTCOME}, as {@link #RESPONSE_BLOCKED}.
   */
  public static final String CONTEXT_WINDOW_EXCEEDED =
      AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED;

  /** The outcomes that are a limit, each a BPMN error code with {@link #ON_LIMIT_ERROR}. */
  public static final List<String> LIMITS =
      Collections.unmodifiableList(Arrays.asList(TURN_LIMIT, TOTAL_TURN_LIMIT, CALL_LIMIT));

  /** {@code camunda:property} on the scope: what a limit does to the scope. */
  public static final String ON_LIMIT_PROPERTY =
      AgenticAdHocParseListener.PROPERTY_PREFIX + "onLimit";

  /** The default: the scope ends as after any turn, and the outcome says which limit. */
  public static final String ON_LIMIT_CONTINUE = "continue";

  /** The scope ends with a BPMN error whose code is the outcome. */
  public static final String ON_LIMIT_ERROR = "error";

  /** {@code camunda:property} on the scope: what a model call the provider refuses does. */
  public static final String ON_MODEL_REFUSAL_PROPERTY =
      AgenticAdHocParseListener.PROPERTY_PREFIX + "onModelRefusal";

  /**
   * The default: the step fails as any failed model call does, is retried, and ends in an
   * incident.
   */
  public static final String ON_MODEL_REFUSAL_INCIDENT = AgentConnector.ON_MODEL_REFUSAL_INCIDENT;

  /**
   * The turn ends with the outcome {@link #RESPONSE_BLOCKED} or {@link #CONTEXT_WINDOW_EXCEEDED},
   * and the scope once nothing runs in it any more.
   */
  public static final String ON_MODEL_REFUSAL_OUTCOME = "outcome";

  /**
   * Where the last outcome is kept in the step's map, for a turn that ends the scope later: the
   * response key, so the outcome has one name wherever it is kept.
   */
  static final String STATE_KEY = OUTCOME;

  private AgenticOutcome() {
    // constants and checks only
  }

  public static boolean isLimit(Object outcome) {
    return outcome != null && LIMITS.contains(outcome.toString());
  }
}
