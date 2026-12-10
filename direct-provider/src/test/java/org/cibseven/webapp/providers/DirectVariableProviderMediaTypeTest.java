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

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

/**
 * The MIME type of a file variable is the content type of its download. Spring Framework 7.1
 * (Spring Boot 4.2) parses MIME types strictly, so a stored type it rejects must fall back to
 * application/octet-stream instead of failing the request.
 */
class DirectVariableProviderMediaTypeTest {

	@Test
	void validTypeIsKeptWithItsParameters() {
		MediaType type = DirectVariableProvider.mediaTypeOrOctetStream("text/plain;charset=UTF-8");

		assertThat(type.getType()).isEqualTo("text");
		assertThat(type.getSubtype()).isEqualTo("plain");
		assertThat(type.getCharset()).isEqualTo(StandardCharsets.UTF_8);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"text/plain; charset=UTF-8; charset=UTF-8", // duplicate parameter
		"application/pdf; name",                    // parameter without a value
		"not a mime type"
	})
	void unparseableTypeFallsBackToOctetStream(String mimeType) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingTypeFallsBackToOctetStream(String mimeType) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}
}
