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

import java.util.ArrayList;
import java.util.List;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.memory.ChatMemory;

/**
 * Hands out the messages of a {@link ChatMemory} with its system message first.
 *
 * <p>{@code MessageWindowChatMemory} with {@code alwaysKeepSystemMessageFirst} puts a
 * system message that differs from the stored one at the start, but leaves an equal
 * one where it is. A conversation stored before that flag was set may hold its system
 * message after other messages, and a chat template such as Llama's or Mistral's
 * refuses a request that sends it there. Where the first message is a system message, nothing is
 * moved. Otherwise the first system message found is moved to the front. Any further one stays
 * where it is, so a template that refuses a system message after other messages still refuses
 * such a request; {@code MessageWindowChatMemory.add} replaces the first and adds no second,
 * {@code set} stores the list it is given. Reading does not change the store; a later
 * {@link #set} writes the order it is given, which after a read of these messages is the system
 * message first.
 */
final class SystemMessageFirstChatMemory implements ChatMemory {

  private final ChatMemory delegate;

  SystemMessageFirstChatMemory(ChatMemory delegate) {
    this.delegate = delegate;
  }

  @Override
  public Object id() {
    return delegate.id();
  }

  @Override
  public void add(ChatMessage message) {
    delegate.add(message);
  }

  @Override
  public void set(Iterable<ChatMessage> messages) {
    // MessageWindowChatMemory replaces the stored messages in one step here.
    delegate.set(messages);
  }

  @Override
  public List<ChatMessage> messages() {
    List<ChatMessage> messages = new ArrayList<>(delegate.messages());
    if (!messages.isEmpty() && messages.get(0) instanceof SystemMessage) {
      // Already first: another one further back is not moved in front of it.
      return messages;
    }
    for (int i = 1; i < messages.size(); i++) {
      if (messages.get(i) instanceof SystemMessage) {
        messages.add(0, messages.remove(i));
        break;
      }
    }
    return messages;
  }

  @Override
  public void clear() {
    delegate.clear();
  }
}
