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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.cibseven.bpm.engine.AuthorizationException;
import org.cibseven.bpm.engine.HistoryService;
import org.cibseven.bpm.engine.ProcessEngine;
import org.cibseven.bpm.engine.ProcessEngineConfiguration;
import org.cibseven.bpm.engine.ProcessEngineException;
import org.cibseven.bpm.engine.TaskService;
import org.cibseven.bpm.engine.exception.NullValueException;
import org.cibseven.bpm.engine.history.HistoricVariableInstance;
import org.cibseven.bpm.engine.history.HistoricVariableInstanceQuery;
import org.cibseven.bpm.engine.impl.RuntimeServiceImpl;
import org.cibseven.bpm.engine.impl.variable.ValueTypeResolverImpl;
import org.cibseven.bpm.engine.rest.mapper.JacksonConfigurator;
import org.cibseven.bpm.engine.variable.Variables;
import org.cibseven.bpm.engine.variable.value.TypedValue;
import org.cibseven.webapp.auth.CIBUser;
import org.cibseven.webapp.exception.NoObjectFoundException;
import org.cibseven.webapp.exception.SystemException;
import org.cibseven.webapp.rest.model.Variable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

import tools.jackson.databind.ObjectMapper;

public class DirectVariableProviderTest {

	private DirectProviderUtil directProviderUtil;
	private RuntimeServiceImpl runtimeService;
	private TaskService taskService;
	private HistoryService historyService;
	private DirectVariableProvider variableProvider;
	private CIBUser user;

	@BeforeEach
	void setUp() {
		user = new CIBUser("testUser");

		ProcessEngine processEngine = mock(ProcessEngine.class);
		// the provider casts the runtime service to RuntimeServiceImpl, so the mock has to be one
		runtimeService = mock(RuntimeServiceImpl.class);
		taskService = mock(TaskService.class);
		historyService = mock(HistoryService.class);
		when(processEngine.getRuntimeService()).thenReturn(runtimeService);
		when(processEngine.getTaskService()).thenReturn(taskService);
		when(processEngine.getHistoryService()).thenReturn(historyService);
		// building a typed value from an upload goes through the engine's value type resolver
		ProcessEngineConfiguration configuration = mock(ProcessEngineConfiguration.class);
		when(configuration.getValueTypeResolver()).thenReturn(new ValueTypeResolverImpl());
		when(processEngine.getProcessEngineConfiguration()).thenReturn(configuration);

		ObjectMapper objectMapper = JacksonConfigurator.configureObjectMapper();

		directProviderUtil = Mockito.spy(new DirectProviderUtil());
		doReturn(processEngine).when(directProviderUtil).getProcessEngine(any(CIBUser.class));
		doReturn(objectMapper).when(directProviderUtil).getObjectMapper(any(CIBUser.class));

		variableProvider = new DirectVariableProvider(directProviderUtil);
	}

	// ---------- binary variable download ----------

	@Test
	void fetchVariableDataByExecutionId_returnsRawBytesForAByteArrayVariable() {
		byte[] payload = "pdf-bytes".getBytes(StandardCharsets.UTF_8);
		when(runtimeService.getVariableLocalTyped("exec-1", "attachment", false))
			.thenReturn(Variables.byteArrayValue(payload));

		ResponseEntity<byte[]> response = variableProvider.fetchVariableDataByExecutionId("exec-1", "attachment", user);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(response.getBody()).isEqualTo(payload);
	}

	@Test
	void fetchVariableDataByExecutionId_servesAnEmptyBodyForAByteArrayVariableWithNoValue() {
		when(runtimeService.getVariableLocalTyped("exec-1", "attachment", false))
			.thenReturn(Variables.byteArrayValue(null));

		ResponseEntity<byte[]> response = variableProvider.fetchVariableDataByExecutionId("exec-1", "attachment", user);

		// null is normalised to an empty array rather than a null body
		assertThat(response.getBody()).isEmpty();
	}

