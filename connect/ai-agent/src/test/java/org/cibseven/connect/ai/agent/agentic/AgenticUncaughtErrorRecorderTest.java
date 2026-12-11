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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.lang.reflect.Field;
import java.util.ArrayList;

import org.cibseven.bpm.engine.impl.bpmn.parser.ErrorEventDefinition;
import org.cibseven.bpm.engine.impl.context.Context;
import org.cibseven.bpm.engine.impl.interceptor.CommandContext;
import org.cibseven.bpm.engine.impl.interceptor.CommandInvocationContext;
import org.cibseven.bpm.engine.impl.interceptor.ProcessDataContext;
import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.impl.pvm.process.TransitionImpl;
import org.cibseven.bpm.engine.impl.pvm.runtime.ActivityInstanceState;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** How an uncaught error is put on the right scope and activity (CIB7-2438), without an engine. */
public class AgenticUncaughtErrorRecorderTest {

  @Test
  public void aScopeIsTheSameInTheSameDefinitionOnly() {
    ActivityImpl scope = definition("agent:1", "agent").createActivity("ad");

    assertThat(AgenticUncaughtErrorRecorder.isSameScope(scope, scope)).isTrue();
    assertThat(AgenticUncaughtErrorRecorder.isSameScope(scope,
        definition("agent:1", "agent").createActivity("ad"))).as("parsed again").isTrue();
    assertThat(AgenticUncaughtErrorRecorder.isSameScope(scope,
        definition("called:1", "called").createActivity("ad"))).as("a called process").isFalse();
    assertThat(AgenticUncaughtErrorRecorder.isSameScope(scope,
        definition("agent:1", "agent").createActivity("other"))).isFalse();
    assertThat(AgenticUncaughtErrorRecorder.isSameScope(scope, null)).isFalse();
    assertThat(AgenticUncaughtErrorRecorder.isSameScope(scope, new ActivityImpl("ad", null)))
        .as("a scope of no definition").isFalse();
  }

  @Test
  public void aWatchIsOnItsScopeAndNoScopeOfTheSameIdElsewhere() {
    ActivityImpl scope = scopeIn(definition("agent:1", "agent"));
    AgenticCaughtError watch = AgenticCaughtError.watchScope(scope, leafIn(scope));

    assertThat(watch.isOn(scope)).isTrue();
    assertThat(watch.isOn(scopeIn(definition("agent:1", "agent")))).as("parsed again").isTrue();
    assertThat(watch.isOn(scopeIn(definition("called:1", "called")))).isFalse();
    assertThat(watch.isOn(scopeIn(definition("agent:2", "agent"))))
        .as("another version, while the watch has its scope").isFalse();
    assertThat(watch.isOn(null)).isFalse();
  }

  /** A watch read back from a serializing cache goes by scope id and process definition id. */
  @Test
  public void aWatchThatLostItsScopeGoesByIdAndProcessDefinition() throws Exception {
    ActivityImpl scope = scopeIn(definition("agent:1", "agent"));
    AgenticCaughtError watch = roundTrip(AgenticCaughtError.watchScope(scope, leafIn(scope)));

    assertThat(watch.isOn(scope)).isTrue();
    assertThat(watch.isOn(scopeIn(definition("agent:1", "agent")))).isTrue();
    assertThat(watch.isOn(scopeIn(definition("called:1", "called")))).isFalse();
    assertThat(watch.isOn(scopeIn(definition("agent:2", "agent")))).as("another version")
        .isFalse();
  }

  @Test
  public void aWatchOnBoundaryEventsIsOnNoScope() {
    ActivityImpl scope = scopeIn(definition("agent:1", "agent"));
    ActivityImpl task = definition("agent:1", "agent").createActivity("ad");

    assertThat(AgenticCaughtError.watch(task, leafIn(scope)).isOn(scope)).isFalse();
  }

