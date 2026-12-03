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
import java.lang.reflect.Field;
import java.util.ArrayList;

import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.impl.pvm.process.TransitionImpl;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * How an error nothing caught is put on the right scope and activity (CIB7-2438), apart from a
 * running engine: the scope a watch is on, also once the definition was parsed again or the
 * watch lost its scope; the activity of an execution that takes a sequence flow; and that the
 * recorder never fails the end it listens to.
 */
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

  /**
   * A watch read back from a cache that serializes has lost its scope: it is on a scope of the
   * same id in the same process definition, not on one a called process has, nor on one of
   * another version of its own process, which a tool may call.
   */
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
   * An execution at no activity, the scope execution of a sub process tool with concurrent
   * children, which the engine keeps at none: it stands for its parent at the tool. One whose
   * first parent at an activity is the agentic scope itself, or that has none in its process,
   * stands for no tool, never for the call activity of a process that called its own.
   */
  @Test
  public void anExecutionAtNoActivityStandsForItsParentAtATool() {
    ProcessDefinitionEntity inner = definition("inner:1", "inner");
    ActivityImpl innerScope = agenticScopeIn(inner);
    ActivityImpl innerTool = innerScope.createActivity("teil");
    ProcessDefinitionEntity outer = definition("outer:1", "outer");
    ActivityImpl call = agenticScopeIn(outer).createActivity("aufrufen");

    ExecutionEntity caller = mock(ExecutionEntity.class);
    when(caller.getActivity()).thenReturn(call);
    ExecutionEntity instance = mock(ExecutionEntity.class);
    when(instance.getProcessInstance()).thenReturn(instance);
    when(instance.getSuperExecution()).thenReturn(caller);
    ExecutionEntity scopeExecution = mock(ExecutionEntity.class);
    when(scopeExecution.getActivity()).thenReturn(innerScope);
    when(scopeExecution.getParent()).thenReturn(instance);
    ExecutionEntity concurrent = mock(ExecutionEntity.class);
    when(concurrent.getActivity()).thenReturn(innerTool);
    when(concurrent.getParent()).thenReturn(scopeExecution);
    ExecutionEntity toolScope = mock(ExecutionEntity.class);
    when(toolScope.getParent()).thenReturn(concurrent);
    ExecutionEntity child = mock(ExecutionEntity.class);
    when(child.getParent()).thenReturn(toolScope);

    assertThat(AgenticUncaughtErrorRecorder.toolExecutionOf(child)).isSameAs(concurrent);
    assertThat(AgenticUncaughtErrorRecorder.toolExecutionOf(toolScope)).isSameAs(concurrent);

    ExecutionEntity inTheScope = mock(ExecutionEntity.class);
    when(inTheScope.getParent()).thenReturn(scopeExecution);
    assertThat(AgenticUncaughtErrorRecorder.toolExecutionOf(inTheScope))
        .as("directly in the agentic scope: no tool known").isNull();

    ExecutionEntity atNone = mock(ExecutionEntity.class);
    when(atNone.getParent()).thenReturn(instance);
    when(atNone.getProcessInstance()).thenReturn(instance);
    assertThat(AgenticUncaughtErrorRecorder.toolExecutionOf(atNone))
        .as("not the call activity of the calling process").isNull();
  }

  /**
   * The watch is built while its definition is parsed, before the deployer gives it its id: it
   * takes the id from its scope as it is written, so it still knows its scope once read back.
   */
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
