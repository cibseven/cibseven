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
package org.cibseven.connect.ai.agent.impl;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpClientBuilderLoader;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;

/**
 * The HTTP client builder of the OpenAI Responses API model, with the request's custom headers.
 *
 * <p>LangChain4j's builder of that model takes no custom headers (only its Chat Completions
 * builder does), so a filled {@code reasoningSummary}, which selects the Responses API, would drop
 * the headers a gateway needs: accounting tags, its own authorization. This builder wraps the one
 * LangChain4j would load by itself and adds the headers to every request it sends, after the
 * model's own, so a header of the same name replaces the model's, as on Chat Completions. The
 * timeouts set on it are those of the builder it wraps: that model's builder has no timeout either
 * ({@link AgentConnectorImpl#responsesApiHttpClient}).
 */
final class HeaderAddingHttpClientBuilder implements HttpClientBuilder {

  private final HttpClientBuilder delegate;
  private final Map<String, String> headers;

  HeaderAddingHttpClientBuilder(Map<String, String> headers) {
    this(HttpClientBuilderLoader.loadHttpClientBuilder(), headers);
  }

  HeaderAddingHttpClientBuilder(HttpClientBuilder delegate, Map<String, String> headers) {
    this.delegate = delegate;
    this.headers = headers == null ? Map.of() : Map.copyOf(headers);
  }

  @Override
  public Duration connectTimeout() {
    return delegate.connectTimeout();
  }

  @Override
  public HttpClientBuilder connectTimeout(Duration timeout) {
    delegate.connectTimeout(timeout);
    return this;
  }

  @Override
  public Duration readTimeout() {
    return delegate.readTimeout();
  }

  @Override
  public HttpClientBuilder readTimeout(Duration timeout) {
    delegate.readTimeout(timeout);
    return this;
  }

  @Override
  public HttpClient build() {
    HttpClient client = delegate.build();
    if (headers.isEmpty()) {
      return client;
    }
    return new HttpClient() {
      @Override
      public SuccessfulHttpResponse execute(HttpRequest request) {
        return client.execute(withHeaders(request));
      }

      @Override
      public void execute(HttpRequest request, ServerSentEventParser parser,
          ServerSentEventListener listener) {
        client.execute(withHeaders(request), parser, listener);
      }
    };
  }

  /** A copy of the request with the headers added; the request's own map cannot be changed. */
  private HttpRequest withHeaders(HttpRequest request) {
    HttpRequest.Builder copy = HttpRequest.builder()
        .method(request.method())
        .url(request.url())
        .headers(new LinkedHashMap<>(request.headers()))
        .addHeaders(headers)
        .body(request.body());
    if (request.formDataFields() != null && !request.formDataFields().isEmpty()) {
      copy.formDataFields(new LinkedHashMap<>(request.formDataFields()));
    }
    if (request.formDataFiles() != null && !request.formDataFiles().isEmpty()) {
      copy.formDataFiles(new LinkedHashMap<>(request.formDataFiles()));
    }
    return copy.build();
  }
}
