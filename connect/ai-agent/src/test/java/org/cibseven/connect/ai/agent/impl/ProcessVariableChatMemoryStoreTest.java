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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.cibseven.bpm.engine.impl.context.Context;
import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.variable.value.TypedValue;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.PdfFileContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import dev.langchain4j.store.memory.chat.InMemoryChatMemoryStore;

/**
 * Tests for the process-variable chat-memory store: variable naming, JSON
 * round-trip, the no-engine-context degradation, and the memoryId length guard.
 * Which store a deployment uses is decided by {@link AgentChatMemoryStore} and
 * covered there.
 */
public class ProcessVariableChatMemoryStoreTest {

  private static final String MEMORY_ID = "mem-1";
  private static final String VARIABLE_NAME =
      AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX + MEMORY_ID;

  private ProcessVariableChatMemoryStore store;
  private boolean pushedExecution;

  @BeforeEach
  public void setUp() {
    store = new ProcessVariableChatMemoryStore();
  }

  @AfterEach
  public void tearDown() {
    if (pushedExecution) {
      try { Context.removeExecutionContext(); } catch (Exception ignored) { }
      pushedExecution = false;
    }
    System.clearProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY);
    ConnectorSettings.ENV_READER = System::getenv;
  }

  // ── memoryId validation ──────────────────────────────────────────────────

  /**
   * A missing id would map every such conversation to the same variable name, so
   * two agent tasks in one instance would read and overwrite each other's
   * history. Rejecting beats a shared {@code _null} placeholder.
   */
  @Test
  public void shouldRejectMissingMemoryId() {
    assertThatThrownBy(() -> ProcessVariableChatMemoryStore.variableName(null))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("must not be null or blank");
  }

  @Test
  public void shouldRejectBlankMemoryId() {
    assertThatThrownBy(() -> ProcessVariableChatMemoryStore.variableName("   "))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("must not be null or blank");
  }

  // ── payload size guard ───────────────────────────────────────────────────

  /**
   * The ceiling is a deployment setting, so it must also be configurable where
   * deployments actually set such things — the container environment, not only a
   * {@code -D} argument.
   */
  @Test
  public void shouldReadThePayloadLimitFromTheEnvironment() {
    ExecutionEntity execution = pushExecution();
    ConnectorSettings.ENV_READER = name ->
        ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_ENV_VAR.equals(name) ? "8192" : null;

    assertThatThrownBy(() -> store.updateMessages(MEMORY_ID,
        Arrays.asList(UserMessage.from(repeat('x', 6000)))))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("too large to store");

    verify(execution, never()).setVariable(org.mockito.Matchers.anyString(),
        org.mockito.Matchers.any());
  }

  @Test
  public void shouldPreferTheSystemPropertyOverTheEnvironmentForThePayloadLimit() {
    ExecutionEntity execution = pushExecution();
    System.setProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY, "0");
    ConnectorSettings.ENV_READER = name -> "8192";

    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from(repeat('x', 6000))));

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
  }

  /**
   * Without this guard an oversized window reaches the database and fails at
   * transaction flush as a raw SQLException — DB2 caps the inline BLOB at 1 MB,
   * MySQL/MariaDB at max_allowed_packet — leaving nothing in the trace that names
   * the conversation responsible.
   */
  @Test
  public void shouldRejectPayloadOverTheConfiguredLimit() {
    ExecutionEntity execution = pushExecution();
    // 8 KiB configured, minus the 4 KiB overhead margin, leaves ~4 KiB usable.
    System.setProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY, "8192");

    List<ChatMessage> tooBig = Arrays.asList(UserMessage.from(repeat('x', 6000)));

    assertThatThrownBy(() -> store.updateMessages(MEMORY_ID, tooBig))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("too large to store")
        .hasMessageContaining(VARIABLE_NAME)
        // The message must name both numbers, so the reader can tell the
        // configured limit from the usable ceiling.
        .hasMessageContaining("8192");

    // Nothing must reach the database when the guard trips.
    verify(execution, never()).setVariable(org.mockito.Matchers.anyString(),
        org.mockito.Matchers.any());
  }

  /**
   * The guard compares against the configured limit minus a margin, because the
   * measured JSON is smaller than the Java-serialized form the engine persists.
   * A payload between the two must therefore still be rejected.
   */
  @Test
  public void shouldRejectPayloadInsideTheOverheadMargin() {
    ExecutionEntity execution = pushExecution();
    System.setProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY, "8192");

    // ~5 KB: under the configured 8192 but over the ~4096 usable ceiling.
    List<ChatMessage> withinMargin = Arrays.asList(UserMessage.from(repeat('x', 5000)));

    assertThatThrownBy(() -> store.updateMessages(MEMORY_ID, withinMargin))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("margin");

    verify(execution, never()).setVariable(org.mockito.Matchers.anyString(),
        org.mockito.Matchers.any());
  }

  @Test
  public void shouldAcceptPayloadUnderTheConfiguredLimit() {
    ExecutionEntity execution = pushExecution();
    System.setProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY, "100000");

    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("kurz")));

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
  }

  @Test
  public void shouldSkipTheSizeGuardWhenLimitIsDisabled() {
    ExecutionEntity execution = pushExecution();
    System.setProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY, "0");

    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from(repeat('x', 500000))));

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
  }

  @Test
  public void shouldFallBackToTheDefaultLimitOnUnparseableConfiguration() {
    ExecutionEntity execution = pushExecution();
    System.setProperty(ProcessVariableChatMemoryStore.MAX_PAYLOAD_BYTES_PROPERTY, "nonsense");

    // Falls back to the 1 MiB default rather than silently disabling the guard,
    // so a small conversation still goes through.
    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("kurz")));

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
  }

  // ── concurrent branch detection ──────────────────────────────────────────

  /**
   * A concurrent branch must still be able to write — the engine handles the
   * contention via optimistic locking. The point of the check is that the
   * condition is visible in the log, because the ensuing retry re-runs the whole
   * service task and ProcessStarterTool's process starts are not rolled back.
   */
  @Test
  public void shouldStillWriteFromAConcurrentBranch() {
    ExecutionEntity execution = pushExecution();
    when(execution.isConcurrent()).thenReturn(true);

    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi")));

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
  }

  /**
   * A conversation the batch cannot write does not keep the others back: each is attempted, and
   * the first failure is thrown with the rest suppressed (CIB7-2156).
   */
  @Test
  public void aBatchWritesEveryConversationWhenOneWriteFails() {
    ExecutionEntity execution = pushExecution();
    String failing = AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX + "fails";
    String written = AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX + "written";
    doThrow(new IllegalStateException("write failed")).when(execution)
        .setVariable(org.mockito.Matchers.eq(failing), org.mockito.Matchers.any());

    assertThatThrownBy(() -> {
      try (ProcessVariableChatMemoryStore.Batch batch = ProcessVariableChatMemoryStore.Batch.open()) {
        store.updateMessages("fails", Arrays.asList(UserMessage.from("one")));
        store.updateMessages("written", Arrays.asList(UserMessage.from("two")));
      }
    }).isInstanceOf(IllegalStateException.class).hasMessage("write failed");

    verify(execution).setVariable(org.mockito.Matchers.eq(written), org.mockito.Matchers.any());
    assertThat(ProcessVariableChatMemoryStore.Batch.isOpen()).isFalse();
  }

  private ExecutionEntity pushExecution() {
    ExecutionEntity execution = mock(ExecutionEntity.class);
    Context.setExecutionContext(execution);
    pushedExecution = true;
    return execution;
  }

  // ── process-variable path ────────────────────────────────────────────────

  @Test
  public void shouldWriteMessagesToProcessVariable() {
    ExecutionEntity execution = pushExecution();

    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi"), AiMessage.from("ok")));

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
  }

  @Test
  public void shouldReadMessagesBackFromProcessVariable() {
    ExecutionEntity execution = pushExecution();
    List<ChatMessage> original = Arrays.asList(UserMessage.from("My name is Alice."),
        AiMessage.from("Nice to meet you, Alice."));
    when(execution.getVariable(VARIABLE_NAME))
        .thenReturn(ChatMessageSerializer.messagesToJson(original));

    List<ChatMessage> restored = store.getMessages(MEMORY_ID);

    assertThat(restored).hasSize(2);
    assertThat(restored.get(0)).isInstanceOf(UserMessage.class);
    assertThat(((UserMessage) restored.get(0)).singleText()).isEqualTo("My name is Alice.");
    assertThat(restored.get(1)).isInstanceOf(AiMessage.class);
    assertThat(((AiMessage) restored.get(1)).text()).isEqualTo("Nice to meet you, Alice.");
  }

  /**
   * A running instance carries the conversation an older version wrote. What a LangChain4j update
   * cannot read is lost with a warning only, and the agent starts over. The file holds what
   * LangChain4j 1.16.3 (CIB seven 2.2.1 to 3.0) wrote, with every kind of message the agent
   * stores; 1.14.1 (CIB seven 2.2.0) writes the same.
   */
  @Test
  public void shouldReadTheConversationAnOlderLangChain4jWrote() throws IOException {
    ExecutionEntity execution = pushExecution();
    try (InputStream file = getClass()
        .getResourceAsStream("/org/cibseven/connect/ai/agent/chat-memory-langchain4j-1.16.3.json")) {
      when(execution.getVariable(VARIABLE_NAME))
          .thenReturn(new String(file.readAllBytes(), StandardCharsets.UTF_8));
    }

    assertThat(store.getMessages(MEMORY_ID)).containsExactly(
        SystemMessage.from("You are the claims clerk. Use the tools; never invent a number."),
        UserMessage.from("Is claim K-17 covered?"),
        UserMessage.from("clerk", List.of(
            TextContent.from("The invoice and a photo:"),
            ImageContent.from("aW1hZ2U=", "image/png", ImageContent.DetailLevel.HIGH),
            PdfFileContent.from("cGRm", "application/pdf"))),
        AiMessage.builder()
            .text("I look up the claim first.")
            .thinking("The claim number is given, the policy is not.")
            .toolExecutionRequests(List.of(
                toolCall("call_1", "findClaim", "{\"id\":\"K-17\"}"),
                toolCall("call_2", "findPolicy", "{}")))
            .attributes(Map.of("encrypted_reasoning", "gAAAAABo-invented"))
            .build(),
        ToolExecutionResultMessage.from("call_1", "findClaim", "{\"status\":\"open\",\"amount\":120.5}"),
        ToolExecutionResultMessage.builder().id("call_2").toolName("findPolicy")
            .text("no policy found").isError(true)
            .attributes(Map.of("structured", Map.of("open", true))).build(),
        AiMessage.builder()
            .toolExecutionRequests(List.of(toolCall("call_3", "findNotes", "{}")))
            .build(),
        ToolExecutionResultMessage.from("call_3", "findNotes", ""),
        AiMessage.from("The claim is open; the policy is missing. «Größe» № 1 \"quoted\"\nsecond line"));
  }

  private static ToolExecutionRequest toolCall(String id, String name, String arguments) {
    return ToolExecutionRequest.builder().id(id).name(name).arguments(arguments).build();
  }

  @Test
  public void shouldReturnEmptyListWhenVariableAbsent() {
    ExecutionEntity execution = pushExecution();
    when(execution.getVariable(VARIABLE_NAME)).thenReturn(null);

    assertThat(store.getMessages(MEMORY_ID)).isEmpty();
  }

  @Test
  public void shouldReturnEmptyListWhenVariableEmpty() {
    ExecutionEntity execution = pushExecution();
    when(execution.getVariable(VARIABLE_NAME)).thenReturn("");

    assertThat(store.getMessages(MEMORY_ID)).isEmpty();
  }

  @Test
  public void shouldReturnEmptyListOnUndecodableJson() {
    ExecutionEntity execution = pushExecution();
    when(execution.getVariable(VARIABLE_NAME)).thenReturn("{not valid json");

    // Degrades to an empty conversation instead of failing the job.
    assertThat(store.getMessages(MEMORY_ID)).isEmpty();
  }

  @Test
  public void shouldRemoveVariableOnDelete() {
    ExecutionEntity execution = pushExecution();

    store.deleteMessages(MEMORY_ID);

    verify(execution).removeVariable(VARIABLE_NAME);
  }

  // ── round-trip of the full message-type range ────────────────────────────

  /**
   * The serialization is done by LangChain4j, so an upgrade can change or drop
   * fields. Two failure modes make that expensive to notice in production: a
   * changed format trips the catch in {@code getMessages} and silently yields an
   * empty conversation, and a silently dropped field yields a structurally
   * invalid message sequence that the provider rejects (a tool result without
   * its preceding tool call is a hard error on the OpenAI API). This test pins
   * the whole range down at build time.
   */
  @Test
  public void shouldRoundTripToolCallSequenceThroughProcessVariable() {
    ExecutionEntity execution = statefulExecutionMock();
    Context.setExecutionContext(execution);
    pushedExecution = true;

    AiMessage toolCall = AiMessage.builder()
        .toolExecutionRequests(Arrays.asList(ToolExecutionRequest.builder()
            .id("call_1")
            .name("queryInvoices")
            .arguments("{\"kunde\":\"4711\"}")
            .build()))
        .build();

    store.updateMessages(MEMORY_ID, Arrays.asList(
        SystemMessage.from("Du bist hilfsbereit."),
        UserMessage.from("Wie viele offene Rechnungen hat Kunde 4711?"),
        toolCall,
        ToolExecutionResultMessage.from("call_1", "queryInvoices", "3"),
        AiMessage.from("Kunde 4711 hat 3 offene Rechnungen.")));

    // Guard the test's own integrity: had the engine context not taken effect,
    // this would run through the JVM-local fallback, which keeps the objects
    // as-is and would exercise no serialization at all — the assertions below
    // would then pass while proving nothing.
    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());

    List<ChatMessage> restored = store.getMessages(MEMORY_ID);

    assertThat(restored).hasSize(5);
    assertThat(restored.get(0)).isInstanceOf(SystemMessage.class);
    assertThat(((SystemMessage) restored.get(0)).text()).isEqualTo("Du bist hilfsbereit.");
    assertThat(((UserMessage) restored.get(1)).singleText())
        .isEqualTo("Wie viele offene Rechnungen hat Kunde 4711?");

    // The tool call must keep id, name and arguments — without them the next
    // request would carry a tool result that references nothing.
    AiMessage restoredCall = (AiMessage) restored.get(2);
    assertThat(restoredCall.hasToolExecutionRequests()).isTrue();
    ToolExecutionRequest request = restoredCall.toolExecutionRequests().get(0);
    assertThat(request.id()).isEqualTo("call_1");
    assertThat(request.name()).isEqualTo("queryInvoices");
    assertThat(request.arguments()).isEqualTo("{\"kunde\":\"4711\"}");

    // ... and the result must still point at that same id.
    ToolExecutionResultMessage restoredResult = (ToolExecutionResultMessage) restored.get(3);
    assertThat(restoredResult.id()).isEqualTo("call_1");
    assertThat(restoredResult.toolName()).isEqualTo("queryInvoices");
    assertThat(restoredResult.text()).isEqualTo("3");

    assertThat(((AiMessage) restored.get(4)).text())
        .isEqualTo("Kunde 4711 hat 3 offene Rechnungen.");
  }

  @Test
  public void shouldRoundTripReasoningThinkingContent() {
    ExecutionEntity execution = statefulExecutionMock();
    Context.setExecutionContext(execution);
    pushedExecution = true;

    store.updateMessages(MEMORY_ID, Arrays.asList(
        AiMessage.builder().text("Antwort").thinking("Erst nachdenken").build()));

    AiMessage restored = (AiMessage) store.getMessages(MEMORY_ID).get(0);

    assertThat(restored.text()).isEqualTo("Antwort");
    assertThat(restored.thinking()).isEqualTo("Erst nachdenken");
  }

  @Test
  public void shouldRoundTripEmptyMessageList() {
    ExecutionEntity execution = statefulExecutionMock();
    Context.setExecutionContext(execution);
    pushedExecution = true;

    store.updateMessages(MEMORY_ID, java.util.Collections.emptyList());

    assertThat(store.getMessages(MEMORY_ID)).isEmpty();
  }

  /**
   * Mocked execution that actually retains variables, standing in for the engine
   * database. {@code setVariable} receives a {@code TypedValue}; the engine hands
   * the deserialized value back on read, so the mock unwraps it the same way.
   */
  private static ExecutionEntity statefulExecutionMock() {
    Map<String, Object> variables = new HashMap<>();
    ExecutionEntity execution = mock(ExecutionEntity.class);
    doAnswer(invocation -> {
      Object value = invocation.getArguments()[1];
      variables.put((String) invocation.getArguments()[0],
          (value instanceof TypedValue) ? ((TypedValue) value).getValue() : value);
      return null;
    }).when(execution).setVariable(org.mockito.Matchers.anyString(), org.mockito.Matchers.any());
    when(execution.getVariable(org.mockito.Matchers.anyString()))
        .thenAnswer(invocation -> variables.get((String) invocation.getArguments()[0]));
    return execution;
  }

  // ── degradation without an engine context ────────────────────────────────

  @Test
  public void shouldUseInternalBufferWithoutExecutionContext() {
    // No BpmnExecutionContext pushed onto this thread: writing a process
    // variable is impossible, so the store must not fail but buffer internally.
    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi")));

    assertThat(store.getMessages(MEMORY_ID)).hasSize(1);
  }

  @Test
  public void shouldDelegateDeleteToBufferWithoutExecutionContext() {
    // No BpmnExecutionContext pushed onto this thread.
    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi")));
    store.deleteMessages(MEMORY_ID);

    assertThat(store.getMessages(MEMORY_ID)).isEmpty();
  }

  // ── guards ───────────────────────────────────────────────────────────────

  @Test
  public void shouldRejectOverlongMemoryId() {
    int maxIdLength = 255 - AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX.length();
    String tooLong = repeat('x', maxIdLength + 1);

    assertThatThrownBy(() -> ProcessVariableChatMemoryStore.variableName(tooLong))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("memoryId is too long");
  }

  /** Counted in UTF-8 bytes, as the chat-log chunk names are (CIB7-2156). */
  @Test
  public void shouldMeasureTheMemoryVariableNameInBytes() {
    int maxIdLength = 255 - AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX.length();
    String twoBytesEach = repeat('ä', maxIdLength);

    assertThatThrownBy(() -> ProcessVariableChatMemoryStore.variableName(twoBytesEach))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("bytes");
  }

  @Test
  public void shouldAcceptMemoryIdAtMaximumLength() {
    int maxIdLength = 255 - AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX.length();
    String atLimit = repeat('x', maxIdLength);

    assertThat(ProcessVariableChatMemoryStore.variableName(atLimit)).hasSize(255);
  }

  /**
   * The webclient enumerates chat-log variables with
   * {@code name.startsWith(AGENT_CONNECTOR_LOG_PREFIX)}. A memory variable must
   * not match, or memory blobs would surface in the AI chat UI and be parsed as
   * audit events.
   */
  @Test
  public void shouldNotCollideWithChatLogVariablePrefix() {
    assertThat(ProcessVariableChatMemoryStore.variableName(MEMORY_ID))
        .doesNotStartWith(AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX);
    assertThat(AgentConnectorConstants.AGENT_CONNECTOR_MEMORY_PREFIX)
        .doesNotStartWith(AgentConnectorConstants.AGENT_CONNECTOR_LOG_PREFIX);
  }

  // ── batch: the failure path (CIB7-2156) ─────────────────────────────────

  /**
   * An invocation that fails still writes what its batch held when the batch closes, and leaves
   * no batch open on the thread.
   */
  @Test
  public void aBatchWritesWhatItHeldWhenTheInvocationFails() {
    ExecutionEntity execution = pushExecution();

    assertThatThrownBy(() -> {
      try (ProcessVariableChatMemoryStore.Batch batch = ProcessVariableChatMemoryStore.Batch.open()) {
        store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi")));
        verify(execution, never()).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
            org.mockito.Matchers.any());
        throw new IllegalStateException("model call failed");
      }
    }).hasMessage("model call failed");

    verify(execution).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
    assertThat(ProcessVariableChatMemoryStore.Batch.isOpen()).isFalse();
  }

  /** A write that fails when the batch closes does not leave it open for the next invocation. */
  @Test
  public void aBatchWhoseWriteFailsIsClosedAnyway() {
    ExecutionEntity execution = pushExecution();
    doThrow(new IllegalStateException("write failed")).when(execution)
        .setVariable(org.mockito.Matchers.eq(VARIABLE_NAME), org.mockito.Matchers.any());

    ProcessVariableChatMemoryStore.Batch batch = ProcessVariableChatMemoryStore.Batch.open();
    store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi")));

    assertThatThrownBy(batch::close).hasMessage("write failed");
    assertThat(ProcessVariableChatMemoryStore.Batch.isOpen()).isFalse();
  }

  /**
   * A conversation the outer batch holds is written, when that batch closes, from the outer
   * invocation's execution, even when a nested invocation on another execution staged its newest
   * version: the nested one may have ended by then.
   */
  @Test
  public void aNestedWriteIsWrittenFromTheExecutionThatFirstHeldIt() {
    ExecutionEntity outer = statefulExecutionMock();
    Context.setExecutionContext(outer);
    pushedExecution = true;
    ExecutionEntity inner = mock(ExecutionEntity.class);
    when(inner.getParentVariableScope()).thenReturn(outer);

    try (ProcessVariableChatMemoryStore.Batch batch = ProcessVariableChatMemoryStore.Batch.open()) {
      store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi")));
      Context.setExecutionContext(inner);
      try (ProcessVariableChatMemoryStore.Batch nested =
          ProcessVariableChatMemoryStore.Batch.open()) {
        store.updateMessages(MEMORY_ID, Arrays.asList(UserMessage.from("hi"), AiMessage.from("ok")));
      } finally {
        Context.removeExecutionContext();
      }
      verify(inner, never()).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
          org.mockito.Matchers.any());
    }

    verify(inner, never()).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME),
        org.mockito.Matchers.any());
    verify(outer).setVariable(org.mockito.Matchers.eq(VARIABLE_NAME), org.mockito.Matchers.any());
    assertThat(outer.getVariable(VARIABLE_NAME).toString()).contains("\"ok\"");
  }

  private static String repeat(char c, int times) {
    StringBuilder sb = new StringBuilder(times);
    for (int i = 0; i < times; i++) {
      sb.append(c);
    }
    return sb.toString();
  }

}
