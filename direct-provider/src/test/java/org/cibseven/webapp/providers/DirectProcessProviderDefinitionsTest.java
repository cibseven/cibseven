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
package org.cibseven.webapp.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.cibseven.bpm.engine.AuthorizationException;
import org.cibseven.bpm.engine.BadUserRequestException;
import org.cibseven.bpm.engine.HistoryService;
import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.runtime.Incident;
import org.cibseven.bpm.engine.runtime.IncidentQuery;
import org.cibseven.bpm.engine.repository.Deployment;
import org.cibseven.bpm.engine.repository.DeploymentQuery;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.RepositoryService;
import org.cibseven.bpm.engine.RuntimeService;
import org.cibseven.bpm.engine.exception.NotFoundException;
import org.cibseven.bpm.engine.history.HistoricProcessInstanceQuery;
import org.cibseven.bpm.engine.repository.ProcessDefinition;
import org.cibseven.bpm.engine.repository.ProcessDefinitionQuery;
import org.cibseven.bpm.engine.rest.mapper.JacksonConfigurator;
import org.cibseven.webapp.Data;
import org.cibseven.webapp.auth.CIBUser;
import org.cibseven.webapp.exception.SystemException;
import org.cibseven.webapp.rest.model.Process;
import org.cibseven.webapp.rest.model.ProcessDiagram;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import tools.jackson.databind.ObjectMapper;

/**
 * Covers the process-definition side of {@link DirectProcessProvider}.
 * The process-instance side lives in {@link DirectProcessProviderTest}.
 */
public class DirectProcessProviderDefinitionsTest {

	private DirectProviderUtil directProviderUtil;
	private RepositoryService repositoryService;
	private RuntimeService runtimeService;
	private HistoryService historyService;
	private ProcessDefinitionQuery definitionQuery;
	private IncidentQuery incidentQuery;
	private DeploymentQuery deploymentQuery;
	private DirectProcessProvider processProvider;
	private CIBUser user;

