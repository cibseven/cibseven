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
 * <p>{@link ModelRejections} decides what is such a refusal.
 */
public class ModelRejectedException extends AgentConnectorException {

  private final String code;
  private final String reason;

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

  private static String messageOf(String code, String reason) {
    if (AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED.equals(code)) {
      return "The request does not fit the model's context window (" + code + "): " + reason;
    }
    return "The model provider blocked the request or the answer (" + code + "): " + reason;
  }
}
