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
package org.cibseven.bpm.engine.test.api.multitenancy;

import static java.util.Arrays.asList;
import static java.util.Collections.singletonList;
import static java.util.Collections.singletonMap;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import java.util.List;

import org.cibseven.bpm.engine.HistoryService;
import org.cibseven.bpm.engine.IdentityService;
import org.cibseven.bpm.engine.ManagementService;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.RepositoryService;
import org.cibseven.bpm.engine.RuntimeService;
import org.cibseven.bpm.engine.batch.Batch;
import org.cibseven.bpm.engine.batch.history.HistoricBatch;
import org.cibseven.bpm.engine.history.HistoricJobLog;
import org.cibseven.bpm.engine.management.JobDefinition;
import org.cibseven.bpm.engine.runtime.Job;
import org.cibseven.bpm.engine.test.ProcessEngineRule;
import org.cibseven.bpm.engine.test.RequiredHistoryLevel;
import org.cibseven.bpm.engine.test.util.ProcessEngineTestRule;
import org.cibseven.bpm.engine.test.util.ProvidedProcessEngineRule;
import org.cibseven.bpm.engine.variable.Variables;
import org.cibseven.bpm.model.bpmn.Bpmn;
import org.cibseven.bpm.model.bpmn.BpmnModelInstance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A batch gets the tenant of the elements it works on, for all batch types
 * (CIB7-3128).
 */
@RequiredHistoryLevel(ProcessEngineConfiguration.HISTORY_FULL)
public class MultiTenancyBatchTenantIdTest {

  protected static final String TENANT_ONE = "tenant1";
  protected static final String TENANT_TWO = "tenant2";

  protected static final String DMN_FILE = "org/cibseven/bpm/engine/test/api/dmn/Example.dmn";

  protected static final BpmnModelInstance PROCESS = Bpmn.createExecutableProcess("process")
      .startEvent()
      .userTask("task")
      .endEvent()
      .done();

  protected static final BpmnModelInstance JOB_PROCESS = Bpmn.createExecutableProcess("jobProcess")
      .startEvent()
        .camundaAsyncAfter()
      .userTask()
      .endEvent()
      .done();

  protected static final BpmnModelInstance EXTERNAL_TASK_PROCESS = Bpmn.createExecutableProcess("externalTaskProcess")
      .startEvent()
      .serviceTask().camundaExternalTask("topic")
      .endEvent()
      .done();

  @RegisterExtension
  @Order(1) protected ProcessEngineRule engineRule = new ProvidedProcessEngineRule();
  @RegisterExtension
  @Order(2) protected ProcessEngineTestRule testRule = new ProcessEngineTestRule(engineRule);

  protected RepositoryService repositoryService;
  protected RuntimeService runtimeService;
  protected ManagementService managementService;
  protected HistoryService historyService;
  protected IdentityService identityService;

  protected String instanceOne;
  protected String instanceTwo;
  protected String instanceNoTenant;

  @BeforeEach
  public void init() {
    repositoryService = engineRule.getRepositoryService();
    runtimeService = engineRule.getRuntimeService();
    managementService = engineRule.getManagementService();
    historyService = engineRule.getHistoryService();
    identityService = engineRule.getIdentityService();

    testRule.deployForTenant(TENANT_ONE, PROCESS, JOB_PROCESS, EXTERNAL_TASK_PROCESS);
    testRule.deployForTenant(TENANT_TWO, PROCESS);
    testRule.deploy(PROCESS);

    instanceOne = startProcess("process", TENANT_ONE);
    instanceTwo = startProcess("process", TENANT_TWO);
    instanceNoTenant = runtimeService.createProcessInstanceByKey("process")
        .processDefinitionWithoutTenantId().execute().getId();
  }

  @AfterEach
  public void tearDown() {
    identityService.clearAuthentication();
    for (Batch batch : managementService.createBatchQuery().list()) {
      managementService.deleteBatch(batch.getId(), true);
    }
    for (HistoricBatch historicBatch : historyService.createHistoricBatchQuery().list()) {
      historyService.deleteHistoricBatch(historicBatch.getId());
    }
  }

