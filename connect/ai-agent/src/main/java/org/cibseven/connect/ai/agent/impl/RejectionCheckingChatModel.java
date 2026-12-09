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

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.Capability;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;

/**
 * The connector's model, which turns the provider refusing a call into a
 * {@link ModelRejectedException}: blocked for what it holds, or too long for the context window
 * ({@link ModelRejections}). A setting the model does not take becomes an
 * {@link AgentConnectorException} whose message names the field of the element template that
 * sets it ({@link ModelRejections#refusedSetting}); the provider's exception is its cause.
 *
 * <p>Checked here, where each model call returns, because this is the one place that sees every
 * call before anything acts on its answer. AI Services runs the tools an answer calls and checks
 * the answer against a JSON schema after this; an answer the content filter stopped, with no text
 * or with half of one, would pass on as if it were the model's answer. A listener cannot do it:
 * LangChain4j logs and ignores what a listener throws.
 *
 * <p>The model it wraps does the call: its own {@code chat} fires its listeners, which write the
 * chat log, so the call is in the log as the provider answered it, also when it ends here.
 *
 * <p>One per invocation of the connector, and the refusal it throws is marked with it
 * ({@link ModelRejectedException#thrownBy(Object)}). An AI agent task that runs as a tool of an
 * agent throws its refusal through the agent's call; the agent's invocation knows by the mark
 * that the refusal is not its own.
 *
 * <p>It counts the calls of the invocation that the provider answered ({@link #answeredACall}):
 * the invocation puts the conversation back on a refusal only where none was answered before it.
 */
final class RejectionCheckingChatModel implements ChatModel {

  private final ChatModel delegate;

  /** The model calls of this invocation the provider answered, and that were no refusal. */
  private int answered;

  RejectionCheckingChatModel(ChatModel delegate) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
  }

  /**
   * Whether a model call of this invocation was answered before: then a refused call was not the
   * first, and the conversation holds what took place since, the tool calls that ran and their
   * results.
   */
  boolean answeredACall() {
    return answered > 0;
  }

  @Override
  public ChatResponse chat(ChatRequest request) {
    return checked(() -> delegate.chat(request));
  }

  @Override
  public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
    return checked(() -> delegate.chat(request, options));
  }

  @Override
  public ChatResponse doChat(ChatRequest request) {
    return delegate.doChat(request);
  }

  @Override
  public ChatRequestParameters defaultRequestParameters() {
    return delegate.defaultRequestParameters();
  }

  @Override
  public Set<Capability> supportedCapabilities() {
    return delegate.supportedCapabilities();
  }

  @Override
  public ModelProvider provider() {
    return delegate.provider();
  }

  @Override
  public List<ChatModelListener> listeners() {
    return delegate.listeners();
  }

  private ChatResponse checked(Supplier<ChatResponse> call) {
    ChatResponse response;
    try {
      response = call.get();
    } catch (RuntimeException failure) {
      ModelRejectedException rejected = ModelRejections.of(failure);
      if (rejected != null) {
        throw rejected.markThrownBy(this);
      }
      AgentConnectorException refusedSetting = ModelRejections.refusedSetting(failure);
      if (refusedSetting != null) {
        throw refusedSetting;
      }
      throw failure;
    }
    ModelRejectedException rejected = ModelRejections.of(response);
    if (rejected != null) {
      throw rejected.markThrownBy(this);
    }
    answered++;
    return response;
  }
}
