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
package org.cibseven.bpm.engine.test.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.cibseven.bpm.engine.impl.ProcessDefinitionQueryImpl;
import org.cibseven.bpm.engine.impl.interceptor.CommandContext;
import org.cibseven.bpm.engine.repository.ProcessDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A process definition list must not fail when a listed deployment is deleted
 * while the query runs (CIB7-2929).
 *
 * The query selects the definitions and then loads each BPMN model to read its
 * documentation. The deployment delete removes the model from the cache at once
 * and its resource rows on commit. When the commit falls between the two reads,
 * the model load used to fail the whole list with
 * DeploymentResourceNotFoundException.
 *
 * <pre>
 *   Test thread              Query thread
 *                            select definitions
 *                            (sync)
 *   delete deployment
 *   (commit)
 *                            load BPMN models: resource is gone
 * </pre>
 */
public class CompetingProcessDefinitionQueryAndDeploymentDeletionTest extends ConcurrencyTestCase {

  protected static final String KEPT_RESOURCE = "org/cibseven/bpm/engine/test/repository/one.bpmn20.xml";
  protected static final String DELETED_RESOURCE = "org/cibseven/bpm/engine/test/repository/two.bpmn20.xml";

  protected String keptDeploymentId;

  @AfterEach
  public void deleteKeptDeployment() {
    if (keptDeploymentId != null) {
      repositoryService.deleteDeployment(keptDeploymentId, true);
    }
  }

  @Test
  public void shouldListDefinitionsWhenDeploymentIsDeletedBeforeModelLoad() {
    // given
    keptDeploymentId = repositoryService.createDeployment()
        .addClasspathResource(KEPT_RESOURCE).deploy().getId();
    String deletedDeploymentId = repositoryService.createDeployment()
        .addClasspathResource(DELETED_RESOURCE).deploy().getId();

    PausingProcessDefinitionListCmd queryCmd = new PausingProcessDefinitionListCmd();
    ThreadControl queryThread = executeControllableCommand(queryCmd);
    queryThread.reportInterrupts();
    // the query thread has selected both definitions
    queryThread.waitForSync();

    // when
    repositoryService.deleteDeployment(deletedDeploymentId, true);
    queryThread.waitUntilDone();

    // then
    assertThat(queryThread.getException()).isNull();
    List<ProcessDefinition> definitions = queryCmd.result;
    assertThat(definitions).extracting(ProcessDefinition::getKey).containsExactly("one", "two");
    // the kept definition still gets its documentation
    assertThat(definitions.get(0).getDescription()).isEqualTo("Desc one");
    // the deleted definition is returned as selected, without documentation
    assertThat(definitions.get(1).getDeploymentId()).isEqualTo(deletedDeploymentId);
    assertThat(definitions.get(1).getDescription()).isNull();
  }

  /**
   * Lists the definitions and returns control to the test thread between the
   * select of the definitions and the load of their BPMN models.
   */
  protected static class PausingProcessDefinitionListCmd extends ControllableCommand<Void> {

    protected volatile List<ProcessDefinition> result;

    @Override
    public Void execute(CommandContext commandContext) {
      ProcessDefinitionQueryImpl query = new PausingProcessDefinitionQuery(monitor);
      query.orderByProcessDefinitionKey().asc();
      result = query.executeList(commandContext, null);
      return null;
    }
  }

  protected static class PausingProcessDefinitionQuery extends ProcessDefinitionQueryImpl {

    private static final long serialVersionUID = 1L;

    protected final transient ThreadControl monitor;

    public PausingProcessDefinitionQuery(ThreadControl monitor) {
      this.monitor = monitor;
    }

    @Override
    protected void addProcessDefinitionToCacheAndRetrieveDocumentation(List<ProcessDefinition> list) {
      monitor.sync();
      super.addProcessDefinitionToCacheAndRetrieveDocumentation(list);
    }
  }

}