  // batch types /////////////////////////////////////////////////////////////

  @Test
  public void shouldSetTenantIdForSuspension() {
    assertTenantOne(suspend(instanceOne));
  }

  @Test
  public void shouldSetTenantIdForSuspensionByQuery() {
    assertTenantOne(runtimeService.updateProcessInstanceSuspensionState()
        .byProcessInstanceQuery(runtimeService.createProcessInstanceQuery().processInstanceId(instanceOne))
        .suspendAsync());
  }

  @Test
  public void shouldSetTenantIdForSuspensionByHistoricQuery() {
    assertTenantOne(runtimeService.updateProcessInstanceSuspensionState()
        .byHistoricProcessInstanceQuery(historyService.createHistoricProcessInstanceQuery().processInstanceId(instanceOne))
        .suspendAsync());
  }

  @Test
  public void shouldSetTenantIdForSetVariables() {
    assertTenantOne(setVariables(instanceOne));
  }

  @Test
  public void shouldSetTenantIdForMessageCorrelation() {
    assertTenantOne(runtimeService.createMessageCorrelationAsync("message")
        .processInstanceIds(singletonList(instanceOne))
        .correlateAllAsync());
  }

  @Test
  public void shouldSetTenantIdForDeletion() {
    assertTenantOne(runtimeService.deleteProcessInstancesAsync(singletonList(instanceOne), null, "reason"));
  }

  @Test
  public void shouldSetTenantIdForHistoricDeletion() {
    assertTenantOne(historyService.deleteHistoricProcessInstancesAsync(singletonList(instanceOne), "reason"));
  }

  @Test
  public void shouldSetTenantIdForJobRetries() {
    startProcess("jobProcess", TENANT_ONE);
    String jobId = managementService.createJobQuery().singleResult().getId();

    assertTenantOne(managementService.setJobRetriesAsync(singletonList(jobId), 5));
  }

  @Test
  public void shouldSetTenantIdForJobRetriesByProcess() {
    String instanceId = startProcess("jobProcess", TENANT_ONE);

    assertTenantOne(managementService.setJobRetriesAsync(singletonList(instanceId),
        (org.cibseven.bpm.engine.runtime.ProcessInstanceQuery) null, 5));
  }

  @Test
  public void shouldSetTenantIdForExternalTaskRetries() {
    String instanceId = startProcess("externalTaskProcess", TENANT_ONE);

    assertTenantOne(engineRule.getExternalTaskService().updateRetries()
        .processInstanceIds(instanceId)
        .setAsync(5));
  }

  @Test
  public void shouldSetTenantIdForProcessRemovalTime() {
    assertTenantOne(historyService.setRemovalTimeToHistoricProcessInstances()
        .absoluteRemovalTime(new Date())
        .byIds(instanceOne)
        .executeAsync());
  }

  @Test
  public void shouldSetTenantIdForDecisionBatches() {
    testRule.deployForTenant(TENANT_ONE, DMN_FILE);
    engineRule.getDecisionService().evaluateDecisionByKey("decision")
        .decisionDefinitionTenantId(TENANT_ONE)
        .variables(Variables.createVariables().putValue("status", "silver").putValue("sum", 723))
        .evaluate();
    String decisionId = historyService.createHistoricDecisionInstanceQuery().singleResult().getId();

    assertTenantOne(historyService.setRemovalTimeToHistoricDecisionInstances()
        .absoluteRemovalTime(new Date())
        .byIds(decisionId)
        .executeAsync());
    assertTenantOne(historyService.deleteHistoricDecisionInstancesAsync(singletonList(decisionId), "reason"));
  }

  @Test
  public void shouldSetTenantIdForBatchRemovalTime() {
    Batch batch = suspend(instanceOne);

    assertTenantOne(historyService.setRemovalTimeToHistoricBatches()
        .absoluteRemovalTime(new Date())
        .byIds(batch.getId())
        .executeAsync());
    assertTenantOne(historyService.setRemovalTimeToHistoricBatches()
        .absoluteRemovalTime(new Date())
        .byQuery(historyService.createHistoricBatchQuery().batchId(batch.getId()))
        .executeAsync());
  }