	@Test
	void fetchVariableDataByExecutionId_usesTheFilesOwnMimeType() {
		byte[] payload = "hello".getBytes(StandardCharsets.UTF_8);
		when(runtimeService.getVariableLocalTyped("exec-1", "invoice", false))
			.thenReturn(Variables.fileValue("invoice.txt").file(payload).mimeType("text/plain").create());

		ResponseEntity<byte[]> response = variableProvider.fetchVariableDataByExecutionId("exec-1", "invoice", user);

		assertThat(response.getBody()).isEqualTo(payload);
		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_PLAIN);
	}

	@Test
	void fetchVariableDataByExecutionId_fallsBackToOctetStreamWhenTheFileHasNoMimeType() {
		when(runtimeService.getVariableLocalTyped("exec-1", "invoice", false))
			.thenReturn(Variables.fileValue("invoice.bin").file(new byte[] { 1, 2 }).create());

		ResponseEntity<byte[]> response = variableProvider.fetchVariableDataByExecutionId("exec-1", "invoice", user);

		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	@Test
	void fetchVariableDataByExecutionId_keepsTheTypeOfAMimeTypeWithAValuelessParameter() {
		// Spring Framework 7.1 rejects the whole type for the parameter without a value, 7.0 accepted it
		when(runtimeService.getVariableLocalTyped("exec-1", "invoice", false))
			.thenReturn(Variables.fileValue("invoice.pdf").file(new byte[] { 1, 2 }).mimeType("application/pdf; name").create());

		ResponseEntity<byte[]> response = variableProvider.fetchVariableDataByExecutionId("exec-1", "invoice", user);

		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
	}

	@Test
	void fetchVariableDataByExecutionId_fallsBackToOctetStreamWhenTheMimeTypeCannotBeParsed() {
		when(runtimeService.getVariableLocalTyped("exec-1", "invoice", false))
			.thenReturn(Variables.fileValue("invoice.bin").file(new byte[] { 1, 2 }).mimeType("not a mime type").create());

		ResponseEntity<byte[]> response = variableProvider.fetchVariableDataByExecutionId("exec-1", "invoice", user);

		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	@Test
	void fetchVariableDataByExecutionId_rejectsANonBinaryVariable() {
		when(runtimeService.getVariableLocalTyped("exec-1", "amount", false))
			.thenReturn(Variables.stringValue("42"));

		assertThatThrownBy(() -> variableProvider.fetchVariableDataByExecutionId("exec-1", "amount", user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("is not a binary value");
	}

	// ---------- process instance binary variable download ----------

	@Test
	void fetchProcessInstanceVariableData_servesAFileAsOctetStreamWhateverItsMimeType() {
		byte[] payload = "hello".getBytes(StandardCharsets.UTF_8);
		when(runtimeService.getVariableTyped(eq("instance-1"), eq("invoice"), anyBoolean()))
			.thenReturn(Variables.fileValue("invoice.txt").file(payload).mimeType("text/plain").create());

		ResponseEntity<byte[]> response = variableProvider.fetchProcessInstanceVariableData("instance-1", "invoice", user);

		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(response.getBody()).isEqualTo(payload);
		// same as the default provider, so a browser downloads the file instead of rendering it
		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
		assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-cache");
	}

	@Test
	void fetchProcessInstanceVariableData_servesAByteArrayAsOctetStream() {
		byte[] payload = "pdf-bytes".getBytes(StandardCharsets.UTF_8);
		when(runtimeService.getVariableTyped(eq("instance-1"), eq("attachment"), anyBoolean()))
			.thenReturn(Variables.byteArrayValue(payload));

		ResponseEntity<byte[]> response = variableProvider.fetchProcessInstanceVariableData("instance-1", "attachment", user);

		assertThat(response.getBody()).isEqualTo(payload);
		assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	@Test
	void fetchProcessInstanceVariableData_throwsNoObjectFoundWhenTheInstanceDoesNotHoldTheVariable() {
		when(runtimeService.getVariableTyped(eq("instance-1"), eq("doesNotExist"), anyBoolean())).thenReturn(null);

		// NoObjectFoundException is answered with 404, anything else with 500
		assertThatThrownBy(() -> variableProvider.fetchProcessInstanceVariableData("instance-1", "doesNotExist", user))
			.isInstanceOf(NoObjectFoundException.class);
	}

	@Test
	void fetchVariableByProcessInstanceId_throwsNoObjectFoundWhenTheInstanceDoesNotHoldTheVariable() {
		when(runtimeService.getVariableTyped(eq("instance-1"), eq("doesNotExist"), anyBoolean())).thenReturn(null);

		assertThatThrownBy(() -> variableProvider.fetchVariableByProcessInstanceId("instance-1", "doesNotExist", user))
			.isInstanceOf(NoObjectFoundException.class);
	}

	@Test
	void fetchProcessInstanceVariableData_throwsNoObjectFoundWhenTheInstanceDoesNotExist() {
		// what the engine throws for an unknown execution (GetExecutionVariableTypedCmd)
		when(runtimeService.getVariableTyped(eq("unknown"), eq("invoice"), anyBoolean()))
			.thenThrow(new NullValueException("execution unknown doesn't exist: execution is null"));

		// the default provider answers 404 here as well (SevenProviderBase#wrapException)
		assertThatThrownBy(() -> variableProvider.fetchProcessInstanceVariableData("unknown", "invoice", user))
			.isInstanceOf(NoObjectFoundException.class);
	}

	@Test
	void fetchVariableByProcessInstanceId_throwsNoObjectFoundWhenTheInstanceDoesNotExist() {
		when(runtimeService.getVariableTyped(eq("unknown"), eq("invoice"), anyBoolean()))
			.thenThrow(new NullValueException("execution unknown doesn't exist: execution is null"));

		assertThatThrownBy(() -> variableProvider.fetchVariableByProcessInstanceId("unknown", "invoice", user))
			.isInstanceOf(NoObjectFoundException.class);
	}

	@Test
	void fetchProcessInstanceVariableData_letsAuthorizationFailuresThrough() {
		when(runtimeService.getVariableTyped(eq("instance-1"), eq("invoice"), anyBoolean()))
			.thenThrow(new AuthorizationException("denied"));

		// must stay an AuthorizationException: AuthorizingProviderProxy turns it into the 403, not a 404 or 500
		assertThatThrownBy(() -> variableProvider.fetchProcessInstanceVariableData("instance-1", "invoice", user))
			.isInstanceOf(AuthorizationException.class);
	}

	@Test
	void fetchProcessInstanceVariableData_wrapsOtherEngineFailuresInSystemException() {
		when(runtimeService.getVariableTyped(eq("instance-1"), eq("invoice"), anyBoolean()))
			.thenThrow(new ProcessEngineException("boom"));

		assertThatThrownBy(() -> variableProvider.fetchProcessInstanceVariableData("instance-1", "invoice", user))
			.isInstanceOf(SystemException.class)
			.isNotInstanceOf(NoObjectFoundException.class);
	}

	// ---------- historic binary variable download ----------

	@Test
	void fetchHistoryVariableDataById_servesTheHistoricValue() {
		byte[] payload = "old-bytes".getBytes(StandardCharsets.UTF_8);
		HistoricVariableInstanceQuery query =
			mock(HistoricVariableInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricVariableInstanceQuery()).thenReturn(query);
		HistoricVariableInstance historicVariable = mock(HistoricVariableInstance.class);
		when(query.singleResult()).thenReturn(historicVariable);
		when(historicVariable.getTypedValue()).thenReturn(Variables.byteArrayValue(payload));

		ResponseEntity<byte[]> response = variableProvider.fetchHistoryVariableDataById("var-1", user);

		assertThat(response.getBody()).isEqualTo(payload);
		// custom object deserialization must stay off for a raw download
		verify(query).disableCustomObjectDeserialization();
	}

	@Test
	void fetchHistoryVariableDataById_throwsWhenTheVariableIsUnknown() {
		HistoricVariableInstanceQuery query =
			mock(HistoricVariableInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricVariableInstanceQuery()).thenReturn(query);
		when(query.singleResult()).thenReturn(null);

		assertThatThrownBy(() -> variableProvider.fetchHistoryVariableDataById("missing", user))
			.isInstanceOf(NoObjectFoundException.class);
	}

	@Test
	void fetchHistoryVariableDataById_reportsWhyItThrew() {
		HistoricVariableInstanceQuery query =
			mock(HistoricVariableInstanceQuery.class, withSettings().defaultAnswer(RETURNS_SELF));
		when(historyService.createHistoricVariableInstanceQuery()).thenReturn(query);
		when(query.singleResult()).thenReturn(null);

		Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
			() -> variableProvider.fetchHistoryVariableDataById("missing", user));

		assertThat(thrown).isInstanceOf(NoObjectFoundException.class);
		assertThat(thrown.getCause()).isInstanceOf(SystemException.class)
			.hasMessageContaining("HistoryVariable with Id 'missing' does not exist.");
	}

	// ---------- deletion ----------

	@Test
	void deleteVariable_removesTheTaskVariable() {
		variableProvider.deleteVariable("task-1", "amount", user);

		verify(taskService).removeVariable("task-1", "amount");
	}

	@Test
	void deleteVariable_letsAuthorizationFailuresThrough() {
		doThrow(new AuthorizationException("denied")).when(taskService).removeVariable("task-1", "amount");

		// must stay an AuthorizationException: AuthorizingProviderProxy turns it into the 403, not a 500
		assertThatThrownBy(() -> variableProvider.deleteVariable("task-1", "amount", user))
			.isInstanceOf(AuthorizationException.class);
	}

	@Test
	void deleteVariable_wrapsOtherEngineFailuresInSystemException() {
		doThrow(new ProcessEngineException("boom")).when(taskService).removeVariable("task-1", "amount");

		assertThatThrownBy(() -> variableProvider.deleteVariable("task-1", "amount", user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("Cannot delete task variable amount");
	}

	// ---------- runtime variable modification ----------
	// engine-rest serves these as /execution/{id}/localVariables, so they must stay on the execution^M
	// and never propagate to a parent scope such as the process instance (CIB7-2377)^M

	@Test
	void modifyVariableByExecutionId_appliesDeletionsToTheExecution() {
		Map<String, Object> data = new HashMap<>();
		data.put("deletions", List.of("amount", "customer"));

		variableProvider.modifyVariableByExecutionId("exec-1", data, user);

		verify(runtimeService).updateVariablesLocal(eq("exec-1"), any(), eq(List.of("amount", "customer")));
	}

	@Test
	@SuppressWarnings("unchecked")
	void modifyVariableByExecutionId_setsModificationsLocallyOnTheExecution() {
		Map<String, Object> data = new HashMap<>();
		data.put("modifications", Map.of("localText", Map.of("value", "first", "type", "String")));

		variableProvider.modifyVariableByExecutionId("exec-1", data, user);

		ArgumentCaptor<Map<String, Object>> modifications = ArgumentCaptor.forClass(Map.class);
		verify(runtimeService).updateVariablesLocal(eq("exec-1"), modifications.capture(), any());
		assertThat(modifications.getValue()).containsEntry("localText", "first");
		verify(runtimeService, never()).updateVariables(any(), any(), any());
	}

	@Test
	void modifyVariableByExecutionId_wrapsEngineFailureInSystemException() {
		Map<String, Object> data = new HashMap<>();
		data.put("deletions", List.of("amount"));
		doThrow(new ProcessEngineException("gone")).when(runtimeService).updateVariablesLocal(any(), any(), any());

		assertThatThrownBy(() -> variableProvider.modifyVariableByExecutionId("exec-1", data, user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("Cannot modify variables for modifyVariableByExecutionId exec-1");
	}

	@Test
	void modifyVariableDataByExecutionId_storesAnUploadedFileAsAFileValue() {
		MockMultipartFile upload =
			new MockMultipartFile("data", "invoice.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));

		variableProvider.modifyVariableDataByExecutionId("exec-1", "invoice", upload, "File", user);

		verify(runtimeService).setVariableLocal(eq("exec-1"), eq("invoice"), any(TypedValue.class));
		verify(runtimeService, never()).setVariable(any(), any(), any(TypedValue.class));
	}

	@Test
	void putLocalExecutionVariable_setsTheVariableLocallyOnTheExecution() {
		Map<String, Object> data = new HashMap<>();
		data.put("value", "first");
		data.put("type", "String");

		variableProvider.putLocalExecutionVariable("exec-1", "localText", data, user);

		verify(runtimeService).setVariableLocal(eq("exec-1"), eq("localText"), any(TypedValue.class));
		verify(runtimeService, never()).setVariable(any(), any(), any(TypedValue.class));
	}

	@Test
	void modifyVariableDataByExecutionId_rejectsASerializedValueThatIsNotJson() {
		MockMultipartFile upload =
			new MockMultipartFile("data", "obj.bin", "application/octet-stream", new byte[] { 1, 2 });

		assertThatThrownBy(() -> variableProvider.modifyVariableDataByExecutionId(
				"exec-1", "obj", upload, "Object", user))
			.isInstanceOf(SystemException.class)
			.hasMessageContaining("Unrecognized content type for serialized java type");
	}

	// ---------- process instance variables ----------

	@Test
	void fetchProcessInstanceVariables_returnsEmptyWhenTheInstanceHasNoVariables() {
		doReturn(List.of()).when(directProviderUtil)
			.queryVariableInstances(any(), any(), any(), anyBoolean(), any(CIBUser.class));

		assertThat(variableProvider.fetchProcessInstanceVariables("instance-1", new HashMap<>(), user)).isEmpty();
	}

	@Test
	void fetchProcessInstanceVariables_scopesTheQueryToTheGivenInstance() {
		Variable variable = new Variable();
		variable.setName("amount");
		variable.setValue(42);
		doReturn(List.of(variable)).when(directProviderUtil)
			.queryVariableInstances(any(), any(), any(), anyBoolean(), any(CIBUser.class));

		Map<String, Object> data = new HashMap<>();
		variableProvider.fetchProcessInstanceVariables("instance-1", data, user);

		// the instance id is pushed into the query filter rather than filtered afterwards
		assertThat((String[]) data.get("processInstanceIdIn")).containsExactly("instance-1");
	}

	@Test
	void fetchProcessInstanceVariables_consumesTheDeserializeValuesFlagBeforeQuerying() {
		Variable variable = new Variable();
		variable.setName("amount");
		doReturn(List.of(variable)).when(directProviderUtil)
			.queryVariableInstances(any(), any(), any(), anyBoolean(), any(CIBUser.class));

		Map<String, Object> data = new HashMap<>();
		data.put("deserializeValues", Boolean.TRUE);

		variableProvider.fetchProcessInstanceVariables("instance-1", data, user);

		// it is a webclient-side flag; leaving it in would make the engine reject the query
		assertThat(data).doesNotContainKey("deserializeValues");
	}
}
