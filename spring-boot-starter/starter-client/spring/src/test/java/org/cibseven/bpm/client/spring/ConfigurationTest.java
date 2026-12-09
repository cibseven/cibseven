/*
 * Copyright Camunda Services GmbH and/or licensed to Camunda Services GmbH
 * under one or more contributor license agreements. See the NOTICE file
 * distributed with this work for additional information regarding copyright
 * ownership. Camunda licenses this file to you under the Apache License,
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
package org.cibseven.bpm.client.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionManager;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import org.cibseven.bpm.client.spring.configuration.FullConfiguration;
import org.cibseven.bpm.client.task.ExternalTaskHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(classes = {FullConfiguration.class})
@DirtiesContext // context cannot be reused since the mocks need to be reinitialized completely
public class ConfigurationTest extends MockedTest {

  @Autowired
  @Qualifier("handler")
  protected ExternalTaskHandler handler;

  @BeforeEach
  public void init() {
    when(clientBuilder.orderByCreateTime()).thenReturn(clientBuilder);
    when(clientBuilder.asc()).thenReturn(clientBuilder);
  }

  @Test
  public void shouldVerifyClientConfiguration() {
    verify(clientBuilder).baseUrl("url");
    verify(clientBuilder).maxTasks(1111);
    verify(clientBuilder).workerId("worker-id");
    verify(clientBuilder).usePriority(false);
    verify(clientBuilder).asyncResponseTimeout(5555);
    verify(clientBuilder).disableAutoFetching();
    verify(clientBuilder).disableBackoffStrategy();
    verify(clientBuilder).lockDuration(4444);
    verify(clientBuilder).customizeHttpClient(any()); // the timeout attributes
    verify(clientBuilder).dateFormat("date-format");
    verify(clientBuilder).defaultSerializationFormat("default-serialization-format");
    verify(clientBuilder).orderByCreateTime();
    verify(clientBuilder).asc();
    verify(clientBuilder).build();

    verifyNoMoreInteractions(clientBuilder);
  }

  @Test
  @SuppressWarnings("unchecked")
  public void shouldApplyHttpClientTimeoutsFromAnnotation() {
    // given: the customizer the annotation's timeout attributes were turned into
    ArgumentCaptor<Consumer<HttpClientBuilder>> customizer = ArgumentCaptor.forClass(Consumer.class);
    verify(clientBuilder).customizeHttpClient(customizer.capture());
    HttpClientBuilder httpClientBuilder = mock(HttpClientBuilder.class);

    // when
    customizer.getValue().accept(httpClientBuilder);

    // then: responseTimeout and connectionRequestTimeout go into the default request configuration
    ArgumentCaptor<RequestConfig> requestConfig = ArgumentCaptor.forClass(RequestConfig.class);
    verify(httpClientBuilder).setDefaultRequestConfig(requestConfig.capture());
    assertThat(requestConfig.getValue().getResponseTimeout()).isEqualTo(Timeout.ofMilliseconds(16666));
    assertThat(requestConfig.getValue().getConnectionRequestTimeout()).isEqualTo(Timeout.ofMilliseconds(7777));

    // and connectTimeout goes on a connection manager
    ArgumentCaptor<HttpClientConnectionManager> connectionManager =
        ArgumentCaptor.forClass(HttpClientConnectionManager.class);
    verify(httpClientBuilder).setConnectionManager(connectionManager.capture());
    // the mocked builder never takes ownership of the manager
    connectionManager.getValue().close(CloseMode.IMMEDIATE);
  }

  @Test
  public void shouldVerifySubscriptionConfiguration() {
    verify(client).subscribe("topic-name");
    verify(subscriptionBuilder).handler(handler);
    verify(subscriptionBuilder).variables("variable-one", "variable-two");
    verify(subscriptionBuilder).lockDuration(1111);
    verify(subscriptionBuilder).localVariables(true);
    verify(subscriptionBuilder).businessKey("business-key");
    verify(subscriptionBuilder).processDefinitionId("process-definition-id");
    verify(subscriptionBuilder).processDefinitionIdIn("id-one", "id-two");
    verify(subscriptionBuilder).processDefinitionKey("key");
    verify(subscriptionBuilder).processDefinitionKeyIn("key-one", "key-two");
    verify(subscriptionBuilder).processDefinitionVersionTag("version-tag");

    ArgumentCaptor<Map<String, Object>> argumentCaptor = ArgumentCaptor.forClass(Map.class);
    verify(subscriptionBuilder).processVariablesEqualsIn(argumentCaptor.capture());
    Map<String, String> variables = new HashMap<>();
    variables.put("var-name-foo", "var-val-foo");
    variables.put("var-name-bar", "var-val-bar");
    assertThat(argumentCaptor.getValue()).containsAllEntriesOf(variables);

    verify(subscriptionBuilder).withoutTenantId();
    verify(subscriptionBuilder).tenantIdIn("tenant-id-one", "tenant-id-two");
    verify(subscriptionBuilder).includeExtensionProperties(true);
    verify(subscriptionBuilder).open();
    verifyNoMoreInteractions(subscriptionBuilder);
  }

}