  @Test
  public void shouldSetTenantIdForDeploymentDeletion() {
    String deploymentId = repositoryService.createDeploymentQuery().tenantIdIn(TENANT_ONE).singleResult().getId();

    assertTenantOne(repositoryService.deleteDeploymentsAsync(singletonList(deploymentId), null, true, false, false));
  }

  // elements of several tenants /////////////////////////////////////////////

  @Test
  public void shouldNotSetTenantIdForElementsOfDifferentTenants() {
    assertThat(suspend(instanceOne, instanceTwo).getTenantId()).isNull();
  }

  @Test
  public void shouldNotSetTenantIdForElementsWithoutTenant() {
    assertThat(suspend(instanceNoTenant).getTenantId()).isNull();
  }

  @Test
  public void shouldIgnoreElementsWithoutTenant() {
    assertTenantOne(suspend(instanceOne, instanceNoTenant));
  }

  @Test
  public void shouldIgnoreNonExistingIds() {
    assertTenantOne(suspend(instanceOne, "nonExisting"));
  }

  // visibility //////////////////////////////////////////////////////////////

  @Test
  public void shouldFilterBatchAndJobLogByTenant() {
    // given
    Batch batch = setVariables(instanceOne);
    executeBatchJobs(batch);

    // when
    authenticate(TENANT_TWO);
    // then
    assertThat(managementService.createBatchQuery().count()).isZero();
    assertThat(managementService.createBatchStatisticsQuery().count()).isZero();
    assertThat(historyService.createHistoricBatchQuery().count()).isZero();
    assertThat(jobLogs(batch)).isEmpty();

    // when
    authenticate(TENANT_ONE);
    // then
    assertThat(historyService.createHistoricBatchQuery().tenantIdIn(TENANT_ONE).count()).isEqualTo(1);
    assertThat(jobLogs(batch)).isNotEmpty()
        .extracting(HistoricJobLog::getTenantId).containsOnly(TENANT_ONE);
    assertThat(runtimeService.getVariable(instanceOne, "foo")).isEqualTo("bar");
  }

  // helper //////////////////////////////////////////////////////////////////

  protected void assertTenantOne(Batch batch) {
    assertThat(batch.getTenantId()).isEqualTo(TENANT_ONE);
    assertThat(managementService.createBatchQuery().batchId(batch.getId()).singleResult().getTenantId())
        .isEqualTo(TENANT_ONE);
    assertThat(historyService.createHistoricBatchQuery().batchId(batch.getId()).singleResult().getTenantId())
        .isEqualTo(TENANT_ONE);
    for (String id : asList(batch.getSeedJobDefinitionId(), batch.getMonitorJobDefinitionId(), batch.getBatchJobDefinitionId())) {
      JobDefinition jobDefinition = managementService.createJobDefinitionQuery().jobDefinitionId(id).singleResult();
      assertThat(jobDefinition.getTenantId()).isEqualTo(TENANT_ONE);
    }
  }

  protected Batch suspend(String... processInstanceIds) {
    return runtimeService.updateProcessInstanceSuspensionState()
        .byProcessInstanceIds(processInstanceIds)
        .suspendAsync();
  }

  protected Batch setVariables(String processInstanceId) {
    return runtimeService.setVariablesAsync(singletonList(processInstanceId), singletonMap("foo", "bar"));
  }

  protected void executeBatchJobs(Batch batch) {
    for (String id : asList(batch.getSeedJobDefinitionId(), batch.getBatchJobDefinitionId())) {
      for (Job job : managementService.createJobQuery().jobDefinitionId(id).list()) {
        managementService.executeJob(job.getId());
      }
    }
  }

  protected List<HistoricJobLog> jobLogs(Batch batch) {
    return historyService.createHistoricJobLogQuery().jobDefinitionId(batch.getBatchJobDefinitionId()).list();
  }

  protected String startProcess(String key, String tenantId) {
    return runtimeService.createProcessInstanceByKey(key).processDefinitionTenantId(tenantId).execute().getId();
  }

  protected void authenticate(String tenantId) {
    identityService.setAuthentication("user", null, singletonList(tenantId));
  }

}
