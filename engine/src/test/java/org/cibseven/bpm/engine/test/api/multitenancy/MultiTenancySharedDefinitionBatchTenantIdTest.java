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

import static org.assertj.core.api.Assertions.assertThat;

import org.cibseven.bpm.engine.RuntimeService;
import org.cibseven.bpm.engine.batch.Batch;
import org.cibseven.bpm.engine.repository.ProcessDefinition;
import org.cibseven.bpm.engine.test.ProcessEngineRule;
import org.cibseven.bpm.engine.test.api.runtime.migration.models.ProcessModels;
import org.cibseven.bpm.engine.test.util.ProcessEngineBootstrapRule;
import org.cibseven.bpm.engine.test.util.ProcessEngineTestRule;
import org.cibseven.bpm.engine.test.util.ProvidedProcessEngineRule;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * The instances of a definition without tenant can have a tenant. The batch
 * gets the tenant of the instances, not the one of the definition (CIB7-3128).
 */
public class MultiTenancySharedDefinitionBatchTenantIdTest {

  protected static final String TENANT_ONE = "tenant1";

  @RegisterExtension
  @Order(1) public static ProcessEngineBootstrapRule bootstrapRule = new ProcessEngineBootstrapRule(
      configuration -> configuration.setTenantIdProvider(new StaticTenantIdTestProvider(TENANT_ONE)));
  @RegisterExtension
  @Order(2) protected ProcessEngineRule engineRule = new ProvidedProcessEngineRule(bootstrapRule);
  @RegisterExtension
  @Order(3) protected ProcessEngineTestRule testRule = new ProcessEngineTestRule(engineRule);

  @Test
  public void shouldUseTenantOfInstance() {
    // given
    RuntimeService runtimeService = engineRule.getRuntimeService();
    ProcessDefinition definition = testRule.deployAndGetDefinition(ProcessModels.ONE_TASK_PROCESS);
    String instanceId = runtimeService.startProcessInstanceById(definition.getId()).getId();

    // when
    Batch batch = runtimeService.updateProcessInstanceSuspensionState()
        .byProcessInstanceIds(instanceId)
        .suspendAsync();

    // then
    assertThat(definition.getTenantId()).isNull();
    assertThat(batch.getTenantId()).isEqualTo(TENANT_ONE);

    engineRule.getManagementService().deleteBatch(batch.getId(), true);
  }

}
