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
package org.cibseven.connect.ai.agent.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.cibseven.bpm.engine.impl.persistence.entity.ExecutionEntity;
import org.cibseven.bpm.engine.impl.persistence.entity.ProcessDefinitionEntity;
import org.cibseven.bpm.engine.impl.pvm.process.ActivityImpl;
import org.cibseven.bpm.engine.variable.value.ObjectValue;
import org.cibseven.connect.ai.agent.agentic.AdHocToolDescriptor;
import org.junit.jupiter.api.Test;

/**
 * How the uncaught BPMN errors of one performance are recorded and shown (CIB7-2438), on a
 * performance of a mocked agentic scope: the cap, the count of those not listed, and that the
 * tool's own error is listed with its code however many came first.
 */
public class AdHocResultsUncaughtErrorTest {

  private final Map<String, Object> variables = new TreeMap<String, Object>();

  /**
   * More errors than the cap, further along the chain first, then the tool's own: the tool's
   * first error is listed with its code beyond the cap, and the tool did not complete.
   */
  @Test
  public void theToolsOwnErrorIsListedBeyondTheCap() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < AdHocResults.MAX_UNCAUGHT_ERRORS + 2; i++) {
      assertThat(AdHocResults.recordUncaughtError(performance, "danach", "danach", "E" + i,
          false)).isTrue();
    }
    AdHocResults.recordUncaughtError(performance, "buchen", "buchen", "IM_WERKZEUG", false);
    AdHocResults.recordUncaughtError(performance, "buchen", "buchen", "NOCH_EINER", false);

    Map<String, Object> gathered = new TreeMap<String, Object>();
    gathered.put("activityId", "buchen");
    gathered.put("interruptedBy", variables.get("adHocAgentInterruptedBy"));
    Map<String, Object> shown = new LinkedHashMap<String, Object>();
    String note = AdHocResults.describeEnd(gathered, shown);

    List<?> listed = (List<?>) shown.get("uncaughtErrors");
    assertThat(listed).hasSize(AdHocResults.MAX_UNCAUGHT_ERRORS + 1);
    assertThat(listed.get(AdHocResults.MAX_UNCAUGHT_ERRORS).toString())
        .contains("IM_WERKZEUG").contains("buchen");
    assertThat(shown.get("uncaughtErrorsNotListed")).as("two further along, one in the tool")
        .isEqualTo(3);
    assertThat(shown.get("status")).isEqualTo("uncaughtError");
    assertThat(note).startsWith("'buchen' did not complete:")
        .contains("it ended in a BPMN error that nothing in the process catches, whose code is"
            + " in uncaughtErrors[" + AdHocResults.MAX_UNCAUGHT_ERRORS + "].errorCode")
        .contains("more BPMN errors that nothing in the process catches were thrown by"
            + " activities listed in uncaughtErrors, how many times in all is in"
            + " uncaughtErrorsNotListed");
  }

  /** The same error of the same activity again is counted on its entry, not listed again. */
  @Test
  public void aRepeatIsCountedOnItsEntry() {
    ExecutionEntity performance = performance();
    for (int i = 0; i < 3; i++) {
      AdHocResults.recordUncaughtError(performance, "buchen", "buchen", "KEIN_BESTAND", false);
    }

    List<?> recorded = (List<?>) variables.get("adHocAgentInterruptedBy");
    assertThat(recorded).singleElement().satisfies(one ->
        assertThat(((Map<?, ?>) one).get("times")).isEqualTo(3));
  }

  /**
   * The note of an entry counts against the budget only where it says the uncaught errors: an
   * entry that completed, or was interrupted, costs what it did before.
   */
  @Test
  public void anEntrysNoteCountsOnlyWithUncaughtErrors() {
    Map<String, Object> entry = new LinkedHashMap<String, Object>();
    entry.put("results", new TreeMap<String, Object>());
    int values = AdHocResults.writtenCost(entry);
    entry.put("resultsNote", "This activity declares no output mapping.");
    assertThat(AdHocResults.writtenCost(entry)).as("a completion's note").isEqualTo(values);

    entry.put("interruptedBy", new ArrayList<Object>(List.of("eine Unterbrechung")));
    int interrupted = AdHocResults.writtenCost(entry);
    assertThat(interrupted).isGreaterThan(values);

    entry.put("uncaughtErrors", new ArrayList<Object>(List.of("ein Fehler")));
    int withErrors = AdHocResults.writtenCost(entry);
    assertThat(withErrors).as("the list and now the note").isGreaterThan(interrupted
        + AdHocToolProvider.writtenLength(entry.get("uncaughtErrors")));
    entry.put("uncaughtErrorsNotListed", 12);
    assertThat(AdHocResults.writtenCost(entry)).isGreaterThan(withErrors);
  }

  /** A performance of a tool: its parent is the execution of an agentic scope. */
  private ExecutionEntity performance() {
    ProcessDefinitionEntity definition = new ProcessDefinitionEntity();
    definition.setId("agent:1");
    ActivityImpl scope = definition.createActivity("adHoc");
    scope.getProperties().set(AdHocToolDescriptor.CATALOG, new ArrayList<AdHocToolDescriptor>());
    ExecutionEntity scopeExecution = mock(ExecutionEntity.class);
    when(scopeExecution.getActivity()).thenReturn(scope);
    ExecutionEntity performance = mock(ExecutionEntity.class);
    when(performance.getParent()).thenReturn(scopeExecution);
    when(performance.getVariableLocal(anyString()))
        .thenAnswer(call -> variables.get((String) call.getArguments()[0]));
    doAnswer(call -> {
      Object value = call.getArguments()[1];
      variables.put((String) call.getArguments()[0],
          value instanceof ObjectValue ? ((ObjectValue) value).getValue() : value);
      return null;
    }).when(performance).setVariableLocal(anyString(), any());
    return performance;
  }
}