  /** While an execution takes a sequence flow, it is at no activity: the flow's source is it. */
  @Test
  public void anExecutionTakingAFlowIsAtTheFlowsSource() {
    ProcessDefinitionEntity definition = definition("agent:1", "agent");
    ActivityImpl source = definition.createActivity("anfang");
    TransitionImpl flow = source.createOutgoingTransition("e0");
    ExecutionEntity taking = mock(ExecutionEntity.class);
    when(taking.getTransition()).thenReturn(flow);
    ExecutionEntity at = mock(ExecutionEntity.class);
    when(at.getActivity()).thenReturn(source);

    assertThat(AgenticUncaughtErrorRecorder.activityOf(taking)).isSameAs(source);
    assertThat(AgenticUncaughtErrorRecorder.activityOf(at)).isSameAs(source);
    assertThat(AgenticUncaughtErrorRecorder.activityOf(mock(ExecutionEntity.class))).isNull();
  }

  /**
   * An execution at no activity and on no sequence flow is attributed to no tool; one at a tool
   * is that tool's.
   */
  @Test
  public void anExecutionAtNoActivityIsNotAttributed() {
    ActivityImpl tool = agenticScopeIn(definition("agent:1", "agent")).createActivity("teil");
    ExecutionEntity concurrent = mock(ExecutionEntity.class);
    when(concurrent.getActivity()).thenReturn(tool);
    ExecutionEntity atNone = mock(ExecutionEntity.class);
    when(atNone.getParent()).thenReturn(concurrent);

    assertThat(AgenticUncaughtErrorRecorder.toolExecutionOf(concurrent)).isSameAs(concurrent);
    assertThat(AgenticUncaughtErrorRecorder.toolExecutionOf(atNone)).isNull();
  }

  /** The watch is built before its definition has an id: it takes the id when written. */
  @Test
  public void aWatchBuiltBeforeItsDefinitionHasAnIdKnowsItOnceWritten() throws Exception {
    ProcessDefinitionEntity parsing = new ProcessDefinitionEntity();
    parsing.setKey("agent");
    ActivityImpl scope = scopeIn(parsing);
    AgenticCaughtError built = AgenticCaughtError.watchScope(scope, leafIn(scope));
    parsing.setId("agent:7");

    AgenticCaughtError watch = roundTrip(built);

    assertThat(watch.isOn(scopeIn(definition("agent:7", "agent")))).isTrue();
    assertThat(watch.isOn(scopeIn(definition("agent:8", "agent")))).isFalse();
  }

  /** Written while its definition still has no id: it warns, and knows no scope once read. */
  @Test
  public void aWatchWrittenWithoutADefinitionIdWarns() throws Exception {
    ProcessDefinitionEntity parsing = new ProcessDefinitionEntity();
    ActivityImpl scope = scopeIn(parsing);
    Logger logger = (Logger) LoggerFactory.getLogger(AgenticCaughtError.class);
    ListAppender<ILoggingEvent> log = new ListAppender<ILoggingEvent>();
    log.start();
    logger.addAppender(log);
    AgenticCaughtError watch;
    try {
      watch = roundTrip(AgenticCaughtError.watchScope(scope, leafIn(scope)));
    } finally {
      logger.detachAppender(log);
    }

    assertThat(watch.isOn(scopeIn(definition("agent:1", "agent")))).isFalse();
    assertThat(log.list).anySatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
  }

  /** Released in 3.0.0 with 1: a cache that serialized a watch then can still read it. */
  @Test
  public void theSerialVersionIsTheReleasedOne() {
    assertThat(ObjectStreamClass.lookup(AgenticCaughtError.class).getSerialVersionUID())
        .isEqualTo(1L);
  }