	@BeforeEach
	void setUp() {
		user = new CIBUser("testUser");

		ProcessEngine processEngine = mock(ProcessEngine.class);
		repositoryService = mock(RepositoryService.class);
		runtimeService = mock(RuntimeService.class);
		historyService = mock(HistoryService.class);
		when(processEngine.getRepositoryService()).thenReturn(repositoryService);
		when(processEngine.getRuntimeService()).thenReturn(runtimeService);
		when(processEngine.getHistoryService()).thenReturn(historyService);

		definitionQuery = mock(ProcessDefinitionQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(repositoryService.createProcessDefinitionQuery()).thenReturn(definitionQuery);

		incidentQuery = mock(IncidentQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(incidentQuery.list()).thenReturn(List.of());
		when(runtimeService.createIncidentQuery()).thenReturn(incidentQuery);
		deploymentQuery = mock(DeploymentQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(repositoryService.createDeploymentQuery()).thenReturn(deploymentQuery);

		ObjectMapper objectMapper = JacksonConfigurator.configureObjectMapper();

		directProviderUtil = Mockito.spy(new DirectProviderUtil());
		doReturn(processEngine).when(directProviderUtil).getProcessEngine(any(CIBUser.class));
		doReturn(objectMapper).when(directProviderUtil).getObjectMapper(any(CIBUser.class));

		processProvider = new DirectProcessProvider(directProviderUtil, mock(SevenDirectProvider.class));
	}

	private ProcessDefinition mockDefinition(String id, String key, String name, int version) {
		ProcessDefinition definition = mock(ProcessDefinition.class);
		when(definition.getId()).thenReturn(id);
		when(definition.getKey()).thenReturn(key);
		when(definition.getName()).thenReturn(name);
		when(definition.getVersion()).thenReturn(version);
		return definition;
	}

	@Test
	void findProcesses_mapsEngineDefinitionsOntoTheWebclientModel() {
		ProcessDefinition definition = mockDefinition("id-1", "invoice", "Invoice Receipt", 3);
		when(definitionQuery.list()).thenReturn(List.of(definition));

		Collection<Process> processes = processProvider.findProcesses(user);

		assertThat(processes).hasSize(1);
		Process process = processes.iterator().next();
		assertThat(process.getId()).isEqualTo("id-1");
		assertThat(process.getKey()).isEqualTo("invoice");
		assertThat(process.getName()).isEqualTo("Invoice Receipt");
		// the engine models the version as an int, the webclient as a String
		assertThat(process.getVersion()).isEqualTo("3");
	}

	@Test
	void findProcesses_asksOnlyForTheLatestVersionOfEachDefinition() {
		when(definitionQuery.list()).thenReturn(List.of());

		processProvider.findProcesses(user);

		// the process list must not show one row per historical version
		verify(definitionQuery).latestVersion();
	}

	@Test
	void findProcesses_returnsEmptyWhenTheEngineHasNoDefinitions() {
		when(definitionQuery.list()).thenReturn(List.of());

		assertThat(processProvider.findProcesses(user)).isEmpty();
	}

	@Test
	void findProcessByDefinitionKey_restrictsToTheGivenTenant() {
		ProcessDefinition definition = mockDefinition("id-1", "invoice", "Invoice Receipt", 1);
		when(definitionQuery.singleResult()).thenReturn(definition);

		Process process = processProvider.findProcessByDefinitionKey("invoice", "tenant-a", user);

		assertThat(process.getKey()).isEqualTo("invoice");
		verify(definitionQuery).processDefinitionKey("invoice");
		verify(definitionQuery).latestVersion();
		verify(definitionQuery).tenantIdIn("tenant-a");
	}

	@Test
	void findProcessByDefinitionKey_withoutTenantExcludesTenantedDefinitions() {
		ProcessDefinition definition = mockDefinition("id-1", "invoice", "Invoice Receipt", 1);
		when(definitionQuery.singleResult()).thenReturn(definition);

		processProvider.findProcessByDefinitionKey("invoice", null, user);

		// a null tenant means "the untenanted definition", not "any tenant"
		verify(definitionQuery).withoutTenantId();
	}

	@Test
	void findProcessByDefinitionKey_throwsWhenNothingMatches() {
		when(definitionQuery.singleResult()).thenReturn(null);

		assertThatThrownBy(() -> processProvider.findProcessByDefinitionKey("invoice", null, user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("Process instance not found: invoice");
	}

	@Test
	void findProcessByDefinitionKey_throwsNamingTheTenantWhenOneWasGiven() {
		when(definitionQuery.singleResult()).thenReturn(null);

		assertThatThrownBy(() -> processProvider.findProcessByDefinitionKey("invoice", "tenant-a", user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("tenantId tenant-a");
	}

	@Test
	void findProcessVersionsByDefinitionKey_lazyLoadSkipsTheInstanceCounts() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		ProcessDefinition v1 = mockDefinition("id-1", "invoice", "Invoice Receipt", 1);
		when(definitionQuery.list()).thenReturn(List.of(v2, v1));

		Collection<Process> versions =
			processProvider.findProcessVersionsByDefinitionKey("invoice", null, Optional.of(true), user);

		assertThat(versions).extracting(Process::getVersion).containsExactly("2", "1");
		verify(historyService, Mockito.never()).createHistoricProcessInstanceQuery();
	}

	@Test
	void findProcessVersionsByDefinitionKey_withoutLazyLoadCountsInstancesPerVersion() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		when(definitionQuery.list()).thenReturn(List.of(v2));
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);
		// all, unfinished (suspended included), completed - in this order
		when(historyQuery.count()).thenReturn(9L, 2L, 7L);

		Collection<Process> versions =
			processProvider.findProcessVersionsByDefinitionKey("invoice", null, Optional.empty(), user);

		Process version = versions.iterator().next();
		assertThat(version.getAllInstances()).isEqualTo(9L);
		assertThat(version.getRunningInstances()).isEqualTo(2L);
		assertThat(version.getCompletedInstances()).isEqualTo(7L);
	}

	private Incident incidentOn(String definitionId) {
		Incident incident = mock(Incident.class);
		when(incident.getProcessDefinitionId()).thenReturn(definitionId);
		return incident;
	}

	@Test
	void findProcessVersionsByDefinitionKey_withoutLazyLoadAddsIncidentsAndDeploymentTime() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		when(v2.getDeploymentId()).thenReturn("dep-2");
		when(definitionQuery.list()).thenReturn(List.of(v2));
		// the incidents of the key, counted per version; those of a version not listed are left aside
		List<Incident> incidents = List.of(incidentOn("id-2"), incidentOn("id-2"), incidentOn("id-2"), incidentOn("other:1"));
		when(incidentQuery.list()).thenReturn(incidents);
		Deployment deployment = mock(Deployment.class);
		when(deployment.getId()).thenReturn("dep-2");
		when(deployment.getDeploymentTime()).thenReturn(new Date(0));
		when(deploymentQuery.singleResult()).thenReturn(deployment);
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);

		Process version = processProvider.findProcessVersionsByDefinitionKey("invoice", null, Optional.empty(), user).iterator().next();

		assertThat(version.getIncidents()).isEqualTo(3L);
		assertThat(version.getDeploymentTime()).startsWith("1970-01-01T");
		verify(incidentQuery).processDefinitionKeyIn("invoice");
		verify(incidentQuery, never()).tenantIdIn(any(String[].class));
		verify(deploymentQuery).deploymentId("dep-2");
	}

	@Test
	void findProcessVersionsByDefinitionKey_withoutLazyLoadAsksTheIncidentsOfTheGivenTenantOnly() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		when(definitionQuery.list()).thenReturn(List.of(v2));
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);

		processProvider.findProcessVersionsByDefinitionKey("invoice", "acme", Optional.empty(), user);

		verify(incidentQuery).processDefinitionKeyIn("invoice");
		verify(incidentQuery).tenantIdIn("acme");
	}

