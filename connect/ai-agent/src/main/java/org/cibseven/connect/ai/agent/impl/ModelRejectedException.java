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

import org.cibseven.connect.ai.agent.AgentConnector;

/**
 * A model call the provider refused: the provider blocked the request or the answer
 * ({@link AgentConnector#ERROR_CODE_RESPONSE_BLOCKED}), or the request does not fit the model's
 * context window ({@link AgentConnector#ERROR_CODE_CONTEXT_WINDOW_EXCEEDED}).
 *
 * <p>An {@link AgentConnectorException}, so by default it fails the job as any failed model call
 * does: the job is retried and ends in an incident. A service task whose
 * {@link AgentConnector#PARAM_NAME_ON_MODEL_REFUSAL} is
 * {@link AgentConnector#ON_MODEL_REFUSAL_ERROR} throws the code as a BPMN error instead, and an
 * agentic ad hoc sub process whose {@code cibseven.agentic.onModelRefusal} is {@code outcome} ends
 * the turn with it. Its message names the code and gives the provider's own short message, never
 * the whole body of the provider's answer. The provider's exception, where there was one, is the
 * cause.
 *
 * <p>Only the invocation of the connector whose model refused acts on it so. An AI agent task
 * that runs as a tool of an agent throws its refusal through the agent's own call; the agent
 * tells it from its own by the model that threw it ({@link #thrownBy(Object)}), and fails as for
 * any failed tool.
 *
 * <p>{@link ModelRejections} decides what is such a refusal.
 */
public class ModelRejectedException extends AgentConnectorException {

  private final String code;
  private final String reason;
  /** The model of the invocation that threw it, the connector's wrapper; not serialized. */
  private transient Object thrower;

  /**
   * @param code   {@link AgentConnector#ERROR_CODE_RESPONSE_BLOCKED} or
   *               {@link AgentConnector#ERROR_CODE_CONTEXT_WINDOW_EXCEEDED}
   * @param reason the provider's own short message, at most {@link ModelRejections#MAX_REASON}
   *               characters
   * @param cause  the provider's exception, or {@code null} when the provider answered
   */
  ModelRejectedException(String code, String reason, Throwable cause) {
    super(messageOf(code, reason), cause);
    this.code = code;
    this.reason = reason;
  }

  /**
   * {@link AgentConnector#ERROR_CODE_RESPONSE_BLOCKED} or
   * {@link AgentConnector#ERROR_CODE_CONTEXT_WINDOW_EXCEEDED}.
   */
  public String code() {
    return code;
  }

  /** The provider's own short message: what it said about the refusal, or the model's refusal. */
  public String reason() {
    return reason;
  }

  /** Marks it as thrown by {@code model}, the model of one invocation of the connector. */
  ModelRejectedException markThrownBy(Object model) {
    this.thrower = model;
    return this;
  }

  /**
   * Whether {@code model} threw it: the model of the invocation that asks. {@code false} for the
   * refusal of a tool's own model call, which reaches the agent through its call.
   */
  boolean thrownBy(Object model) {
    return thrower != null && thrower == model;
  }

  private static String messageOf(String code, String reason) {
    if (AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED.equals(code)) {
      return "The request does not fit the model's context window (" + code + "): " + reason;
    }
    return "The model provider blocked the request or the answer (" + code + "): " + reason;
  }
}
