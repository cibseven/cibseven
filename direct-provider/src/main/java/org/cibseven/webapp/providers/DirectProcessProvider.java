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

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.io.IOUtils;
import org.cibseven.bpm.engine.AuthorizationException;
import org.cibseven.bpm.engine.FormService;
import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.exception.NotFoundException;
import org.cibseven.bpm.engine.exception.NullValueException;
import org.cibseven.bpm.engine.form.StartFormData;
import org.cibseven.bpm.engine.history.HistoricActivityStatistics;
import org.cibseven.bpm.engine.history.HistoricActivityStatisticsPostQuery;
import org.cibseven.bpm.engine.history.HistoricActivityStatisticsQuery;
import org.cibseven.bpm.engine.history.HistoricProcessInstance;
import org.cibseven.bpm.engine.history.HistoricProcessInstanceQuery;
import org.cibseven.bpm.engine.impl.form.validator.FormFieldValidationException;
import org.cibseven.bpm.engine.impl.util.IoUtil;
import org.cibseven.bpm.engine.management.ActivityStatistics;
import org.cibseven.bpm.engine.management.ActivityStatisticsQuery;
import org.cibseven.bpm.engine.management.ProcessDefinitionStatistics;
import org.cibseven.bpm.engine.management.ProcessDefinitionStatisticsQuery;
import org.cibseven.bpm.engine.repository.ProcessDefinition;
import org.cibseven.bpm.engine.repository.ProcessDefinitionQuery;
import org.cibseven.bpm.engine.rest.dto.HistoryTimeToLiveDto;
import org.cibseven.bpm.engine.rest.dto.StatisticsResultDto;
import org.cibseven.bpm.engine.rest.dto.VariableValueDto;
import org.cibseven.bpm.engine.rest.dto.history.HistoricActivityStatisticsDto;
import org.cibseven.bpm.engine.rest.dto.history.HistoricActivityStatisticsPostQueryDto;
import org.cibseven.bpm.engine.rest.dto.history.HistoricProcessInstanceDto;
import org.cibseven.bpm.engine.rest.dto.history.HistoricProcessInstanceQueryDto;
import org.cibseven.bpm.engine.rest.dto.repository.ActivityStatisticsResultDto;
import org.cibseven.bpm.engine.rest.dto.repository.CalledProcessDefinitionDto;
import org.cibseven.bpm.engine.rest.dto.repository.DeploymentDto;
import org.cibseven.bpm.engine.rest.dto.repository.ProcessDefinitionDiagramDto;
import org.cibseven.bpm.engine.rest.dto.repository.ProcessDefinitionDto;
import org.cibseven.bpm.engine.rest.dto.repository.ProcessDefinitionQueryDto;
import org.cibseven.bpm.engine.rest.dto.repository.ProcessDefinitionStatisticsResultDto;
import org.cibseven.bpm.engine.rest.dto.repository.ProcessDefinitionSuspensionStateDto;
import org.cibseven.bpm.engine.rest.dto.runtime.ProcessInstanceDto;
import org.cibseven.bpm.engine.rest.dto.runtime.ProcessInstanceQueryDto;
import org.cibseven.bpm.engine.rest.dto.runtime.ProcessInstanceSuspensionStateDto;
import org.cibseven.bpm.engine.rest.dto.runtime.ProcessInstanceWithVariablesDto;
import org.cibseven.bpm.engine.rest.dto.runtime.StartProcessInstanceDto;
import org.cibseven.bpm.engine.rest.dto.runtime.modification.ProcessInstanceModificationInstructionDto;
import org.cibseven.bpm.engine.rest.dto.task.FormDto;
import org.cibseven.bpm.engine.rest.exception.RestException;
import org.cibseven.bpm.engine.rest.impl.history.HistoricActivityStatisticsQueryDto;
import org.cibseven.bpm.engine.rest.util.ApplicationContextPathUtil;
import org.cibseven.bpm.engine.runtime.IncidentQuery;
import org.cibseven.bpm.engine.runtime.ProcessInstanceQuery;
import org.cibseven.bpm.engine.runtime.ProcessInstanceWithVariables;
import org.cibseven.bpm.engine.runtime.ProcessInstantiationBuilder;
import org.cibseven.bpm.engine.variable.value.TypedValue;
import org.cibseven.webapp.Data;
import org.cibseven.webapp.auth.CIBUser;
import org.cibseven.webapp.config.WebclientJsonMapper;
import org.cibseven.webapp.exception.ExpressionEvaluationException;
import org.cibseven.webapp.exception.NoObjectFoundException;
import org.cibseven.webapp.exception.SystemException;
import org.cibseven.webapp.exception.UnsupportedTypeException;
import org.cibseven.webapp.rest.model.Deployment;
import org.cibseven.webapp.rest.model.HistoryProcessInstance;
import org.cibseven.webapp.rest.model.HistoryStatistics;
import org.cibseven.webapp.rest.model.Incident;
import org.cibseven.webapp.rest.model.Process;
import org.cibseven.webapp.rest.model.ProcessDiagram;
import org.cibseven.webapp.rest.model.ProcessInstance;
import org.cibseven.webapp.rest.model.ProcessStart;
import org.cibseven.webapp.rest.model.ProcessStatistics;
import org.cibseven.webapp.rest.model.StartForm;
import org.cibseven.webapp.rest.model.Variable;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.ResponseEntity;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class DirectProcessProvider implements IProcessProvider {

	private static final String FETCH_INCIDENTS = "fetchIncidents";

	SevenDirectProvider sevenDirectProvider;
	DirectProviderUtil directProviderUtil;

	DirectProcessProvider(DirectProviderUtil directProviderUtil, SevenDirectProvider sevenDirectProvider){
		this.directProviderUtil = directProviderUtil;
		this.sevenDirectProvider = sevenDirectProvider;
	}

	@Override
	public Collection<Process> findProcesses(CIBUser user) {
		MultivaluedMap<String, String> queryParameters = new MultivaluedHashMap<>();
		// ProcessProvider adds: "?latestVersion=true&sortBy=name&sortOrder=desc";"
		queryParameters.add("latestVersion", "true");
		queryParameters.add("sortBy", "name");
		queryParameters.add("sortOrder", "desc");
		ProcessDefinitionQueryDto queryDto = new ProcessDefinitionQueryDto(directProviderUtil.getObjectMapper(user), queryParameters);

		ProcessDefinitionQuery query = queryDto.toQuery(directProviderUtil.getProcessEngine(user));
		return directProviderUtil.listAndConvert(query, null, null, ProcessDefinitionDto::fromProcessDefinition, Process.class, user);
	}

	@Override
	public Collection<Process> findProcessesWithInfo(CIBUser user) {
		Map<String, Object> queryParams = new HashMap<>();
		queryParams.put("failedJobs", true);
		queryParams.put("incidents", true);
		Collection<ProcessStatistics> statisticsCollection = getProcessStatistics(queryParams, user);
		// Group by key and tenant ID to consolidate different versions
		List<ProcessStatistics> groupedStatistics = sevenDirectProvider.getProcessProvider()
				.groupProcessStatisticsByKeyAndTenant(statisticsCollection);
		// Build Process objects directly from grouped ProcessStatistics
		return groupedStatistics.stream().map(stats -> {
			Process process = directProviderUtil.convertValue(stats.getDefinition(), Process.class, user);

			// Set aggregated statistics data
			process.setRunningInstances(stats.getInstances());
			// Calculate total incidents from all incident types
			long totalIncidents = stats.getIncidents() != null
					? stats.getIncidents().stream().mapToLong(incident -> incident.getIncidentCount()).sum()
					: 0L;
			process.setIncidents(totalIncidents);

			// Set default values for fields not available in statistics
			process.setAllInstances(stats.getInstances()); // Same as running instances for now
			process.setCompletedInstances(0L); // Would need separate call to get completed instances

			return process;
		}).collect(Collectors.toList());

	}

	@Override
	public List<ProcessStatistics> groupProcessStatisticsByKeyAndTenant(Collection<ProcessStatistics> processStatistics) {
		return groupProcessStatisticsByKeyAndTenantImpl(processStatistics);
	}

	public Collection<ProcessStatistics> getProcessStatistics(Map<String, Object> queryParams, CIBUser user) {
		ObjectMapper objectMapper = directProviderUtil.getObjectMapper(user);
		Boolean includeIncidents = getBooleanValueFromObject(queryParams.get("incidents"), objectMapper);

		String includeIncidentsForType = (String) queryParams.get("incidentsForType");
		Boolean includeRootIncidents = getBooleanValueFromObject(queryParams.get("rootIncidents"), objectMapper);

		Boolean includeFailedJobs = getBooleanValueFromObject(queryParams.get("failedJobs"), objectMapper);
		if (includeIncidents != null && includeIncidents.booleanValue() && includeIncidentsForType != null
				&& !includeIncidentsForType.isBlank()) {
			throw new SystemException(
					"Only one of the query parameter includeIncidents or includeIncidentsForType can be set.");
		}

		if (includeIncidents != null && includeIncidents.booleanValue() && includeRootIncidents != null
				&& includeRootIncidents.booleanValue()) {
			throw new SystemException("Only one of the query parameter includeIncidents or includeRootIncidents can be set.");
		}

		if (includeRootIncidents != null && includeRootIncidents.booleanValue() && includeIncidentsForType != null
				&& !includeIncidentsForType.isBlank()) {
			throw new SystemException(
					"Only one of the query parameter includeRootIncidents or includeIncidentsForType can be set.");
		}

		ProcessDefinitionStatisticsQuery query = directProviderUtil.getProcessEngine(user).getManagementService().createProcessDefinitionStatisticsQuery();

		if (includeFailedJobs != null && includeFailedJobs) {
			query.includeFailedJobs();
		}

		if (includeIncidents != null && includeIncidents) {
			query.includeIncidents();
		} else if (includeIncidentsForType != null) {
			query.includeIncidentsForType(includeIncidentsForType);
		} else if (includeRootIncidents != null && includeRootIncidents) {
			query.includeRootIncidents();
		}

		List<ProcessDefinitionStatistics> queryResults = query.unlimitedList();

		Collection<ProcessStatistics> processStatistics = new ArrayList<>();
		for (ProcessDefinitionStatistics queryResult : queryResults) {
			processStatistics.add(directProviderUtil.getObjectMapper(user).convertValue(
					ProcessDefinitionStatisticsResultDto.fromProcessDefinitionStatistics(queryResult), ProcessStatistics.class));
		}
		return processStatistics;
	}

	private Boolean getBooleanValueFromObject(Object value, ObjectMapper objectMapper) {
		return objectMapper.convertValue(value, Boolean.class);
	}

	@Override
	public Collection<Process> findProcessesWithFilters(String filters, CIBUser user) {
		Map<String, String> filterMap = new HashMap<>();
		String[] splitFilter = filters.split("&");
		for (String params : splitFilter) {
			String[] splitValue = params.split("=");
			if (splitValue.length > 1)
				filterMap.put(splitValue[0], URLDecoder.decode(splitValue[1], Charset.forName("UTF-8")));
		}
		ObjectMapper objectMapper = directProviderUtil.getObjectMapper(user);
		ProcessDefinitionQueryDto queryDto = directProviderUtil.parseQueryDto(filterMap, ProcessDefinitionQueryDto.class, user);
		ProcessEngine processEngine = directProviderUtil.getProcessEngine(user);
		ProcessDefinitionQuery query = queryDto.toQuery(processEngine);
		List<Process> processes = directProviderUtil.listAndConvert(query, null, null, 
				ProcessDefinitionDto::fromProcessDefinition, Process.class, user);

		for (Process process : processes) {
			ProcessInstanceQueryDto processInstanceQueryDto = new ProcessInstanceQueryDto();
			queryDto.setObjectMapper(objectMapper);
			processInstanceQueryDto.setProcessDefinitionId(process.getId());
			process.setRunningInstances(processInstanceQueryDto.toQuery(processEngine).count());
		}
		return processes;
	}

	@Override
	public Process findProcessByDefinitionKey(String key, String tenantId, CIBUser user) {
		ProcessDefinitionQuery query = directProviderUtil.getProcessEngine(user).getRepositoryService().createProcessDefinitionQuery().processDefinitionKey(key)
				.latestVersion();
		if (tenantId != null)
			query.tenantIdIn(new String[] { tenantId });
		else
			query.withoutTenantId();
		ProcessDefinition instance = query.singleResult();
		if (instance == null) {
			if (tenantId != null)
				throw new SystemException("Process instance " + key + " not found with tenantId " + tenantId);
			else
				throw new SystemException("Process instance not found: " + key);
		}
		Process process = directProviderUtil.convertValue(ProcessDefinitionDto.fromProcessDefinition(instance), Process.class, user);
		return process;
	}

	@Override
	public Collection<Process> findProcessVersionsByDefinitionKey(String key, String tenantId, Optional<Boolean> lazyLoad,
			CIBUser user) {
		// returns same array but in different order
		ProcessDefinitionQueryDto queryDto = new ProcessDefinitionQueryDto();
		queryDto.setKey(key);
		queryDto.setSortBy("version");
		queryDto.setSortOrder("desc");
		if (tenantId != null)
			queryDto.setTenantIdIn(Arrays.asList(tenantId));
		else
			queryDto.setWithoutTenantId(true);
		ProcessDefinitionQuery query = queryDto.toQuery(directProviderUtil.getProcessEngine(user));
		List<Process> processes = directProviderUtil.listAndConvert(query, null, null, 
				ProcessDefinitionDto::fromProcessDefinition, Process.class, user);

		if (!lazyLoad.isPresent() || (lazyLoad.isPresent() && !lazyLoad.get())) {
			Map<String, Long> incidentsById = countIncidentsByDefinitionId(key, tenantId, user);
			for (Process process : processes) {
				process.setIncidents(incidentsById.getOrDefault(process.getId(), 0L));
				process.setDeploymentTime(findDeploymentTime(process.getDeploymentId(), user));
				setInstanceCounts(process, user);
			}
		}
		return processes;
	}

	/**
	 * All, running (unfinished, so suspended ones included) and completed instances of one version, as
	 * count queries: no historic instance is loaded. Same semantics as the REST ProcessProvider.
	 */
	private void setInstanceCounts(Process process, CIBUser user) {
		process.setAllInstances(countProcessesInstancesHistory(Map.of("processDefinitionId", process.getId()), user));
		process.setRunningInstances(countProcessesInstancesHistory(
				Map.of("processDefinitionId", process.getId(), "unfinished", true), user));
		process.setCompletedInstances(countProcessesInstancesHistory(
				Map.of("processDefinitionId", process.getId(), "completed", true), user));
	}

	/**
	 * Open incidents per version, from one incident query filtered by key. There is no withoutTenantId on
	 * incidents: the ones of other tenants are dropped when matched by definition id.
	 */
	private Map<String, Long> countIncidentsByDefinitionId(String key, String tenantId, CIBUser user) {
		IncidentQuery query = directProviderUtil.getProcessEngine(user).getRuntimeService().createIncidentQuery()
				.processDefinitionKeyIn(key);
		if (tenantId != null)
			query.tenantIdIn(tenantId);
		return query.list().stream()
				.collect(Collectors.groupingBy(incident -> incident.getProcessDefinitionId(), Collectors.counting()));
	}

	/** The engine has no deployment time on the process definition; left out when the deployment cannot be read. */
	private String findDeploymentTime(String deploymentId, CIBUser user) {
		if (deploymentId == null)
			return null;
		try {
			org.cibseven.bpm.engine.repository.Deployment deployment = directProviderUtil.getProcessEngine(user)
					.getRepositoryService().createDeploymentQuery().deploymentId(deploymentId).singleResult();
			return deployment != null
					? directProviderUtil.convertValue(DeploymentDto.fromDeployment(deployment), Deployment.class, user).getDeploymentTime()
					: null;
		} catch (ProcessEngineException e) {
			log.debug("Deployment time of {} not available: {}", deploymentId, e.getMessage());
			return null;
		}
	}

	@Override
	public Process findProcessById(String id, Optional<Boolean> extraInfo, CIBUser user) throws SystemException {
		ProcessDefinition definition;
		try {
			definition = directProviderUtil.getProcessEngine(user).getRepositoryService().getProcessDefinition(id);
		} catch (AuthorizationException e) {
			throw e;
		} catch (ProcessEngineException e) {
			throw new SystemException("No matching definition with id " + id, e);
		}

		ProcessDefinitionDto definitionDto = ProcessDefinitionDto.fromProcessDefinition(definition);
		Process process = directProviderUtil.convertValue(definitionDto, Process.class, user);
		if (extraInfo.isPresent() && extraInfo.get()) {
			setInstanceCounts(process, user);
		}
		return process;
	}

	/**
	 * The names of the given process definitions, as id → name, in one query like the engine-rest
	 * provider does it (CIB7-2246). The task list calls it for the definitions of its tasks; without
	 * this override the interface's default would call {@link #findProcessById} once per id. The query
	 * only returns the definitions the user may read, so the others are simply missing.
	 *
	 * <p>No {@code @Override}: the interface method comes with cibseven-webclient 3.1.0
	 * (cibseven/cibseven-webclient#1474), and without the annotation this also compiles against an
	 * interfaces build that doesn't have it yet. A test checks that it does override it.
	 */
	public Map<String, String> findProcessDefinitionNames(Collection<String> ids, CIBUser user) {
		// HashMap, not Collectors.toMap: a nameless definition has a null name
		Map<String, String> names = new HashMap<>();
		// processDefinitionIdIn rejects the whole array for one null element
		String[] idArray = ids == null ? new String[0]
				: ids.stream().filter(id -> id != null && !id.isEmpty()).distinct().toArray(String[]::new);
		if (idArray.length == 0) {
			return names;
		}
		List<ProcessDefinition> definitions;
		try {
			// a bounded page: with queryMaxResultsLimit set, the engine refuses an unbounded list() for an authenticated user
			definitions = directProviderUtil.getProcessEngine(user).getRepositoryService()
					.createProcessDefinitionQuery().processDefinitionIdIn(idArray).listPage(0, idArray.length);
		} catch (AuthorizationException e) {
			throw e;
		} catch (ProcessEngineException e) {
			throw new SystemException("Could not find the names of the process definitions " + String.join(", ", idArray), e);
		}
		for (ProcessDefinition definition : definitions) {
			names.put(definition.getId(), definition.getName());
		}
		return names;
	}

	@Override
	public Collection<ProcessInstance> findProcessesInstances(String key, CIBUser user) {
		List<ProcessInstance> result = new ArrayList<>();
		List<org.cibseven.bpm.engine.runtime.ProcessInstance> instances = directProviderUtil.getProcessEngine(user).getRuntimeService().createProcessInstanceQuery()
				.processDefinitionKey(key).list();

		for (org.cibseven.bpm.engine.runtime.ProcessInstance instance : instances) {
			ProcessInstanceDto backendDto = ProcessInstanceDto.fromProcessInstance(instance);
			ProcessInstance webClientDto = directProviderUtil.convertValue(backendDto, ProcessInstance.class, user);
			result.add(webClientDto);
		}

		addWithIncidentsInfo(result, false, user);

		return result;
	}

	@Override
	public ProcessDiagram fetchDiagram(String id, CIBUser user) {
		InputStream processModelIn = null;
		try {
			processModelIn = directProviderUtil.getProcessEngine(user).getRepositoryService().getProcessModel(id);
			byte[] processModel = IoUtil.readInputStream(processModelIn, "processModelBpmn20Xml");
			return directProviderUtil.convertValue(ProcessDefinitionDiagramDto.create(id, new String(processModel, "UTF-8")),
					ProcessDiagram.class, user);
		} catch (AuthorizationException e) {
			throw e;
		} catch (NotFoundException e) {
			throw new SystemException("No matching definition with id " + id, e);
		} catch (UnsupportedEncodingException e) {
			throw new SystemException(e.getMessage(), e);
		} finally {
			IoUtil.closeSilently(processModelIn);
		}
	}

	@Override
	public StartForm fetchStartForm(String processDefinitionId, CIBUser user) {
		final StartFormData formData;
		try {
			formData = directProviderUtil.getProcessEngine(user).getFormService().getStartFormData(processDefinitionId);
		} catch (AuthorizationException e) {
			throw e;
		} catch (ProcessEngineException e) {
			throw new SystemException("Cannot get start form data for process definition " + processDefinitionId, e);
		}
		FormDto dto = FormDto.fromFormData(formData);
		if ((dto.getKey() == null || dto.getKey().isEmpty()) && dto.getCamundaFormRef() == null) {
			if (formData != null && formData.getFormFields() != null && !formData.getFormFields().isEmpty()) {
				dto.setKey("embedded:engine://engine/:engine/process-definition/" + processDefinitionId + "/rendered-form");
			}
		}
		dto.setContextPath(
				ApplicationContextPathUtil.getApplicationPathByProcessDefinitionId(directProviderUtil.getProcessEngine(user), processDefinitionId));
		return directProviderUtil.convertValue(dto, StartForm.class, user);
	}

	@Override
	public Data downloadBpmn(String id, String fileName, CIBUser user) {

		ProcessDiagram diagram = fetchDiagram(id, user);
		ByteArrayResource resource = new ByteArrayResource(diagram.getBpmn20Xml().getBytes(StandardCharsets.UTF_8));
		return new Data(fileName, "application/bpmn+xml", resource, resource.contentLength());
	}

	@Override
	public void suspendProcessInstance(String processInstanceId, Boolean suspend, CIBUser user) {
		ProcessInstanceSuspensionStateDto processInstanceSuspensionStateDto = new ProcessInstanceSuspensionStateDto();
		processInstanceSuspensionStateDto.setProcessInstanceIds(Arrays.asList(processInstanceId));
		processInstanceSuspensionStateDto.setSuspended(suspend);
		processInstanceSuspensionStateDto.updateSuspensionState(directProviderUtil.getProcessEngine(user));
	}

	@Override
	public void deleteProcessInstance(String processInstanceId, CIBUser user) {
		directProviderUtil.getProcessEngine(user).getRuntimeService().deleteProcessInstance(processInstanceId, null, false, true);
	}

	@Override
	public void suspendProcessDefinition(String processDefinitionId, Boolean suspend, Boolean includeProcessInstances,
			String executionDate, CIBUser user) {

		ProcessDefinitionSuspensionStateDto dto = new ProcessDefinitionSuspensionStateDto();
		dto.setProcessDefinitionId(processDefinitionId);
		dto.setSuspended(suspend);
		dto.setIncludeProcessInstances(includeProcessInstances);
		if (executionDate != null)
			dto.setExecutionDate(executionDate);
		try {
			dto.updateSuspensionState(directProviderUtil.getProcessEngine(user));

		} catch (IllegalArgumentException e) {
			String message = String.format("Could not update the suspension state of Process Definitions due to: %s",
					e.getMessage());
			throw new SystemException(message, e);
		}
	}

	@Override
	public ProcessStart startProcess(String processDefinitionKey, String tenantId, Map<String, Object> data, CIBUser user)
			throws SystemException, UnsupportedTypeException, ExpressionEvaluationException {
		ProcessDefinitionQuery processDefinitionQuery = directProviderUtil.getProcessEngine(user).getRepositoryService().createProcessDefinitionQuery()
				.processDefinitionKey(processDefinitionKey);
		if (tenantId != null)
			processDefinitionQuery.tenantIdIn(tenantId);
		else
			processDefinitionQuery.withoutTenantId();
		ProcessDefinition processDefinition = processDefinitionQuery.latestVersion().singleResult();

		if (processDefinition == null) {
			String errorMessage = tenantId != null
					? String.format("No matching process definition with key: %s and tenant-id: %s", processDefinitionKey, tenantId)
					: String.format("No matching process definition with key: %s and no tenant-id", processDefinitionKey);

			throw new SystemException(errorMessage);

		} else {
			// start the process
			ProcessInstanceWithVariables processInstanceWithVariables = null;
			// the simple case contains the _locale variable, only
			StartProcessInstanceDto startProcessInstanceDto = directProviderUtil.getObjectMapper(user).convertValue(data, StartProcessInstanceDto.class);
			try {
				processInstanceWithVariables = startProcessInstanceAtActivities(startProcessInstanceDto,
						processDefinition.getId(), user);
			} catch (AuthorizationException e) {
				throw e;

			} catch (ProcessEngineException e) {
				String errorMessage = String.format("Cannot instantiate process definition %s: %s", processDefinition.getId(),
						e.getMessage());
				throw new ExpressionEvaluationException(new UnsupportedTypeException(new RuntimeException(errorMessage, e)));
			}

			ProcessInstanceDto result;
			if (startProcessInstanceDto.isWithVariablesInReturn()) {
				result = ProcessInstanceWithVariablesDto.fromProcessInstance(processInstanceWithVariables);
			} else {
				result = ProcessInstanceDto.fromProcessInstance(processInstanceWithVariables);
			}

			ProcessStart processStart = directProviderUtil.convertValue(result, ProcessStart.class, user);
			return processStart;
		}

	}

	@Override
	public ProcessStart submitForm(String processDefinitionKey, String tenantId, Map<String, Object> data, CIBUser user)
			throws SystemException, UnsupportedTypeException, ExpressionEvaluationException {
		ProcessDefinitionQuery query = directProviderUtil.getProcessEngine(user).getRepositoryService().createProcessDefinitionQuery()
				.processDefinitionKey(processDefinitionKey);
		if (tenantId != null)
			query.tenantIdIn(tenantId);
		else
			query.withoutTenantId();
		ProcessDefinition processDefinition = query.latestVersion().singleResult();

		if (processDefinition == null) {
			String errorMessage = String.format("No matching process definition with key: %s and tenant-id: %s",
					processDefinitionKey, tenantId);
			throw new SystemException(errorMessage);
		} else {
			StartProcessInstanceDto parameters = directProviderUtil.getObjectMapper(user).convertValue(data, StartProcessInstanceDto.class);
			org.cibseven.bpm.engine.runtime.ProcessInstance instance = null;
			try {
				Map<String, Object> variables = VariableValueDto.toMap(parameters.getVariables(), directProviderUtil.getProcessEngine(user), directProviderUtil.getObjectMapper(user));
				String businessKey = parameters.getBusinessKey();
				if (businessKey != null) {
					instance = directProviderUtil.getProcessEngine(user).getFormService().submitStartForm(processDefinition.getId(), businessKey, variables);
				} else {
					instance = directProviderUtil.getProcessEngine(user).getFormService().submitStartForm(processDefinition.getId(), variables);
				}

			} catch (AuthorizationException e) {
				throw e;

			} catch (ProcessEngineException e) {
				String errorMessage = String.format("Cannot instantiate process definition %s: %s", processDefinition.getId(),
						e.getMessage());
				throw new ExpressionEvaluationException(new UnsupportedTypeException(new SystemException(errorMessage, e)));
			}

			ProcessInstanceDto result = ProcessInstanceDto.fromProcessInstance(instance);

			return directProviderUtil.getObjectMapper(user).convertValue(result, ProcessStart.class);

		}
	}

	@Override
	public Collection<ProcessStatistics> findProcessStatistics(String processId, CIBUser user)
			throws SystemException, UnsupportedTypeException, ExpressionEvaluationException {
		ActivityStatisticsQuery query = directProviderUtil.getProcessEngine(user).getManagementService().createActivityStatisticsQuery(processId)
				.includeFailedJobs()
				.includeIncidents();
		List<ActivityStatistics> queryResults = query.unlimitedList();

		Collection<ProcessStatistics> processStatistics = new ArrayList<>();
		for (ActivityStatistics queryResult : queryResults) {
			StatisticsResultDto dto = ActivityStatisticsResultDto.fromActivityStatistics(queryResult);
			processStatistics.add(directProviderUtil.getObjectMapper(user).convertValue(dto, ProcessStatistics.class));
		}
		return processStatistics;
	}

	@Override
	public Collection<HistoryProcessInstance> findProcessesInstancesHistory(Map<String, Object> filters,
			Optional<Integer> firstResult, Optional<Integer> maxResults, CIBUser user) {
		Boolean fetchIncidents = (Boolean) filters.get(FETCH_INCIDENTS);
		if (fetchIncidents != null) {
			filters.remove(FETCH_INCIDENTS);
		}
		HistoricProcessInstanceQueryDto historicProcessInstanceQueryDto = directProviderUtil.getObjectMapper(user).convertValue(filters,
				HistoricProcessInstanceQueryDto.class);

		historicProcessInstanceQueryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));
		HistoricProcessInstanceQuery query = historicProcessInstanceQueryDto.toQuery(directProviderUtil.getProcessEngine(user));

		List<HistoryProcessInstance> historicProcessInstanceResults = directProviderUtil.listAndConvert(query, 
				firstResult.orElse(null), maxResults.orElse(null), 
				HistoricProcessInstanceDto::fromHistoricProcessInstance, HistoryProcessInstance.class, user);

		// Check if caller wants incident handling
		if (fetchIncidents != null && fetchIncidents) {
			String processDefinitionId = (String) filters.get("processDefinitionId");
			if (processDefinitionId == null) {
				// No processDefinitionId - fetch incidents per instance (e.g. called from findProcessesInstancesRuntime)
				if (historicProcessInstanceResults != null) {
					historicProcessInstanceResults.forEach(p -> {
						p.setIncidents(sevenDirectProvider.findIncidentByInstanceId(p.getId(), user));
					});
				}
			} else {
				@SuppressWarnings("unchecked")
				List<String> activityIdIn = (List<String>) filters.get("activeActivityIdIn");

				// Handle case where no processes found with activity filter - fallback
				// to incident-based search
				if ((historicProcessInstanceResults == null || historicProcessInstanceResults.isEmpty()) && activityIdIn != null
						&& !activityIdIn.isEmpty()) {
					String activityId = activityIdIn.get(0);
					Collection<Incident> incidents = sevenDirectProvider.fetchIncidentsByInstanceAndActivityId(processDefinitionId, activityId, user);

					if (incidents != null && !incidents.isEmpty()) {
						Map<String, List<Incident>> incidentsByProcessInstance = incidents.stream()
								.collect(Collectors.groupingBy(Incident::getProcessInstanceId));

						Set<String> processInstanceIds = incidentsByProcessInstance.keySet();

						// Create new query for process instances with incidents
						Map<String, Object> dataIdIn = new HashMap<>(filters);
						dataIdIn.put("processInstanceIdIn", processInstanceIds);
						dataIdIn.remove("activeActivityIdIn"); // Remove activity filter for
																										// fallback search

						historicProcessInstanceResults = (List<HistoryProcessInstance>) findProcessesInstancesHistory(dataIdIn,
								Optional.ofNullable(null), Optional.ofNullable(null), user);

						// Associate incidents with process instances
						historicProcessInstanceResults.forEach(
								p -> p.setIncidents(incidentsByProcessInstance.getOrDefault(p.getId(), Collections.emptyList())));
					}
				} else if (historicProcessInstanceResults != null) {
					// For regular queries, fetch incidents for all returned processes
					historicProcessInstanceResults.forEach(p -> {
						p.setIncidents(sevenDirectProvider.findIncidentByInstanceId(p.getId(), user));
					});
				}
			}
		}
		return historicProcessInstanceResults;

	}

	@Override
	public Collection<HistoryProcessInstance> findProcessesInstancesHistory(String key, Optional<Boolean> active,
			Integer firstResult, Integer maxResults, CIBUser user) {
		HistoricProcessInstanceQueryDto historicProcessInstanceQueryDto = new HistoricProcessInstanceQueryDto();
		// historicProcessInstanceQueryDto.setProcessDefinitionId(id);
		historicProcessInstanceQueryDto.setProcessDefinitionKey(key);
		if (active.isPresent())
			historicProcessInstanceQueryDto.setActive(active.get());
		return queryHistoryProcessInstances(historicProcessInstanceQueryDto, firstResult, maxResults, user);
	}

	@Override
	public Collection<HistoryProcessInstance> findProcessesInstancesHistoryById(String id, Optional<String> activityId,
			Optional<Boolean> active, Integer firstResult, Integer maxResults, String text, CIBUser user) {
		HistoricProcessInstanceQueryDto historicProcessInstanceQueryDto = new HistoricProcessInstanceQueryDto();
		historicProcessInstanceQueryDto.setProcessDefinitionId(id);
		if (activityId.isPresent())
			historicProcessInstanceQueryDto.setActivityIdIn(Arrays.asList(activityId.get()));
		if (active.isPresent())
			historicProcessInstanceQueryDto.setActive(active.get());
		if (text != null && !text.isEmpty()) {
			List<HistoricProcessInstanceQueryDto> orQueries = new ArrayList<>();
			HistoricProcessInstanceQueryDto orQuery = new HistoricProcessInstanceQueryDto();
			orQuery.setProcessInstanceBusinessKeyLike("*" + text + "*");
			orQuery.setProcessInstanceId(text);
			orQueries.add(orQuery);
			historicProcessInstanceQueryDto.setOrQueries(orQueries);
		}

		return queryHistoryProcessInstances(historicProcessInstanceQueryDto, firstResult, maxResults, user);
	}

	@Override
	public Long countProcessesInstancesHistory(Map<String, Object> filters, CIBUser user) {
		HistoricProcessInstanceQueryDto historicProcessInstanceQueryDto = directProviderUtil.getObjectMapper(user).convertValue(filters,
				HistoricProcessInstanceQueryDto.class);
		historicProcessInstanceQueryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));
		HistoricProcessInstanceQuery query = historicProcessInstanceQueryDto.toQuery(directProviderUtil.getProcessEngine(user));

		long count = query.count();
		return count;
	}

	@Override
	public ProcessInstance findProcessInstance(String processInstanceId, CIBUser user) {
		org.cibseven.bpm.engine.runtime.ProcessInstance instance = directProviderUtil.getProcessEngine(user).getRuntimeService().createProcessInstanceQuery()
				.processInstanceId(processInstanceId).singleResult();
		if (instance == null) {
			throw new NoObjectFoundException(new SystemException("Process instance with id " + processInstanceId + " does not exist"));
		}

		ProcessInstanceDto result = ProcessInstanceDto.fromProcessInstance(instance);
		ProcessInstance webClientDto = directProviderUtil.convertValue(result, ProcessInstance.class, user);

		addWithIncidentsInfo(List.of(webClientDto), false, user);

		return webClientDto;
	}

	@Override
	public Variable fetchProcessInstanceVariable(String processInstanceId, String variableName, boolean deserializeValue,
			CIBUser user) throws SystemException {
		Variable variableDeserialized = getProcessInstanceVariable(processInstanceId, variableName, true, user);
		Variable variableSerialized = getProcessInstanceVariable(processInstanceId, variableName, false, user);
		if (deserializeValue) {
			variableDeserialized.setValueSerialized(variableSerialized.getValue());
			variableDeserialized.setValueDeserialized(variableDeserialized.getValue());
			return variableDeserialized;
		} else {
			variableSerialized.setValueSerialized(variableSerialized.getValue());
			variableSerialized.setValueDeserialized(variableDeserialized.getValue());
			return variableSerialized;
		}

	}

	/**
	 * Reads the variable as engine-rest's GET /process-instance/{id}/variables/{name} does. The typed
	 * getter sees only the instance's own scope, so a variable of the same name local to a child
	 * execution neither collides with it nor stands in for it, and a denied read fails instead of
	 * coming back as an empty, authorization-filtered result. Only a really absent variable becomes
	 * NoObjectFoundException, which callers like fetchStatusDataset / fetchChatComments treat as "no value".
	 */
	private Variable getProcessInstanceVariable(String processInstanceId, String variableName, boolean deserializeValue,
			CIBUser user) {
		TypedValue value;
		try {
			value = directProviderUtil.getProcessEngine(user).getRuntimeService().getVariableTyped(processInstanceId, variableName, deserializeValue);
		} catch (AuthorizationException e) {
			// AuthorizingProviderProxy turns it into the 403 the default provider answers as well
			throw e;
		} catch (ProcessEngineException e) {
			throw new SystemException(String.format("Cannot get processInstance variable %s: %s", variableName, e.getMessage()), e);
		}
		if (value == null)
			throw new NoObjectFoundException(new SystemException("Variable " + variableName + " not found in process instance " + processInstanceId));
		return directProviderUtil.convertValue(VariableValueDto.fromTypedValue(value), Variable.class, user);
	}

	@Override
	public HistoryProcessInstance findHistoryProcessInstanceHistory(String processInstanceId, CIBUser user) {
		HistoricProcessInstance instance = directProviderUtil.getProcessEngine(user).getHistoryService().createHistoricProcessInstanceQuery()
				.processInstanceId(processInstanceId).singleResult();
		if (instance == null) {
			throw new NoObjectFoundException(new SystemException("Historic process instance with id " + processInstanceId + " does not exist"));
		}

		HistoryProcessInstance historyProcessInstance = directProviderUtil.convertValue(
				HistoricProcessInstanceDto.fromHistoricProcessInstance(instance), HistoryProcessInstance.class, user);
		;
		return historyProcessInstance;
	}

	@Override
	public Collection<Process> findCalledProcessDefinitions(String processDefinitionId, CIBUser user) {
		try {
			List<Process> calledProcessDefinitionDtos = directProviderUtil.getProcessEngine(user).getRepositoryService()
					.getStaticCalledProcessDefinitions(processDefinitionId).stream().map(CalledProcessDefinitionDto::from)
					.map(DirectProcessProvider::convertToProcess).collect(Collectors.toList());
			return calledProcessDefinitionDtos;
		} catch (NotFoundException e) {
			throw new SystemException(e.getMessage());
		}

	}

	public static Process convertToProcess(CalledProcessDefinitionDto dto) {
		ObjectMapper objectMapper = WebclientJsonMapper.plain();
		Map<String, Object> filterDtoMap = objectMapper.convertValue(dto, new TypeReference<Map<String, Object>>() {
		});
		return objectMapper.convertValue(filterDtoMap, Process.class);
	}

	@Override
	public ResponseEntity<byte[]> getDeployedStartForm(String processDefinitionId, CIBUser user) {
		try {
			InputStream deployedStartForm = directProviderUtil.getProcessEngine(user).getFormService().getDeployedStartForm(processDefinitionId);
			byte[] bytes = IOUtils.toByteArray(deployedStartForm);
			return ResponseEntity.ok(bytes);
		} catch (NotFoundException e) {
			throw new SystemException(e.getMessage());
		} catch (NullValueException e) {
			throw new SystemException(e.getMessage());
		} catch (AuthorizationException e) {
			throw e;
		} catch (IOException e) {
			throw new SystemException(e.getMessage());
		}
	}

	@Override
	public void updateHistoryTimeToLive(String id, Map<String, Object> data, CIBUser user) {
		HistoryTimeToLiveDto historyTimeToLiveDto = directProviderUtil.getObjectMapper(user).convertValue(data, HistoryTimeToLiveDto.class);
		directProviderUtil.getProcessEngine(user).getRepositoryService().updateProcessDefinitionHistoryTimeToLive(id, historyTimeToLiveDto.getHistoryTimeToLive());
	}

	@Override
	public void deleteProcessInstanceFromHistory(String id, CIBUser user) {
		try {
			directProviderUtil.getProcessEngine(user).getHistoryService().deleteHistoricProcessInstance(id);
		} catch (AuthorizationException e) {
			throw e;
		} catch (ProcessEngineException e) {
			throw new NoObjectFoundException(new SystemException("Historic process instance with id " + id + " does not exist", e));
		}
	}

	@Override
	public void deleteProcessDefinition(String id, Optional<Boolean> cascade, CIBUser user) {
		boolean cascadeVal = cascade.orElse(true);
		try {
			directProviderUtil.getProcessEngine(user).getRepositoryService().deleteProcessDefinition(id, cascadeVal);
		} catch (NotFoundException nfe) {
			throw new SystemException(nfe.getMessage(), nfe);
		}
	}

	@Override
	public Collection<ProcessInstance> findCurrentProcessesInstances(Map<String, Object> data, Optional<Integer> firstResult, Optional<Integer> maxResults, CIBUser user)
			throws SystemException {
		ProcessInstanceQueryDto queryDto = directProviderUtil.parseQueryDto(data, ProcessInstanceQueryDto.class, user);
		queryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));
		ProcessInstanceQuery query = queryDto.toQuery(directProviderUtil.getProcessEngine(user));

		List<ProcessInstance> instanceResults = directProviderUtil.listAndConvert(query,
				firstResult.orElse(null), maxResults.orElse(null),
				ProcessInstanceDto::fromProcessInstance, ProcessInstance.class, user);

		boolean alreadyAllWithIncident = Boolean.TRUE.equals(data.get("withIncident"));
		addWithIncidentsInfo(instanceResults, alreadyAllWithIncident, user);

		return instanceResults;
	}

	private void addWithIncidentsInfo(Collection<ProcessInstance> result, boolean alreadyAllWithIncident, CIBUser user) {
		if (result.isEmpty()) {
			return;
		}

		if (alreadyAllWithIncident) {
			result.forEach(i -> i.setWithIncident(Boolean.TRUE));
			return;
		}

		result.forEach(i -> i.setWithIncident(Boolean.FALSE));

		Set<String> processInstanceIds = result.stream().map(ProcessInstance::getId).collect(Collectors.toSet());
		List<org.cibseven.bpm.engine.runtime.ProcessInstance> instancesWithIncident = directProviderUtil.getProcessEngine(user).getRuntimeService()
				.createProcessInstanceQuery()
				.processInstanceIds(processInstanceIds)
				.withIncident()
				.list();

		Set<String> idsWithIncident = instancesWithIncident.stream()
				.map(org.cibseven.bpm.engine.runtime.ProcessInstance::getId).collect(Collectors.toSet());
		result.forEach(i -> {
			if (idsWithIncident.contains(i.getId())) {
				i.setWithIncident(Boolean.TRUE);
			}
		});
	}

	@Override
	public Collection<HistoryStatistics> fetchHistoricActivityStatistics(String id, Map<String, Object> params, CIBUser user) {
		MultivaluedMap<String, String> queryParams = new MultivaluedHashMap<>();
		for (String key : params.keySet()) {
			queryParams.put(key, Arrays.asList((String) params.get(key)));
		}

		HistoricActivityStatisticsQueryDto historicActivityStatisticsQueryDto = new HistoricActivityStatisticsQueryDto(
				directProviderUtil.getObjectMapper(user), id, queryParams);
		HistoricActivityStatisticsQuery query = historicActivityStatisticsQueryDto.toQuery(directProviderUtil.getProcessEngine(user));
		List<HistoryStatistics> result = new ArrayList<>();
		List<HistoricActivityStatistics> statistics = query.unlimitedList();
		for (HistoricActivityStatistics currentStatistics : statistics) {
			result.add(directProviderUtil.convertValue(HistoricActivityStatisticsDto.fromHistoricActivityStatistics(currentStatistics), HistoryStatistics.class, user));
		}
		return result;
	}

	@Override
	public Collection<HistoryStatistics> findHistoricActivityStatistics(String id, Map<String, Object> filters, CIBUser user)
			throws SystemException {
		if (id == null || id.isEmpty()) {
        	throw new SystemException("processDefinitionId is required");
		}
		HistoricActivityStatisticsPostQueryDto queryDto = directProviderUtil.getObjectMapper(user)
				.convertValue(filters, HistoricActivityStatisticsPostQueryDto.class);
		queryDto.setProcessDefinitionId(id);
		queryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));

		HistoricActivityStatisticsPostQuery query = queryDto.toQuery(directProviderUtil.getProcessEngine(user));
		List<HistoricActivityStatistics> matchingStatistics = query.list();
		List<HistoryStatistics> result = new ArrayList<>();
		for (HistoricActivityStatistics statistic : matchingStatistics) {
			HistoricActivityStatisticsDto activityResult = HistoricActivityStatisticsDto.fromHistoricActivityStatistics(statistic);
			result.add(directProviderUtil.convertValue(activityResult, HistoryStatistics.class, user));
		}
		return result;
	}

	private ProcessInstanceWithVariables startProcessInstanceAtActivities(StartProcessInstanceDto dto,
			String processDefinitionKey, CIBUser user) {
		ObjectMapper objectMapper = directProviderUtil.getObjectMapper(user);
		Map<String, Object> processInstanceVariables = VariableValueDto.toMap(dto.getVariables(), directProviderUtil.getProcessEngine(user),
				objectMapper);
		String businessKey = dto.getBusinessKey();
		String caseInstanceId = dto.getCaseInstanceId();

		ProcessInstantiationBuilder instantiationBuilder = directProviderUtil.getProcessEngine(user).getRuntimeService().createProcessInstanceById(processDefinitionKey)
				.businessKey(businessKey).caseInstanceId(caseInstanceId).setVariables(processInstanceVariables);

		if (dto.getStartInstructions() != null && !dto.getStartInstructions().isEmpty()) {
			for (ProcessInstanceModificationInstructionDto instruction : dto.getStartInstructions()) {
				instruction.applyTo(instantiationBuilder, directProviderUtil.getProcessEngine(user), objectMapper);
			}
		}
		return instantiationBuilder.executeWithVariablesInReturn(dto.isSkipCustomListeners(), dto.isSkipIoMappings());
	}

	private Collection<HistoryProcessInstance> queryHistoryProcessInstances(
			HistoricProcessInstanceQueryDto historicProcessInstanceQueryDto, Integer firstResult, Integer maxResults, CIBUser user) {
		historicProcessInstanceQueryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));

		HistoricProcessInstanceQuery query = historicProcessInstanceQueryDto.toQuery(directProviderUtil.getProcessEngine(user));
		return directProviderUtil.listAndConvert(query, firstResult, maxResults, 
				HistoricProcessInstanceDto::fromHistoricProcessInstance, HistoryProcessInstance.class, user);
	}

	@Override
	public ProcessStart submitForm(String processDefinitionId, String formResult, CIBUser user)
			throws SystemException, UnsupportedTypeException, ExpressionEvaluationException {
		ObjectMapper objectMapper = directProviderUtil.getObjectMapper(user);
		StartProcessInstanceDto parameters;
		try {
			parameters = objectMapper.readValue(formResult, StartProcessInstanceDto.class);
		} catch (JacksonException e) {
			throw new SystemException(e.getMessage(), e);
		}
		FormService formService = directProviderUtil.getProcessEngine(user).getFormService();

		org.cibseven.bpm.engine.runtime.ProcessInstance instance = null;
		try {
			Map<String, Object> variables = VariableValueDto.toMap(parameters.getVariables(), directProviderUtil.getProcessEngine(user), objectMapper);
			String businessKey = parameters.getBusinessKey();
			if (businessKey != null) {
				instance = formService.submitStartForm(processDefinitionId, businessKey, variables);
			} else {
				instance = formService.submitStartForm(processDefinitionId, variables);
			}
		} catch (AuthorizationException e) {
			throw e;
		} catch (ProcessEngineException|RestException e) {
			String errorMessage = String.format("Cannot instantiate process definition %s: %s", processDefinitionId, e.getMessage());
			throw new SystemException(errorMessage, e);
		}

    ProcessInstanceDto result = ProcessInstanceDto.fromProcessInstance(instance);
    return  directProviderUtil.convertValue(result, ProcessStart.class, user);
	}

	@Override
	public ResponseEntity<String> getRenderedForm(String processDefinitionId, Map<String, Object> params, CIBUser user) {
    FormService formService = directProviderUtil.getProcessEngine(user).getFormService();

		Object startForm = formService.getRenderedStartForm(processDefinitionId);
		if (startForm != null) {
			// the engine renders the form in memory, so no byte round trip is needed; re-encoding it
			// through the JVM default charset garbled non-ASCII text (CIB7-2204)
			return ResponseEntity.ok(startForm.toString());
	}

		throw new SystemException("No matching rendered start form for process definition with the id " + processDefinitionId + " found.");
	}

	@Override
	public Collection<HistoryProcessInstance> findProcessesInstancesRuntime(Map<String, Object> data, 
			Optional<Integer> firstResult, Optional<Integer> maxResults, CIBUser user) {
		// the two-call approach (runtime → history) is fundamentally the right design
		// since "/process-instance" has runtime-specific filters not available in the history API.

		ProcessInstanceQueryDto queryDto = directProviderUtil.parseQueryDto(data, ProcessInstanceQueryDto.class, user);
		queryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));
		ProcessInstanceQuery query = queryDto.toQuery(directProviderUtil.getProcessEngine(user));

		List<ProcessInstance> instanceResults = directProviderUtil.listAndConvert(query, 
				firstResult.orElse(null), maxResults.orElse(null), 
				ProcessInstanceDto::fromProcessInstance, ProcessInstance.class, user);

		if (instanceResults.isEmpty()) {
			return Collections.emptyList();
		}

		// Note: Between the two calls, a runtime instance could complete.
		// The history call will still find it (history is permanent),
		// but state in the result may be COMPLETED instead of ACTIVE.
		// This is usually acceptable but worth being aware of.

		// fetch history for those ids to get full info
		Map<String, Object> dataHistory = new HashMap<>();
		List<String> processInstanceIds = instanceResults.stream().map(ProcessInstance::getId).collect(Collectors.toList());
		dataHistory.put("processInstanceIds", processInstanceIds);
		dataHistory.put(FETCH_INCIDENTS, Boolean.TRUE);

		Integer firstResult0 = 0;
		Collection<HistoryProcessInstance> historicInstances = findProcessesInstancesHistory(dataHistory, Optional.of(firstResult0), maxResults, user);
		// sort [historicInstances] like they are inside [processInstanceIds]
		historicInstances = historicInstances.stream()
				.sorted(Comparator.comparingInt(h -> processInstanceIds.indexOf(h.getId())))
				.collect(Collectors.toList());

		return historicInstances;
	}

	@Override
	public Long countProcessesInstancesRuntime(Map<String, Object> filters, CIBUser user) {
		ProcessInstanceQueryDto queryDto = directProviderUtil.getObjectMapper(user).convertValue(filters, ProcessInstanceQueryDto.class);
		queryDto.setObjectMapper(directProviderUtil.getObjectMapper(user));
		ProcessInstanceQuery query = queryDto.toQuery(directProviderUtil.getProcessEngine(user));
    return query.count();
	}

}
