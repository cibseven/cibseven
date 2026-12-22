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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.SpringVersion;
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

	@Test
	void unparseableTypeFallsBackToOctetStream() {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream("not a mime type")).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	/**
	 * Spring Framework 7.0 (Spring Boot 4.1) still accepts these types, so the test only runs on 7.1 and later,
	 * for example in the Spring Boot 4.2 CI stage.
	 */
	@ParameterizedTest
	@ValueSource(strings = {
		"text/plain; charset=UTF-8; charset=UTF-8", // duplicate parameter
		"application/pdf; name"                     // parameter without a value
	})
	void typeRejectedByStrictParsingFallsBackToOctetStream(String mimeType) {
		assumeTrue(strictMimeTypeParsing(), "Spring Framework " + SpringVersion.getVersion() + " parses MIME types leniently");

		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	@ParameterizedTest
	@NullAndEmptySource
	void missingTypeFallsBackToOctetStream(String mimeType) {
		assertThat(DirectVariableProvider.mediaTypeOrOctetStream(mimeType)).isEqualTo(MediaType.APPLICATION_OCTET_STREAM);
	}

	private static boolean strictMimeTypeParsing() {
		String version = SpringVersion.getVersion();
		if (version == null) {
			return false;
		}
		String[] parts = version.split("\\.");
		int major = Integer.parseInt(parts[0]);
		int minor = Integer.parseInt(parts[1]);
		return major > 7 || (major == 7 && minor >= 1);
	}
}
