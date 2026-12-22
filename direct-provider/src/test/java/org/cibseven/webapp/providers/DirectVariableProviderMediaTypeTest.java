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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

/**
 * The MIME type of a file variable is the content type of its download. Spring Framework 7.1 (Spring Boot 4.2) rejects a whole type for one duplicate or valueless parameter,
 * which 7.0 (Spring Boot 4.1) accepted. The result must be the same on both, so these tests run unchanged on 4.1
 * and in the Spring Boot 4.2 CI stage.
 */
class DirectVariableProviderMediaTypeTest {

	@ParameterizedTest
	@ValueSource(strings = { "text/plain;charset=UTF-8", "application/pdf; name=\"a.pdf\"", "image/png" })
	void validTypeIsKeptAsItIs(String mimeType) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.parseMediaType(mimeType));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
		"application/pdf; name                    | application/pdf",          // parameter without a value
		"text/plain; charset=UTF-8; charset=UTF-8 | text/plain;charset=UTF-8", // duplicate parameter
		"text/html; charset=UTF-8; foo            | text/html;charset=UTF-8"   // valid parameter kept, the bad one dropped
	})
	void rejectedParametersAreDroppedAndTheRestIsKept(String mimeType, String expected) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.parseMediaType(expected));
	}

	@ParameterizedTest
	@ValueSource(strings = { "not a mime type", "image/*", "*/*" }) // unparseable, or a wildcard that HttpHeaders.setContentType rejects
	void unusableTypeFallsBackToOctetStream(String mimeType) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingTypeFallsBackToOctetStream(String mimeType) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}
}
