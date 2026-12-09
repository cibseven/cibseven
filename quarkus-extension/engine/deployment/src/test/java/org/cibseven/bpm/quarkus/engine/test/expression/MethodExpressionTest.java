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
package org.cibseven.bpm.quarkus.engine.test.expression;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Named;

import io.quarkus.test.QuarkusUnitTest;
import org.cibseven.bpm.engine.RepositoryService;
import org.cibseven.bpm.engine.RuntimeService;
import org.cibseven.bpm.engine.TaskService;
import org.cibseven.bpm.engine.delegate.DelegateExecution;
import org.cibseven.bpm.engine.delegate.JavaDelegate;
import org.cibseven.bpm.engine.runtime.ProcessInstance;
import org.cibseven.bpm.engine.task.Task;
import org.cibseven.bpm.quarkus.engine.extension.QuarkusProcessEngineConfiguration;
import org.cibseven.bpm.quarkus.engine.test.helper.ProcessEngineAwareExtension;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Method calls in JUEL expressions on Quarkus: on the execution, on the task and on named CDI
 * beans. Quarkus ArC does not implement {@code BeanManager#getELResolver()}, so these
 * expressions must not depend on it (CIB7-3041).
 */
public class MethodExpressionTest {

  protected static final String RESOURCE = "org/cibseven/bpm/quarkus/engine/test/expression/methodExpressions.bpmn";

  @RegisterExtension
  static final QuarkusUnitTest unitTest = new ProcessEngineAwareExtension()
      .setArchiveProducer(() -> ShrinkWrap.create(JavaArchive.class)
          .addClasses(MyConfig.class, CreditCheck.class, DelegateProvider.class, NamedDelegate.class)
          .addAsResource(RESOURCE));

  @ApplicationScoped
  static class MyConfig {

    @Produces
    public QuarkusProcessEngineConfiguration engineConfiguration() {
      QuarkusProcessEngineConfiguration engineConfig = new QuarkusProcessEngineConfiguration();
      engineConfig.setJobExecutorActivate(false);
      return engineConfig;
    }

  }

  @Named("creditCheck")
  @ApplicationScoped
  public static class CreditCheck {

    public boolean check(DelegateExecution execution) {
      return ((Number) execution.getVariable("amount")).intValue() > 100;
    }

  }

  @Named("delegateProvider")
  @ApplicationScoped
  public static class DelegateProvider {

    public JavaDelegate getDelegate() {
      return execution -> execution.setVariable("providedDelegateCalled", true);
    }

  }

  @Named("namedDelegate")
  @ApplicationScoped
  public static class NamedDelegate implements JavaDelegate {

    @Override
    public void execute(DelegateExecution execution) {
      execution.setVariable("namedDelegateCalled", true);
    }

  }

  @Inject
  RepositoryService repositoryService;

  @Inject
  RuntimeService runtimeService;

  @Inject
  TaskService taskService;

  protected String deploymentId;

  @BeforeEach
  public void deploy() {
    deploymentId = repositoryService.createDeployment()
        .addClasspathResource(RESOURCE)
        .deploy().getId();
  }

  @AfterEach
  public void undeploy() {
    repositoryService.deleteDeployment(deploymentId, true);
  }

  @Test
  public void shouldCallMethodInSequenceFlowCondition() {
    // when
    ProcessInstance highAmount = runtimeService.startProcessInstanceByKey("conditionProcess",
        Map.of("amount", 150));
    ProcessInstance lowAmount = runtimeService.startProcessInstanceByKey("conditionProcess",
        Map.of("amount", 50));

    // then the conditions ${execution.getVariable('amount') > 100} and <= 100 chose the branch
    assertThat(currentTask(highAmount).getTaskDefinitionKey()).isEqualTo("HighAmountTask");
    assertThat(currentTask(lowAmount).getTaskDefinitionKey()).isEqualTo("LowAmountTask");
  }

  @Test
  public void shouldCallMethodInServiceTaskExpression() {
    // when
    ProcessInstance processInstance = runtimeService.startProcessInstanceByKey("serviceTaskExpressionProcess");

    // then ${execution.setVariable('x', 1)} set the variable; JUEL reads the literal 1 as a Long
    assertThat(runtimeService.getVariable(processInstance.getId(), "x")).isEqualTo(1L);
  }

  @Test
  public void shouldCallMethodInTaskListenerExpression() {
    // when
    ProcessInstance processInstance = runtimeService.startProcessInstanceByKey("taskListenerProcess");

    // then the create listener ${task.setVariable('y', 2)} set the variable
    Task task = currentTask(processInstance);
    assertThat(task.getTaskDefinitionKey()).isEqualTo("TaskWithListener");
    assertThat(taskService.getVariable(task.getId(), "y")).isEqualTo(2L);
  }

  @Test
  public void shouldCallMethodOfNamedBean() {
    // when
    ProcessInstance processInstance = runtimeService.startProcessInstanceByKey("beanMethodProcess",
        Map.of("amount", 150));

    // then ${creditCheck.check(execution)} stored its result in the result variable
    assertThat(runtimeService.getVariable(processInstance.getId(), "approved")).isEqualTo(true);
  }

  @Test
  public void shouldUseDelegateReturnedByMethodOfNamedBean() {
    // when
    ProcessInstance processInstance = runtimeService.startProcessInstanceByKey("delegateFromMethodProcess");

    // then the delegate that ${delegateProvider.getDelegate()} returned was executed
    assertThat(runtimeService.getVariable(processInstance.getId(), "providedDelegateCalled")).isEqualTo(true);
  }

  @Test
  public void shouldUseNamedBeanAsDelegate() {
    // when
    ProcessInstance processInstance = runtimeService.startProcessInstanceByKey("namedDelegateProcess");

    // then ${namedDelegate} was resolved by name and executed, as before
    assertThat(runtimeService.getVariable(processInstance.getId(), "namedDelegateCalled")).isEqualTo(true);
  }

  protected Task currentTask(ProcessInstance processInstance) {
    return taskService.createTaskQuery().processInstanceId(processInstance.getId()).singleResult();
  }

}