	@Test
	void findProcessVersionsByDefinitionKey_withoutLazyLoadLeavesOutWhatTheEngineDoesNotGive() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		when(v2.getDeploymentId()).thenReturn("dep-2");
		when(definitionQuery.list()).thenReturn(List.of(v2));
		when(deploymentQuery.singleResult()).thenThrow(new ProcessEngineException("no read permission"));
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);

		Process version = processProvider.findProcessVersionsByDefinitionKey("invoice", null, Optional.empty(), user).iterator().next();

		assertThat(version.getIncidents()).isZero();
		assertThat(version.getDeploymentTime()).isNull();
	}

	@Test
	void findProcessVersionsByDefinitionKey_lazyLoadAsksNoIncidentsNorDeployments() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		when(v2.getDeploymentId()).thenReturn("dep-2");
		when(definitionQuery.list()).thenReturn(List.of(v2));

		processProvider.findProcessVersionsByDefinitionKey("invoice", null, Optional.of(true), user);

		verify(incidentQuery, never()).list();
		verify(deploymentQuery, never()).singleResult();
	}

	@Test
	void findProcessVersionsByDefinitionKey_countsInstancesWithoutLoadingThem() {
		ProcessDefinition v2 = mockDefinition("id-2", "invoice", "Invoice Receipt", 2);
		ProcessDefinition v1 = mockDefinition("id-1", "invoice", "Invoice Receipt", 1);
		when(definitionQuery.list()).thenReturn(List.of(v2, v1));
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);

		processProvider.findProcessVersionsByDefinitionKey("invoice", null, Optional.empty(), user);

		// three count queries per version, like the REST provider; no historic instance is loaded
		verify(historyQuery, Mockito.times(6)).count();
		verify(historyQuery, Mockito.times(2)).unfinished();
		verify(historyQuery, Mockito.times(2)).completed();
		verify(historyQuery, never()).unlimitedList();
		verify(historyQuery, never()).list();
	}

	@Test
	void findProcessById_mapsTheDefinitionAndSkipsCountsWhenExtraInfoIsAbsent() {
		ProcessDefinition definition = mockDefinition("id-1", "invoice", "Invoice Receipt", 1);
		when(repositoryService.getProcessDefinition("id-1")).thenReturn(definition);

		Process process = processProvider.findProcessById("id-1", Optional.empty(), user);

		assertThat(process.getId()).isEqualTo("id-1");
		assertThat(process.getAllInstances()).isZero();
		// no history query should have been needed
		verify(historyService, Mockito.never()).createHistoricProcessInstanceQuery();
	}

	@Test
	void findProcessById_withExtraInfoCountsAllUnfinishedAndCompletedInstances() {
		ProcessDefinition definition = mockDefinition("id-1", "invoice", "Invoice Receipt", 1);
		when(repositoryService.getProcessDefinition("id-1")).thenReturn(definition);
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);
		when(historyQuery.count()).thenReturn(10L, 4L, 6L);

		Process process = processProvider.findProcessById("id-1", Optional.of(true), user);

		// three separate counts, in this order: all, unfinished, completed
		assertThat(process.getAllInstances()).isEqualTo(10L);
		assertThat(process.getRunningInstances()).isEqualTo(4L);
		assertThat(process.getCompletedInstances()).isEqualTo(6L);
	}

	@Test
	void findProcessById_wrapsEngineFailureInSystemException() {
		when(repositoryService.getProcessDefinition("missing"))
			.thenThrow(new ProcessEngineException("no such definition"));

		assertThatThrownBy(() -> processProvider.findProcessById("missing", Optional.empty(), user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("No matching definition with id missing");
	}

	@Test
	void findProcessById_passesAMissingPermissionOn() {
		AuthorizationException denied = new AuthorizationException("denied");
		when(repositoryService.getProcessDefinition("id-1")).thenThrow(denied);

		assertThatThrownBy(() -> processProvider.findProcessById("id-1", Optional.empty(), user)).isSameAs(denied);
	}

	@Test
	void findProcessDefinitionNames_asksForAllIdsInOneQuery() {
		// two versions of a short key and a long key, whose id is a plain UUID (CIB7-2246)
		ProcessDefinition v1 = mockDefinition("order:1:aaa", "order", "Order (v1)", 1);
		ProcessDefinition v2 = mockDefinition("order:2:bbb", "order", "Order (v2)", 2);
		ProcessDefinition longKey = mockDefinition("0f8e2c4a-uuid", "a-very-long-key", "Long (v1)", 1);
		when(definitionQuery.listPage(0, 3)).thenReturn(List.of(v1, v2, longKey));

		Map<String, String> names = processProvider.findProcessDefinitionNames(
			List.of("order:1:aaa", "order:2:bbb", "0f8e2c4a-uuid"), user);

		assertThat(names).isEqualTo(Map.of(
			"order:1:aaa", "Order (v1)", "order:2:bbb", "Order (v2)", "0f8e2c4a-uuid", "Long (v1)"));
		verify(repositoryService).createProcessDefinitionQuery();
		verify(definitionQuery).processDefinitionIdIn("order:1:aaa", "order:2:bbb", "0f8e2c4a-uuid");
		verify(repositoryService, never()).getProcessDefinition(any());
	}

	@Test
	void findProcessDefinitionNames_asksForABoundedPage() {
		// with queryMaxResultsLimit set, the engine refuses an unbounded list() for an authenticated user
		when(definitionQuery.list()).thenThrow(new BadUserRequestException("An unbound number of results is forbidden!"));
		ProcessDefinition v1 = mockDefinition("order:1:aaa", "order", "Order (v1)", 1);
		when(definitionQuery.listPage(0, 2)).thenReturn(List.of(v1));

		assertThat(processProvider.findProcessDefinitionNames(List.of("order:1:aaa", "order:2:bbb"), user))
			.containsOnlyKeys("order:1:aaa");
		verify(definitionQuery, never()).list();
	}

	@Test
	void findProcessDefinitionNames_leavesOutWhatTheQueryDoesNotReturn() {
		// the engine filters out the definitions the user may not read, and deleted ones
		ProcessDefinition readable = mockDefinition("order:1:aaa", "order", "Order (v1)", 1);
		when(definitionQuery.listPage(0, 2)).thenReturn(List.of(readable));

		assertThat(processProvider.findProcessDefinitionNames(List.of("order:1:aaa", "secret:1:ccc"), user))
			.containsOnlyKeys("order:1:aaa");
	}

	@Test
	void findProcessDefinitionNames_keepsANamelessDefinitionWithANullName() {
		ProcessDefinition nameless = mockDefinition("order:1:aaa", "order", null, 1);
		when(definitionQuery.listPage(0, 1)).thenReturn(List.of(nameless));

		assertThat(processProvider.findProcessDefinitionNames(List.of("order:1:aaa"), user))
			.containsOnlyKeys("order:1:aaa").containsEntry("order:1:aaa", null);
	}

	@Test
	void findProcessDefinitionNames_dropsNullEmptyAndRepeatedIds() {
		// processDefinitionIdIn would reject the whole array for one null element
		ProcessDefinition v1 = mockDefinition("order:1:aaa", "order", "Order (v1)", 1);
		when(definitionQuery.listPage(0, 1)).thenReturn(List.of(v1));

		assertThat(processProvider.findProcessDefinitionNames(Arrays.asList("order:1:aaa", null, "", "order:1:aaa"), user))
			.containsOnlyKeys("order:1:aaa");
		verify(definitionQuery).processDefinitionIdIn("order:1:aaa");
	}

	@Test
	void findProcessDefinitionNames_skipsTheQueryForNoIds() {
		assertThat(processProvider.findProcessDefinitionNames(List.of(), user)).isEmpty();
		assertThat(processProvider.findProcessDefinitionNames(null, user)).isEmpty();
		assertThat(processProvider.findProcessDefinitionNames(Arrays.asList(null, ""), user)).isEmpty();

		verify(repositoryService, never()).createProcessDefinitionQuery();
	}

	@Test
	void findProcessDefinitionNames_wrapsEngineFailureInSystemException() {
		when(definitionQuery.listPage(0, 1)).thenThrow(new ProcessEngineException("database down"));

		assertThatThrownBy(() -> processProvider.findProcessDefinitionNames(List.of("order:1:aaa"), user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("order:1:aaa")
			.hasCauseInstanceOf(ProcessEngineException.class);
	}

	@Test
	void findProcessDefinitionNames_passesAMissingPermissionOn() {
		AuthorizationException denied = new AuthorizationException("denied");
		when(definitionQuery.listPage(0, 1)).thenThrow(denied);

		assertThatThrownBy(() -> processProvider.findProcessDefinitionNames(List.of("order:1:aaa"), user)).isSameAs(denied);
	}

	@Test
	void findProcessDefinitionNames_overridesTheInterfaceMethod() throws Exception {
		// the method has no @Override, so a signature change in cibseven-interfaces would silently bring back
		// the interface's default, one findProcessById per id
		Method declared = Arrays.stream(IProcessProvider.class.getMethods())
			.filter(method -> method.getName().equals("findProcessDefinitionNames"))
			.findFirst().orElse(null);
		assumeTrue(declared != null, "this cibseven-interfaces build has no findProcessDefinitionNames yet");

		Method implemented = DirectProcessProvider.class.getMethod(declared.getName(), declared.getParameterTypes());
		assertThat(implemented.getDeclaringClass()).isEqualTo(DirectProcessProvider.class);
		assertThat(implemented.getReturnType()).isEqualTo(declared.getReturnType());
	}

	@Test
	void countProcessesInstancesHistory_passesTheFilterToTheEngineQuery() {
		HistoricProcessInstanceQuery historyQuery =
			mock(HistoricProcessInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricProcessInstanceQuery()).thenReturn(historyQuery);
		when(historyQuery.count()).thenReturn(42L);

		Map<String, Object> filters = new HashMap<>();
		filters.put("processDefinitionId", "id-1");

		assertThat(processProvider.countProcessesInstancesHistory(filters, user)).isEqualTo(42L);
		verify(historyQuery).processDefinitionId("id-1");
	}

	@Test
	void fetchDiagram_readsTheBpmnXmlFromTheEngine() {
		String xml = "<definitions id=\"d\"/>";
		when(repositoryService.getProcessModel("id-1"))
			.thenReturn(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

		ProcessDiagram diagram = processProvider.fetchDiagram("id-1", user);

		assertThat(diagram.getId()).isEqualTo("id-1");
		assertThat(diagram.getBpmn20Xml()).isEqualTo(xml);
	}

	@Test
	void fetchDiagram_wrapsNotFoundInSystemException() {
		when(repositoryService.getProcessModel("missing")).thenThrow(new NotFoundException("gone"));

		assertThatThrownBy(() -> processProvider.fetchDiagram("missing", user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("No matching definition with id missing");
	}

	@Test
	void fetchDiagram_letsAuthorizationFailuresThrough() {
		when(repositoryService.getProcessModel("id-1")).thenThrow(new AuthorizationException("denied"));

		// must stay an AuthorizationException so the REST layer can answer 403 rather than 500
		assertThatThrownBy(() -> processProvider.fetchDiagram("id-1", user))
			.isInstanceOf(AuthorizationException.class);
	}

	@Test
	void downloadBpmn_wrapsTheDiagramXmlAsANamedBpmnAttachment() {
		String xml = "<definitions id=\"d\"/>";
		when(repositoryService.getProcessModel("id-1"))
			.thenReturn(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));

		Data data = processProvider.downloadBpmn("id-1", "invoice.bpmn", user);

		assertThat(data.getName()).isEqualTo("invoice.bpmn");
		assertThat(data.getContentType()).isEqualTo("application/bpmn+xml");
		assertThat(data.getSize()).isEqualTo(xml.getBytes(StandardCharsets.UTF_8).length);
	}

	@Test
	void downloadBpmn_returnsTheModelBytesUnchanged() throws Exception {
		// the XML declaration promises UTF-8, so the bytes must not follow the JVM default charset (CIB7-2206)
		byte[] model = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><definitions name=\"Prüfung 審査\"/>"
			.getBytes(StandardCharsets.UTF_8);
		when(repositoryService.getProcessModel("id-1")).thenReturn(new ByteArrayInputStream(model));

		Data data = processProvider.downloadBpmn("id-1", "invoice.bpmn", user);

		assertThat(data.getSize()).isEqualTo(model.length);
		assertThat(data.getInputStream().readAllBytes()).isEqualTo(model);
	}

	@Test
	void deleteProcessInstance_stopsTheInstanceAsExternallyTerminated() {
		processProvider.deleteProcessInstance("instance-1", user);

		// same as engine-rest, so the historic state is EXTERNALLY_TERMINATED and not INTERNALLY_TERMINATED
		verify(runtimeService).deleteProcessInstance("instance-1", null, false, true);
		verify(runtimeService, never()).deleteProcessInstance("instance-1", null);
	}

	@Test
	void suspendProcessDefinition_wrapsIllegalArgumentInSystemException() {
		// an unparseable execution date is the realistic trigger
		assertThatThrownBy(() -> processProvider.suspendProcessDefinition(
				"id-1", Boolean.TRUE, Boolean.FALSE, "not-a-date", user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("Could not update the suspension state of Process Definitions");
	}
}