  /**
   * A throw at no activity is recorded on no tool and said once per throw, at debug, with its
   * code on one line.
   */
  @Test
  public void aThrowAtNoActivityIsLoggedOnce() throws Exception {
    ActivityImpl scope = scopeIn(definition("agent:1", "agent"));
    AgenticCaughtError watch = AgenticCaughtError.watchScope(scope, leafIn(scope));
    ExecutionEntity atNone = mock(ExecutionEntity.class);
    when(atNone.getId()).thenReturn("7");
    when(atNone.getProcessInstanceId()).thenReturn("1");

    Logger logger = (Logger) LoggerFactory.getLogger(AgenticCaughtError.class);
    Level level = logger.getLevel();
    logger.setLevel(Level.DEBUG);
    ListAppender<ILoggingEvent> log = new ListAppender<ILoggingEvent>();
    log.start();
    logger.addAppender(log);
    Field recorded = AgenticCaughtError.class.getDeclaredField("RECORDED_IN_SCOPE");
    recorded.setAccessible(true);
    Context.setCommandContext(mock(CommandContext.class));
    Context.setExecutionContext(atNone);
    try {
      assertThat(watch.catchesError("GESPERRT\nX")).isFalse();
      assertThat(watch.catchesError("GESPERRT\nX")).as("offered again").isFalse();
    } finally {
      Context.removeExecutionContext();
      Context.removeCommandContext();
      threadLocal(recorded.get(null)).remove();
      logger.detachAppender(log);
      logger.setLevel(level);
    }

    assertThat(log.list)
        .filteredOn(event -> event.getFormattedMessage().contains("which is at no activity"))
        .singleElement().satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
          assertThat(event.getFormattedMessage()).contains("'GESPERRT X'");
        });
  }

  /**
   * The watch never fails the error's propagation: what goes wrong while recording is logged, and
   * the engine goes on to end the thrower as it would without the watch.
   */
  @Test
  public void aWatchThatCannotRecordLogsAndCatchesNothing() throws Exception {
    ActivityImpl scope = scopeIn(definition("agent:1", "agent"));
    AgenticCaughtError watch = AgenticCaughtError.watchScope(scope, leafIn(scope));
    ExecutionEntity broken = mock(ExecutionEntity.class);
    when(broken.getActivity()).thenThrow(new IllegalStateException("kaputt"));

    Logger logger = (Logger) LoggerFactory.getLogger(AgenticCaughtError.class);
    ListAppender<ILoggingEvent> log = new ListAppender<ILoggingEvent>();
    log.start();
    logger.addAppender(log);
    Field recorded = AgenticCaughtError.class.getDeclaredField("RECORDED_IN_SCOPE");
    recorded.setAccessible(true);
    Context.setCommandContext(mock(CommandContext.class));
    Context.setExecutionContext(broken);
    try {
      assertThat(watch.catchesError("X")).isFalse();
    } finally {
      Context.removeExecutionContext();
      Context.removeCommandContext();
      threadLocal(recorded.get(null)).remove();
      logger.detachAppender(log);
    }

    assertThat(log.list)
        .filteredOn(event -> event.getFormattedMessage()
            .contains("Could not record the BPMN error nothing caught in 'ad'"))
        .singleElement().satisfies(event -> {
          assertThat(event.getLevel()).isEqualTo(Level.WARN);
          assertThat(event.getThrowableProxy().getMessage()).isEqualTo("kaputt");
        });
  }

  /**
   * An error caught in a command run inside another, in the same command context: the notes the
   * inner invocation made on its way are dropped, the note the outer one made stays for the end
   * of its task.
   */
  @Test
  public void anErrorCaughtInANestedInvocationKeepsTheOuterNote() throws Exception {
    ActivityImpl scope = scopeIn(definition("agent:1", "agent"));
    AgenticCaughtError watch = AgenticCaughtError.watchScope(scope, leafIn(scope));
    ActivityImpl aufruf = scope.createActivity("aufruf");
    ErrorEventDefinition boundary = new ErrorEventDefinition("fangen");
    boundary.setErrorCode("INNEN");
    AgenticCaughtError catching = new AgenticCaughtError(boundary, aufruf);

    Context.setCommandContext(mock(CommandContext.class));
    Context.setCommandInvocationContext(invocation());
    AgenticCaughtError.Caught inner;
    AgenticCaughtError.Caught noted;
    try {
      assertThat(watch.catchesError("AUSSEN")).isFalse();
      Context.setCommandInvocationContext(invocation());
      try {
        assertThat(watch.catchesError("UNTERWEGS")).isFalse();
        assertThat(catching.catchesError("INNEN")).isTrue();
        AgenticCaughtError.takeCaughtOn(aufruf);
        inner = AgenticCaughtError.takeUncaughtIn(scope);
      } finally {
        Context.removeCommandInvocationContext();
      }
      noted = AgenticCaughtError.takeUncaughtIn(scope);
    } finally {
      Context.removeCommandInvocationContext();
      Context.removeCommandContext();
      for (String notes : new String[] {"CAUGHT", "UNCAUGHT", "UNCAUGHT_IN_SCOPE"}) {
        Field field = AgenticCaughtError.class.getDeclaredField(notes);
        field.setAccessible(true);
        threadLocal(field.get(null)).remove();
      }
    }

    assertThat(inner).as("offered on the way to the catch").isNull();
    assertThat(noted).isNotNull();
    assertThat(noted.errorCode()).isEqualTo("AUSSEN");
  }

  /**
   * A tool's end cancelled by a handler further out takes the open note and records nothing: no
   * later end in the same invocation may take it as its own.
   */
  @Test
  public void aCancelledEndTakesTheNoteAndRecordsNothing() throws Exception {
    ActivityImpl scope = agenticScopeIn(definition("agent:1", "agent"));
    AgenticCaughtError watch = AgenticCaughtError.watchScope(scope, leafIn(scope));
    ExecutionEntity cancelled = mock(ExecutionEntity.class);
    when(cancelled.getActivity()).thenReturn(scope.createActivity("pruefen"));
    when(cancelled.isCanceled()).thenReturn(true);
    // Under the scope's execution: were it recorded, it would be written on this performance.
    ExecutionEntity agent = mock(ExecutionEntity.class);
    when(agent.getActivity()).thenReturn(scope);
    when(cancelled.getParent()).thenReturn(agent);

    Context.setCommandContext(mock(CommandContext.class));
    Context.setCommandInvocationContext(invocation());
    boolean before;
    boolean after;
    try {
      assertThat(watch.catchesError("GESPERRT")).isFalse();
      before = AgenticCaughtError.hasUncaughtInScope();
      new AgenticUncaughtErrorRecorder().notify(cancelled);
      after = AgenticCaughtError.hasUncaughtInScope();
    } finally {
      Context.removeCommandInvocationContext();
      Context.removeCommandContext();
      Field open = AgenticCaughtError.class.getDeclaredField("UNCAUGHT_IN_SCOPE");
      open.setAccessible(true);
      threadLocal(open.get(null)).remove();
    }

    assertThat(before).as("noted").isTrue();
    assertThat(after).as("taken").isFalse();
    org.mockito.Mockito.verify(cancelled, org.mockito.Mockito.never()).setVariableLocal(
        org.mockito.Matchers.eq("adHocAgentInterruptedBy"), org.mockito.Matchers.any());
  }

  /**
   * An execution takes a flow leaving its activity while it takes it, one with an id or without:
   * not while the destination starts, which on a flow back to the activity is the activity again.
   */
  @Test
  public void aFlowIsTakenFromTheActivityItLeavesWhileItIsTaken() {
    ActivityImpl scope = agenticScopeIn(definition("agent:1", "agent"));
    ActivityImpl tool = scope.createActivity("buchen");
    ActivityImpl next = scope.createActivity("danach");
    TransitionImpl onward = tool.createOutgoingTransition("weiter");
    onward.setDestination(next);
    TransitionImpl back = tool.createOutgoingTransition("nochmal");
    back.setDestination(tool);
    TransitionImpl unnamed = tool.createOutgoingTransition(null);
    unnamed.setDestination(next);
    ExecutionEntity taking = mock(ExecutionEntity.class);

    when(taking.getTransition()).thenReturn(onward);
    assertThat(AgenticUncaughtErrorRecorder.isTakingAFlowFrom(taking, tool)).isTrue();
    assertThat(AgenticUncaughtErrorRecorder.isTakingAFlowFrom(taking, next))
        .as("at the destination").isFalse();
    when(taking.getTransition()).thenReturn(unnamed);
    assertThat(AgenticUncaughtErrorRecorder.isTakingAFlowFrom(taking, tool)).as("without an id")
        .isTrue();
    when(taking.getTransition()).thenReturn(back);
    assertThat(AgenticUncaughtErrorRecorder.isTakingAFlowFrom(taking, tool)).isTrue();
    when(taking.isInState(ActivityInstanceState.STARTING)).thenReturn(true);
    assertThat(AgenticUncaughtErrorRecorder.isTakingAFlowFrom(taking, tool))
        .as("the tool starting again").isFalse();
    when(taking.getTransition()).thenReturn(null);
    assertThat(AgenticUncaughtErrorRecorder.isTakingAFlowFrom(taking, tool)).isFalse();
  }

  /** Recording that fails is logged, never thrown: the end it listens to must go on. */
  @Test
  public void aRecordingThatFailsIsLoggedNotThrown() throws Exception {
    ActivityImpl task = definition("agent:1", "agent").createActivity("pruefen");
    ExecutionEntity ending = mock(ExecutionEntity.class);
    when(ending.getActivity()).thenReturn(task);
    when(ending.getProcessInstance()).thenThrow(new IllegalStateException("kaputt"));

    Logger logger = (Logger) LoggerFactory.getLogger(AgenticUncaughtErrorRecorder.class);
    ListAppender<ILoggingEvent> log = new ListAppender<ILoggingEvent>();
    log.start();
    logger.addAppender(log);
    Field open = AgenticCaughtError.class.getDeclaredField("UNCAUGHT_IN_SCOPE");
    open.setAccessible(true);
    ThreadLocal<Object> notes = threadLocal(open.get(null));
    notes.set(new ArrayList<Object>());
    try {
      new AgenticUncaughtErrorRecorder().notify(ending);
    } finally {
      notes.remove();
      logger.detachAppender(log);
    }

    assertThat(log.list).anySatisfy(event -> {
      assertThat(event.getLevel()).isEqualTo(Level.WARN);
      assertThat(event.getFormattedMessage())
          .contains("Could not record that 'pruefen' ended in a BPMN error nothing caught");
    });
  }

  /** A command invocation that can be left again. */
  private static CommandInvocationContext invocation() {
    CommandInvocationContext invocation = mock(CommandInvocationContext.class);
    when(invocation.getProcessDataContext()).thenReturn(mock(ProcessDataContext.class));
    return invocation;
  }

  @SuppressWarnings("unchecked")
  private static ThreadLocal<Object> threadLocal(Object value) {
    return (ThreadLocal<Object>) value;
  }

  private static ProcessDefinitionEntity definition(String id, String key) {
    ProcessDefinitionEntity definition = new ProcessDefinitionEntity();
    definition.setId(id);
    definition.setKey(key);
    return definition;
  }

  private static ActivityImpl scopeIn(ProcessDefinitionEntity definition) {
    ActivityImpl scope = definition.createActivity("ad");
    scope.setScope(true);
    return scope;
  }

  private static ActivityImpl agenticScopeIn(ProcessDefinitionEntity definition) {
    ActivityImpl scope = scopeIn(definition);
    scope.getProperties().set(AdHocToolDescriptor.CATALOG, new ArrayList<AdHocToolDescriptor>());
    return scope;
  }

  private static ActivityImpl leafIn(ActivityImpl scope) {
    return scope.createActivity("blatt");
  }

  private static AgenticCaughtError roundTrip(AgenticCaughtError watch)
      throws IOException, ClassNotFoundException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
      out.writeObject(watch);
    }
    try (ObjectInputStream in =
        new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
      return (AgenticCaughtError) in.readObject();
    }
  }
}
