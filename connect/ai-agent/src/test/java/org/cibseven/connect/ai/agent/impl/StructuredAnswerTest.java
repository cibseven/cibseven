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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.json.JsonRawSchema;

/** The format of the agent's answer: read from the request, sent to the model, parsed (CIB7-2170). */
public class StructuredAnswerTest {

  private static final String SCHEMA = "{\"type\": \"object\","
      + " \"properties\": {\"decision\": {\"enum\": [\"approve\", \"reject\"]},"
      + " \"items\": {\"type\": \"array\", \"items\": {\"$ref\": \"#/$defs/item\"}}},"
      + " \"required\": [\"decision\"],"
      + " \"$defs\": {\"item\": {\"type\": \"object\", \"properties\":"
      + " {\"amount\": {\"type\": \"number\", \"minimum\": 0}}, \"required\": [\"amount\"]}}}";

  private static AgentRequest request(Object schema) {
    AgentRequestImpl request = new AgentRequestImpl(new AgentConnectorImpl());
    request.setRequestParameter(AgentConnector.PARAM_NAME_RESPONSE_SCHEMA, schema);
    return request;
  }

  private static StructuredAnswer json(String schema) {
    return StructuredAnswer.of(request(schema));
  }

  // ── reading the request ────────────────────────────────────────────────────

  @Test
  public void withoutTheParameterTheAnswerIsText() {
    StructuredAnswer format = StructuredAnswer.of(request(null));

    assertThat(format.isJson()).isFalse();
    assertThat(format.instruction()).isEmpty();
    ChatRequest chat = ChatRequest.builder().messages(UserMessage.from("hi")).build();
    assertThat(format.applyTo(chat)).isSameAs(chat);
  }

  @Test
  public void aBlankSchemaMeansText() {
    assertThat(json("").isJson()).isFalse();
    assertThat(json(" \t ").isJson()).isFalse();
  }

  @Test
  public void aSchemaThatIsNoObjectIsRefused() {
    assertThatThrownBy(() -> json("true"))
        .isInstanceOf(AgentConnectorException.class).hasMessageContaining("must be a JSON object");
    assertThatThrownBy(() -> json("{\"type\": "))
        .isInstanceOf(AgentConnectorException.class).hasMessageContaining("is not valid JSON");
  }

  /** A schema may be given as a map, e.g. a camunda:map; it is written as JSON. */
  @Test
  public void aSchemaGivenAsAMapIsTaken() throws Exception {
    Map<String, Object> schema = new LinkedHashMap<String, Object>();
    schema.put("type", "object");
    schema.put("required", Collections.singletonList("decision"));
    StructuredAnswer format = StructuredAnswer.of(request(schema));

    assertThatThrownBy(() -> format.parse("{}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    assertThat(format.parse("{\"decision\": 1}")).isInstanceOf(Map.class);
  }

  /** A $ref is resolved within the schema; one elsewhere is not loaded, and fails at once. */
  @Test
  public void aRefToAnotherDocumentIsNotLoaded() {
    assertThatThrownBy(() -> json("{\"$ref\": \"https://example.org/schema.json\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema");
    assertThatThrownBy(() -> json("{\"$ref\": \"classpath://logback-test.xml\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema")
        .hasMessageContaining("not loaded");
    assertThatThrownBy(() -> json("{\"$ref\": \"file:///etc/hosts\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("not loaded");
  }

  /** Draft 2020-12 is the dialect; a schema may name it, and one that names another is refused. */
  @Test
  public void onlyDraft202012IsTaken() throws Exception {
    for (String dialect : Arrays.asList("https://json-schema.org/draft/2020-12/schema",
        "https://json-schema.org/draft/2020-12/schema#")) {
      StructuredAnswer named = json("{\"$schema\": \"" + dialect + "\","
          + " \"type\": \"object\", \"required\": [\"decision\"]}");
      assertThatThrownBy(() -> named.parse("{}")).as(dialect)
          .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    }

    assertThatThrownBy(() -> json("{\"$schema\": \"http://json-schema.org/draft-07/schema#\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("only JSON Schema draft 2020-12 is supported");
  }

  /** A schema that is JSON but no schema fails at once, not at the first answer. */
  @Test
  public void aSchemaWithAWrongKeywordValueIsRefused() {
    assertThatThrownBy(() -> json("{\"type\": 5}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema");
  }

  /**
   * A schema json-sKema loads although draft 2020-12 forbids it, such as a misspelt type, would
   * make every answer invalid: it fails the activity at once, saying what and where.
   */
  @Test
  public void aSchemaTheMetaSchemaRefusesIsRefused() throws Exception {
    assertThatThrownBy(() -> json("{\"type\": \"strnig\"}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema, it breaks the rules of draft"
            + " 2020-12")
        .hasMessageContaining("#/type");
    assertThatThrownBy(() -> json("{\"properties\": {\"a\": {\"type\": \"strnig\"}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/properties/a/type");
    assertThatThrownBy(() -> json("{\"required\": [\"a\", \"a\"]}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/required");
    // Draft 7's tuple items: the meta-schema finds it by eight ways, the message names it once.
    assertThatThrownBy(() -> json("{\"items\": [{\"type\": \"string\"}]}"))
        .isInstanceOf(AgentConnectorException.class)
        .satisfies(e -> assertThat(e.getMessage().split("#/items:", -1)).hasSize(2))
        .hasMessageNotContaining("more)");
    // A number read with all its digits, beyond what a BigDecimal holds: named so, not as no JSON.
    assertThatThrownBy(() -> json("{\"minimum\": 1e-2147483649}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("holds a number that cannot be read");
    // A count json-sKema would cut to its low 32 bits, to 0 or a negative length: refused.
    for (String count : Arrays.asList("{\"maxLength\": 1e400}", "{\"maxItems\": 2147483648}",
        "{\"properties\": {\"a\": {\"minContains\": 4294967297}}}",
        "{\"allOf\": [{\"maxItems\": 2147483648}]}", "{\"maxLength\": 100e2147483647}",
        "{\"maxLength\": 1e-400}", "{\"maxLength\": 1.5}", "{\"maxLength\": -1e-400}",
        "{\"maxLength\": 1e-2147483647}", "{\"maxItems\": 1e-500000000}")) {
      assertThatThrownBy(() -> json(count)).as(count)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageStartingWith("'responseSchema' cannot be used as a JSON Schema: m")
          .hasMessageMatching(".*(more than the validator can check|no whole number).*")
          .satisfies(e -> assertThat(e.getMessage()
              .split("cannot be used as a JSON Schema", -1)).hasSize(2));
    }
    // More than five complaints: five are named, and how many more there are.
    assertThatThrownBy(() -> json("{\"type\": \"a\", \"minimum\": \"x\", \"maximum\": \"x\","
        + " \"required\": 1, \"minLength\": -1, \"maxLength\": -1, \"minItems\": -1}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageEndingWith(" (and 3 more).")
        .satisfies(e -> assertThat(e.getMessage().substring(0, e.getMessage().indexOf(" (and "))
            .split("; ", -1)).hasSize(5));
    // What a $ref reaches is a schema, also in a keyword draft 2020-12 does not know (OpenAPI's
    // components); unreached, it is data.
    String openApi = "{\"$ref\": \"#/components/schemas/A\","
        + " \"components\": {\"schemas\": {\"A\": ";
    assertThatThrownBy(() -> json(openApi + "{\"type\": \"strnig\"}}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("breaks the rules of draft 2020-12")
        .hasMessageContaining("#/components/schemas/A/type");
    assertThatThrownBy(() -> json(openApi + "{\"maxLength\": 2147483648}}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/components/schemas/A/maxLength")
        .hasMessageContaining("more than the validator can check");
    assertThat(json(openApi + "{\"type\": \"string\", \"maxLength\": 1e7}}}}")
        .parse("\"abc\"")).isEqualTo("abc");
    // Unreached data is not checked by the meta-schema; a count is checked anywhere.
    assertThatCode(() -> json("{\"x-ui\": {\"type\": \"strnig\", \"maxLength\": 1e7}}"))
        .doesNotThrowAnyException();
    // json-sKema makes a schema of what a $ref reaches, by an $anchor even in default, or under a
    // URN base it resolves otherwise than java.net.URI: such a count is refused all the same.
    for (String hidden : new String[] {"{\"$ref\": \"#s\", \"default\": {\"$anchor\": \"s\","
        + " \"type\": \"string\", \"minLength\": 4294967296}}", "{\"$id\": \"urn:example:root\","
        + " \"$ref\": \"urn:example:rootinner#/x\", \"$defs\": {\"inner\": {\"$id\": \"inner\","
        + " \"x\": {\"type\": \"string\", \"minLength\": 4294967296}}}}"}) {
      assertThatThrownBy(() -> json(hidden))
          .as(hidden)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("minLength at #/")
          .hasMessageContaining("more than the validator can check");
    }
    // A $ref inside what a $ref reaches is followed too.
    String chain = openApi + "{\"$ref\": \"#/components/schemas/B\"}, \"B\": ";
    assertThatThrownBy(() -> json(chain + "{\"type\": \"strnig\"}}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/components/schemas/B/type");
    assertThat(json(chain + "{\"type\": \"string\", \"maxLength\": 1e7}}}}")
        .parse("\"abc\"")).isEqualTo("abc");
    // A fault the root's check and a $ref's both reach is named once: a misspelt type makes two
    // complaints (no enum value, no array), each there once.
    assertThatThrownBy(() -> json("{\"$ref\": \"#/$defs/A\","
        + " \"$defs\": {\"A\": {\"type\": \"strnig\"}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .satisfies(e -> assertThat(e.getMessage().split("#/\\$defs/A/type:", -1)).hasSize(3))
        .satisfies(e -> assertThat(e.getMessage().split("not equal to any enum", -1))
            .hasSize(2));
    // Written again, 10e2147483647 would be 1.0E+2147483648, which json-sKema cannot read: named
    // as such, in data too.
    for (String huge : new String[] {"{\"maximum\": 10e2147483647}",
        "{\"default\": -15e2147483647}"}) {
      assertThatThrownBy(() -> json(huge))
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageStartingWith("'responseSchema' holds a number that cannot be read: the one"
              + " at #/");
    }
    assertThatCode(() -> json("{\"maximum\": 1e2147483647}")).doesNotThrowAnyException();
    // A $ref inside an embedded resource starts at that resource, not at the root's.
    assertThatCode(() -> json("{\"x-other\": {\"type\": \"strnig\"}, \"$defs\": {\"inner\":"
        + " {\"$id\": \"https://example.com/inner\", \"$ref\": \"#/x-other\","
        + " \"x-other\": {\"type\": \"string\"}}}}")).doesNotThrowAnyException();
    // There, what it reaches is checked as well, also written with the resource's own URI. Such
    // tests reach a misspelt type: only a $ref followed lets the meta-schema see it (a count is
    // checked anywhere).
    String typo = "{\"type\": \"strnig\"}";
    for (String ref : new String[] {"#/x-limit", "https://example.org/inner#/x-limit"}) {
      assertThatThrownBy(() -> json("{\"$ref\": \"#/$defs/inner\", \"$defs\": {\"inner\":"
          + " {\"$id\": \"https://example.org/inner\", \"$ref\": \"" + ref + "\", \"x-limit\": "
          + typo + "}}}"))
          .as(ref)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("#/$defs/inner/x-limit/type");
    }
    // A $ref names any resource of the schema by its URI: the root an embedded one, an embedded
    // one the root (by its $id, as OpenAPI-like schemas do), and one under a keyword the
    // meta-schema does not know, whose relative $id is resolved against its parent's.
    String limit = typo;
    Map<String, String> across = new java.util.LinkedHashMap<String, String>();
    across.put("{\"$ref\": \"https://example.org/inner#/x-limit\", \"$defs\": {\"inner\":"
        + " {\"$id\": \"https://example.org/inner\", \"x-limit\": " + limit + "}}}",
        "#/$defs/inner/x-limit/type");
    across.put("{\"$id\": \"https://example.org/root\", \"$ref\": \"#/$defs/inner\","
        + " \"components\": {\"A\": " + limit + "}, \"$defs\": {\"inner\":"
        + " {\"$id\": \"https://example.org/inner\", \"$ref\": \"root#/components/A\"}}}",
        "#/components/A/type");
    across.put("{\"$ref\": \"#/components/Inner/properties/p\", \"components\": {\"Inner\":"
        + " {\"$id\": \"https://example.org/inner\", \"properties\": {\"p\":"
        + " {\"$ref\": \"https://example.org/inner#/x\"}}, \"x\": " + limit + "}}}",
        "#/components/Inner/x/type");
    across.put("{\"$id\": \"https://example.org/root/\", \"$defs\": {\"inner\": {\"$id\":"
        + " \"inner\", \"$ref\": \"https://example.org/root/inner#/x-limit\", \"x-limit\": "
        + limit + "}}}", "#/$defs/inner/x-limit/type");
    // An $id in data, which json-sKema does not register, does not hide the resource it names.
    across.put("{\"examples\": [{\"$id\": \"https://example.org/inner\"}],"
        + " \"$ref\": \"https://example.org/inner#/x-limit\", \"$defs\": {\"inner\":"
        + " {\"$id\": \"https://example.org/inner\", \"x-limit\": " + limit + "}}}",
        "#/$defs/inner/x-limit/type");
    for (Map.Entry<String, String> schema : across.entrySet()) {
      assertThatThrownBy(() -> json(schema.getKey()))
          .as(schema.getKey())
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining(schema.getValue());
    }
    // A step of a JSON pointer is decoded as json-sKema does: A%20B and A+B are "A B", a%2Fb
    // is "a/b".
    for (String written : new String[] {"A%20B", "A+B", "a%2Fb"}) {
      String name = written.startsWith("A") ? "A B" : "a/b";
      assertThatThrownBy(() -> json("{\"$ref\": \"#/components/" + written + "\","
          + " \"components\": {\"" + name + "\": " + typo + "}}"))
          .as(name)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("#/components/" + name.replace("/", "~1") + "/type");
    }
    // Nor is a $ref in what a root $ref reaches below such a resource taken from the root.
    assertThatCode(() -> json("{\"$ref\": \"#/$defs/inner/properties/p\", \"x-other\":"
        + " {\"type\": \"strnig\"}, \"$defs\": {\"inner\": {\"$id\": \"https://example.com/inner\","
        + " \"properties\": {\"p\": {\"$ref\": \"#/x-other\"}},"
        + " \"x-other\": {\"type\": \"string\"}}}}")).doesNotThrowAnyException();
    // A property named $id is no embedded resource: the $refs below it are followed.
    assertThatThrownBy(() -> json("{\"$ref\": \"#/components/schemas/Doc/properties/meta\","
        + " \"components\": {\"schemas\": {\"Doc\": {\"properties\":"
        + " {\"$id\": {\"type\": \"string\"}, \"meta\": {\"$ref\": \"#/components/schemas/B\"}}},"
        + " \"B\": " + typo + "}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/components/schemas/B/type");
    // A $dynamicRef with a JSON pointer is followed as a $ref is.
    assertThatThrownBy(() -> json("{\"$dynamicRef\": \"#/components/schemas/A\","
        + " \"components\": {\"schemas\": {\"A\": " + typo + "}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/components/schemas/A/type");
    // The root's own $id is no embedded resource: its $refs are followed.
    String rootId = "{\"$id\": \"https://example.com/root\"," + openApi.substring(1);
    assertThatThrownBy(() -> json(rootId + "{\"type\": \"strnig\"}}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("#/components/schemas/A/type");
    // The root's own URI written before the pointer is the root, absolute or relative.
    for (String self : new String[] {"https://example.com/root", "root"}) {
      assertThatThrownBy(() -> json("{\"$id\": \"https://example.com/root\", \"$ref\": \"" + self
          + "#/components/A\", \"components\": {\"A\": " + typo + "}}"))
          .as(self)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("#/components/A/type");
    }
    // Resolved as json-sKema's loader does, from its base mem://input: a relative $id too.
    for (String self : new String[] {"{\"$id\": \"root.json\", \"$ref\": \"/root.json#/c/A\",",
        "{\"$ref\": \"mem://input#/c/A\",", "{\"$id\": \"a%2Fb\", \"$ref\": \"a%2Fb#/c/A\","}) {
      assertThatThrownBy(() -> json(self + " \"c\": {\"A\": " + typo + "}}"))
          .as(self)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("#/c/A/type");
    }
    // Another document's pointer is not one into this schema: not checked here.
    for (String other : new String[] {"{\"$id\": \"https://example.com/root\", \"$ref\":"
        + " \"https://example.com/other#/components/A\",", "{\"$ref\": \"other#/components/A\","}) {
      Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(() -> json(other
          + " \"components\": {\"A\": {\"type\": \"strnig\"}}}"));
      assertThat(thrown == null ? "" : thrown.getMessage()).as(other)
          .doesNotContain("#/components/A/type");
    }
    // Each complaint is cut: a long property name does not make a long message.
    assertThatThrownBy(() -> json("{\"properties\": {\"" + "p".repeat(5000)
        + "\": {\"type\": \"strnig\"}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("breaks the rules of draft 2020-12")
        .satisfies(e -> assertThat(e.getMessage()).hasSizeLessThan(1500));
    // A schema as generators write it (Pydantic v2 style) passes.
    assertThatCode(() -> json("{\"$defs\": {\"Item\": {\"title\": \"Item\", \"type\": \"object\","
        + " \"properties\": {\"name\": {\"type\": \"string\", \"description\": \"The name\","
        + " \"examples\": [\"pen\"], \"readOnly\": true},"
        + " \"price\": {\"type\": \"number\", \"exclusiveMinimum\": 0},"
        + " \"note\": {\"anyOf\": [{\"type\": \"string\"}, {\"type\": \"null\"}],"
        + " \"default\": null, \"deprecated\": true},"
        + " \"image\": {\"type\": \"string\", \"contentMediaType\": \"image/png\","
        + " \"contentEncoding\": \"base64\"}},"
        + " \"required\": [\"name\", \"price\"], \"additionalProperties\": false,"
        + " \"dependentRequired\": {\"image\": [\"note\"]}}},"
        + " \"type\": \"object\", \"properties\": {\"items\": {\"type\": \"array\","
        + " \"items\": {\"$ref\": \"#/$defs/Item\"}, \"minItems\": 1},"
        + " \"kind\": {\"const\": \"order\"}}, \"required\": [\"items\"]}"))
        .doesNotThrowAnyException();
    // Keywords draft 2020-12 does not know stay allowed, as do $schema and $defs.
    assertThatCode(() -> json("{\"$schema\": \"" + StructuredAnswer.DIALECT + "\","
        + " \"x-custom\": 1, \"$defs\": {\"a\": {\"$ref\": \"#\"}},"
        + " \"type\": [\"string\", \"null\"]}"))
        .doesNotThrowAnyException();
  }

  /**
   * A count is any whole number, written with a fraction or an exponent too, up to what an int
   * holds, wherever it stands in the schema: data such as default or const included, which a
   * $ref can reach.
   */
  @Test
  public void aWholeCountIsTakenHoweverItIsWritten() throws Exception {
    StructuredAnswer exponent = json("{\"type\": \"string\", \"maxLength\": 1e7}");
    assertThat(exponent.parse("\"abc\"")).isEqualTo("abc");
    StructuredAnswer fraction = json("{\"type\": \"array\", \"minItems\": 2.0}");
    assertThat(catchInvalid(fraction, "[1]").reason()).contains("minItems");
    assertThat(fraction.parse("[1, 2]")).isEqualTo(Arrays.asList(1, 2));
    assertThat(fraction.instruction()).contains("2.0");
    assertThat(json("{\"maxLength\": 2147483647}").parse("\"abc\"")).isEqualTo("abc");
    StructuredAnswer inAnyOf = json("{\"anyOf\": [{\"type\": \"array\", \"minItems\": 2.0}]}");
    assertThat(catchInvalid(inAnyOf, "[1]").reason()).contains("minItems");
    assertThat(inAnyOf.parse("[1, 2]")).isEqualTo(Arrays.asList(1, 2));
    assertThat(json("{\"type\": \"array\", \"items\": {\"type\": \"string\", \"maxLength\": 1e7}}")
        .parse("[\"a\"]")).isEqualTo(Arrays.asList("a"));
    // Where the meta-schema checks a schema, a whole count is taken however it is written.
    for (String nested : Arrays.asList("{\"contentSchema\": {\"maxLength\": 1e7}}",
        "{\"dependencies\": {\"a\": {\"minItems\": 1e7}, \"b\": [\"a\"]}}",
        "{\"if\": {\"maxProperties\": 1e7}, \"then\": {\"minProperties\": 1e7}}",
        "{\"items\": {\"maxLength\": 1e7}}", "{\"contains\": {\"maxLength\": 1e7}}",
        "{\"additionalProperties\": {\"maxLength\": 1e7}}",
        "{\"propertyNames\": {\"maxLength\": 1e7}}", "{\"not\": {\"maxLength\": 1e7}}",
        "{\"else\": {\"maxLength\": 1e7}}", "{\"unevaluatedItems\": {\"maxLength\": 1e7}}",
        "{\"unevaluatedProperties\": {\"maxLength\": 1e7}}",
        "{\"oneOf\": [{\"maxLength\": 1e7}]}", "{\"prefixItems\": [{\"maxLength\": 1e7}]}",
        "{\"patternProperties\": {\"^a\": {\"maxLength\": 1e7}}}",
        "{\"$defs\": {\"A\": {\"maxLength\": 1e7}}}",
        "{\"definitions\": {\"A\": {\"maxLength\": 1e7}}}",
        "{\"dependentSchemas\": {\"a\": {\"maxLength\": 1e7}}}")) {
      assertThatCode(() -> json(nested)).as(nested).doesNotThrowAnyException();
    }
    // Anywhere, data too: a $ref, $id or $anchor can make a schema of it for json-sKema.
    for (String data : Arrays.asList("{\"default\": {\"maxLength\": 1e7}}",
        "{\"const\": {\"maxLength\": 1e7}}", "{\"examples\": [{\"maxItems\": 2.0}]}",
        "{\"type\": \"object\", \"x-limits\": {\"maxItems\": 1e7}}")) {
      assertThatCode(() -> json(data)).as(data).doesNotThrowAnyException();
    }
    for (String data : Arrays.asList("{\"default\": {\"maxLength\": 1e400}}",
        "{\"enum\": [{\"maxLength\": 1e400}]}", "{\"examples\": [{\"maxItems\": 2147483648}]}",
        "{\"type\": \"object\", \"x-limits\": {\"maxItems\": 5000000000}}")) {
      assertThatThrownBy(() -> json(data)).as(data)
          .isInstanceOf(AgentConnectorException.class)
          .hasMessageContaining("more than the validator can check");
    }
  }

  /**
   * Draft 2020-12 has numbers of the same value equal, however written: {@code uniqueItems} refuses
   * {@code [1, 1.0]}, which json-sKema takes for two values. A number with a fraction or an
   * exponent is checked as the {@code Double} the process gets: two that are the same
   * {@code Double} are the same item.
   */
  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = {"[1, 1.0]", "[1.0, 1]", "[[1], [1.0]]", "[{\"a\": 1}, {\"a\": 1.00}]",
      "[1e2, 100]", "[1.5e1, 15]", "[-0.0, 0]",
      "[9007199254740993.0, 9007199254740992.0]", "[{\"a\": [1e20]}, {\"a\": [1.00000000000000001e20]}]"})
  public void uniqueItemsTakesAWholeNumberWithAFractionForTheInteger(String answer) {
    StructuredAnswer format = json("{\"type\": \"array\", \"uniqueItems\": true}");

    assertThatThrownBy(() -> format.parse(answer))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("the same array element occurs");
  }

  /**
   * {@code 9007199254740993.0} is the {@code Double} 9007199254740992, which the process gets: a
   * {@code const} or {@code enum} of 9007199254740993 refuses it.
   */
  @Test
  public void constAndEnumCheckTheDoubleTheProcessGets() {
    assertThatThrownBy(() -> json("{\"const\": 9007199254740993}").parse("9007199254740993.0"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class).hasMessageContaining("const");
    assertThatThrownBy(() -> json("{\"enum\": [9007199254740993]}").parse("9007199254740993.0"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class).hasMessageContaining("enum");
    assertThatThrownBy(() -> json("{\"type\": \"array\", \"uniqueItems\": true,"
        + " \"items\": {\"const\": 9007199254740993}}").parse("[9007199254740993.0]"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class).hasMessageContaining("const");
    assertThatThrownBy(() -> json("{\"type\": \"array\", \"uniqueItems\": true,"
        + " \"items\": {\"enum\": [9007199254740993]}}").parse("[9007199254740993.0]"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class).hasMessageContaining("enum");
  }

  /**
   * With the answer's whole numbers written as integers, const, enum and multipleOf check it as
   * written, past 2^53 too, written the same way as the schema or another; uniqueItems elsewhere
   * in the schema changes nothing.
   */
  @ParameterizedTest(name = "{0} with {1}")
  @org.junit.jupiter.params.provider.CsvSource(value = {
      "\"const\": 1e23|1e23", "\"const\": 1e23|100000000000000000000000",
      "\"const\": 100000000000000000000000|1e23", "\"enum\": [1e23, 5]|1e23",
      "\"multipleOf\": 1e23|1e23", "\"multipleOf\": 1e23|3e23", "\"const\": 1e300|1e300",
      "\"const\": 1.0|1", "\"const\": 1|1.0", "\"multipleOf\": 0.5|3.0"}, delimiter = '|')
  public void withUniqueItemsOtherKeywordsCheckAsWithout(String keyword, String number)
      throws Exception {
    assertThat(json("{" + keyword + "}").parse(number)).as("without uniqueItems").isNotNull();
    assertThat(json("{\"$defs\": {\"u\": {\"uniqueItems\": true}}, " + keyword + "}")
        .parse(number)).isNotNull();
    assertThat(json("{\"type\": \"array\", \"uniqueItems\": true, \"items\": {" + keyword
        + "}}").parse("[" + number + "]")).isInstanceOf(List.class);
  }

  /** uniqueItems takes 1 and 1.0 for the same item wherever it stands in the schema. */
  @ParameterizedTest(name = "{0} with {1}")
  @org.junit.jupiter.params.provider.CsvSource(value = {
      "{\"type\": \"array\", \"contains\": {\"type\": \"array\", \"uniqueItems\": true}}|[[1, 1.0]]|false",
      "{\"type\": \"array\", \"if\": {\"uniqueItems\": true}, \"else\": {\"maxItems\": 0}}|[1, 1.0]|false",
      "{\"not\": {\"not\": {\"uniqueItems\": true}}}|[1, 1.0]|false",
      "{\"not\": {\"uniqueItems\": true}}|[1, 1.0]|true",
      "{\"oneOf\": [{\"uniqueItems\": true}, {\"maxItems\": 5}]}|[1, 1.0]|true",
      "{\"anyOf\": [{\"uniqueItems\": true}, {\"items\": {\"const\": 100000000000000000000000}}]}|[1e23, 1e23]|true"},
      delimiter = '|')
  public void uniqueItemsHoldsUnderEveryKeyword(String schema, String answer, boolean matches)
      throws Exception {
    if (matches) {
      assertThat(json(schema).parse(answer)).isInstanceOf(List.class);
    } else {
      assertThatThrownBy(() -> json(schema).parse(answer))
          .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    }
  }

  /**
   * A known limit: past 2^53 a whole number with an exponent stays a {@code Double} for
   * json-sKema, and uniqueItems takes it for a different value than the same integer written out.
   */
  @Test
  public void pastTwoToTheFiftyThreeUniqueItemsComparesAsJsonSkemaDoes() throws Exception {
    assertThat(json("{\"type\": \"array\", \"uniqueItems\": true}")
        .parse("[100000000000000000000, 1e20]")).isInstanceOf(List.class);
  }

  /**
   * A whole number is an integer however written, up to 2^53: {@code 1e9} as well as {@code 3.0},
   * though json-sKema reads the one as a Double it writes with an exponent. Past 2^53 a number
   * with an exponent stays no integer for json-sKema. Nothing else in the schema changes this.
   */
  @Test
  public void typeIntegerTakesAWholeNumberWithAnExponent() throws Exception {
    for (String schema : new String[] {"{\"type\": \"integer\"}",
        "{\"$defs\": {\"u\": {\"uniqueItems\": true}}, \"type\": \"integer\"}"}) {
      for (String number : new String[] {"3.0", "1e9", "10000000.0", "-1e7",
          "9007199254740992.0"}) {
        assertThat(json(schema).parse(number)).as(schema + " " + number).isNotNull();
      }
      assertThatThrownBy(() -> json(schema).parse("1e20")).as(schema)
          .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    }
    assertThatThrownBy(() -> json("{\"not\": {\"type\": \"integer\"}}").parse("1e9"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    assertThat(json("{\"properties\": {\"n\": {\"type\": \"integer\"}}}")
        .parse("{\"n\": 1e9}")).isInstanceOf(Map.class);
  }

  @Test
  public void uniqueItemsKeepsDistinctNumbersApart() throws Exception {
    StructuredAnswer format = json("{\"type\": \"array\", \"uniqueItems\": true}");

    assertThat(format.parse("[1, 1.5, 2.0, 9007199254740992.0, 9007199254740993,"
        + " 9007199254740993.5e0]"))
        .isEqualTo(Arrays.asList(1, 1.5, 2.0, 9.007199254740992E15, 9007199254740993L,
            9.007199254740994E15));
    assertThat(format.parse("[0.1, 0.25]")).isEqualTo(Arrays.asList(0.1, 0.25));
    assertThatThrownBy(() -> format.parse("[1.5, 1.50]"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class);
  }

  /**
   * json-sKema compares a bound as a double: an integer that is the same double as a bound without
   * being the same number cannot be checked exactly and is refused. Past 2^53, a bound a double
   * does not hold exactly, and a fraction a double rounds are such cases; any other integer is
   * checked and kept as it is.
   */
  @Test
  public void anIntegerIsCheckedExactlyAgainstABound() throws Exception {
    String refused = "cannot be checked exactly against a bound";
    StructuredAnswer bound = json("{\"type\": \"integer\", \"maximum\": 9007199254740992}");
    assertThat(bound.parse("9007199254740992")).isEqualTo(9007199254740992L);
    StructuredAnswer.InvalidAnswer invalid = catchInvalid(bound, "9007199254740993");
    assertThat(invalid.reason()).contains(refused).doesNotContain("9007199254740993");

    // A bound a double rounds down to 2^53: 2^53 is below it, not equal.
    assertThat(catchInvalid(json("{\"minimum\": 9007199254740993}"), "9007199254740992")
        .reason()).contains(refused);
    // A fraction rounded up: 4503599627370498 is past it, 4503599627370497 is not.
    StructuredAnswer fraction = json("{\"maximum\": 4503599627370497.5}");
    assertThat(catchInvalid(fraction, "4503599627370498").reason()).contains(refused);
    assertThat(fraction.parse("4503599627370497")).isEqualTo(4503599627370497L);
    assertThat(fraction.instruction()).contains("4503599627370497.5");
    StructuredAnswer belowOne = json("{\"maximum\": 0.99999999999999999999}");
    assertThat(catchInvalid(belowOne, "1").reason()).contains(refused);
    // Written with a fraction or an exponent, the same number is refused the same.
    assertThat(catchInvalid(belowOne, "1.0").reason()).contains(refused);
    assertThat(catchInvalid(belowOne, "{\"a\": [1e0]}").getMessage()).contains("#/a/0");
    assertThat(catchInvalid(fraction, "4503599627370498.0").reason()).contains(refused);
    // More digits than a double holds, against a bound it holds: 1.0 is 1, the other is past it.
    StructuredAnswer one = json("{\"maximum\": 1}");
    assertThat(catchInvalid(one, "1.0000000000000000001").reason()).contains(refused);
    assertThat(one.parse("1.0")).isEqualTo(1.0);
    assertThat(one.parse("[0.5, 1]")).isEqualTo(Arrays.asList(0.5, 1));
    // An exclusive upper bound a double rounds up to 4503599627370498: that is past it.
    assertThat(catchInvalid(json("{\"exclusiveMaximum\": 4503599627370497.5}"),
        "4503599627370498").reason()).contains(refused);
    // An exponent no BigDecimal holds, which a double reads as 0: invalid, no failure.
    assertThat(catchInvalid(one, "1e-2147483649").reason())
        .contains("cannot be read exactly");
    assertThat(catchInvalid(one, "{\"a\": 0e2147483649}").reason())
        .contains("cannot be read exactly");
    // Too small for a double, against the commonest bound, 0: -1e-400 is below it, 1e-400 above,
    // though both are the double 0 (one of them -0.0); -0.0 itself is 0.
    assertThat(catchInvalid(json("{\"minimum\": 0}"), "-1e-400").reason()).contains(refused);
    assertThat(catchInvalid(json("{\"maximum\": 0}"), "1e-400").reason()).contains(refused);
    assertThat(json("{\"minimum\": 0}").parse("-0.0")).isEqualTo(-0.0);
    // A bound a double does not hold, met as written: 0.1 is 0.1.
    assertThat(json("{\"maximum\": 0.1}").parse("0.1")).isEqualTo(0.1);
    // Trailing zeros stay as written for the model.
    assertThat(json("{\"maximum\": 100.0, \"multipleOf\": 0.50}").instruction())
        .contains("100.0").contains("0.50");

    StructuredAnswer nested = json("{\"properties\": {\"n\": {\"anyOf\": ["
        + "{\"exclusiveMinimum\": -1e20}, {\"type\": \"string\"}]}}}");
    assertThat(catchInvalid(nested, "{\"n\": -100000000000000000001}").getMessage())
        .contains(refused).contains("#/n");

    // The negative side, and -2^53 itself, which a double holds.
    // -9007199254740993 rounds to -2^53, and -2^53 is past it.
    assertThat(catchInvalid(json("{\"maximum\": -9007199254740993}"), "-9007199254740992")
        .reason()).contains(refused);
    assertThat(catchInvalid(json("{\"minimum\": -9007199254740993}"), "-9007199254740994")
        .reason()).doesNotContain(refused).contains("minimum");
    assertThat(json("{\"minimum\": -9007199254740992}").parse("-9007199254740992"))
        .isEqualTo(-9007199254740992L);
    // A bound too large for a double is still a number, read as written.
    StructuredAnswer huge = json("{\"maximum\": 1e400}");
    assertThat(huge.parse("12345")).isEqualTo(12345);
    assertThat(huge.instruction()).doesNotContain("Infinity");

    assertThat(catchInvalid(json("{\"maximum\": 100}"), "9007199254740993").reason())
        .doesNotContain(refused).contains("maximum");
    assertThat(json("{\"type\": \"integer\"}").parse("9007199254740993"))
        .isEqualTo(9007199254740993L);
    assertThat(json("{\"properties\": {\"maximum\": {\"type\": \"integer\"}}}")
        .parse("{\"maximum\": 123456789012345678901234567890}"))
        .isEqualTo(Collections.singletonMap("maximum",
            new java.math.BigInteger("123456789012345678901234567890")));
  }

  // ── what the model gets ────────────────────────────────────────────────────

  @Test
  public void theSchemaGoesToTheModelAsStructuredOutput() {
    StructuredAnswer format = json(SCHEMA);

    ChatRequest chat = format.applyTo(
        ChatRequest.builder().messages(UserMessage.from("hi")).build());

    assertThat(chat.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
    assertThat(chat.responseFormat().jsonSchema().name()).isEqualTo("response");
    assertThat(((JsonRawSchema) chat.responseFormat().jsonSchema().rootElement()).schema())
        .contains("\"decision\"");
    assertThat(chat.messages()).hasSize(1);
    assertThat(format.instruction()).contains("JSON").contains("\"$defs\"");
  }

  /**
   * With a reasoning summary the connector talks to OpenAI's Responses API. As in production, the
   * request AiServices hands the transformer carries the common parameters only, the tools among
   * them; the reasoning settings are the model's defaults, which the model merges with the request
   * after the transformer ran. The merged parameters the model's client gets carry all of them:
   * the format, the tools, the reasoning settings, and strict unset, which LangChain4j's
   * OpenAiResponsesClient (1.16.3) sends as false. The request body itself is not built here.
   */
  @Test
  public void theResponsesApiGetsTheSchemaTheToolsAndItsReasoningSettings() {
    StructuredAnswer format = json(SCHEMA);
    dev.langchain4j.agent.tool.ToolSpecification tool =
        dev.langchain4j.agent.tool.ToolSpecification.builder().name("lookUp").build();
    ChatRequest request = ChatRequest.builder().messages(UserMessage.from("hi"))
        .parameters(dev.langchain4j.model.chat.request.ChatRequestParameters.builder()
            .toolSpecifications(tool).build())
        .build();
    dev.langchain4j.model.openai.OpenAiResponsesChatModel model =
        dev.langchain4j.model.openai.OpenAiResponsesChatModel.builder().apiKey("stub")
            .modelName("stub").reasoningSummary("auto").reasoningEffort("low").build();

    ChatRequest chat = format.applyTo(request);
    // What ChatModel.chat (LangChain4j 1.16.3) does before doChat.
    dev.langchain4j.model.chat.request.ChatRequestParameters merged =
        model.defaultRequestParameters().overrideWith(chat.parameters());

    assertThat(merged)
        .isInstanceOf(dev.langchain4j.model.openai.OpenAiResponsesChatRequestParameters.class);
    dev.langchain4j.model.openai.OpenAiResponsesChatRequestParameters parameters =
        (dev.langchain4j.model.openai.OpenAiResponsesChatRequestParameters) merged;
    assertThat(parameters.reasoningSummary()).isEqualTo("auto");
    assertThat(parameters.reasoningEffort()).isEqualTo("low");
    assertThat(parameters.strictJsonSchema()).as("unset").isNull();
    assertThat(parameters.toolSpecifications()).containsExactly(tool);
    assertThat(parameters.responseFormat().type()).isEqualTo(ResponseFormatType.JSON);
    assertThat(parameters.responseFormat().jsonSchema().name()).isEqualTo("response");
    assertThat(((JsonRawSchema) parameters.responseFormat().jsonSchema().rootElement()).schema())
        .contains("\"decision\"");
  }

  /**
   * Only a stop at the output token limit cuts an answer off; any other finish reason, or none,
   * leaves it to the check against the schema. A content filter is a refusal (responseBlocked),
   * raised before the answer is read.
   */
  @Test
  public void onlyTheOutputTokenLimitCutsAnAnswerOff() {
    for (dev.langchain4j.model.output.FinishReason reason
        : dev.langchain4j.model.output.FinishReason.values()) {
      assertThat(AgentConnectorImpl.cutOff(reason)).as(reason.name())
          .isEqualTo(reason.name().equals("LENGTH"));
    }
    assertThat(AgentConnectorImpl.cutOff(null)).isFalse();
  }

  /** The model gets the schema without $schema, which some providers refuse; it is checked with. */
  @Test
  public void theModelGetsTheSchemaWithoutItsDialect() throws Exception {
    StructuredAnswer format = json("{\"$schema\": \"" + StructuredAnswer.DIALECT + "#\","
        + " \"type\": \"object\", \"required\": [\"decision\"]}");

    ChatRequest chat = format.applyTo(
        ChatRequest.builder().messages(UserMessage.from("hi")).build());

    assertThat(((JsonRawSchema) chat.responseFormat().jsonSchema().rootElement()).schema())
        .doesNotContain("$schema").contains("\"required\"");
    assertThat(format.instruction()).doesNotContain("$schema");
    assertThat(catchInvalid(format, "{}").getMessage()).contains("required");
  }

  /**
   * A $ref that leads back to itself is refused before the model is asked, wherever the stack
   * ends: json-sKema runs out of it with a StackOverflowError or its IllegalStateException.
   */
  @Test
  public void aSchemaWhoseRefLeadsBackToItselfIsRefused() throws Exception {
    String cycle = "{\"$ref\": \"#/$defs/a\", \"$defs\": {"
        + "\"a\": {\"$ref\": \"#/$defs/b\"}, \"b\": {\"$ref\": \"#/$defs/a\"}}}";

    for (int kb = 64; kb <= 2048; kb += 16) {
      Object outcome = onStackOf(kb, () -> json(cycle));
      assertThat(outcome).as(kb + " KB").isInstanceOf(AgentConnectorException.class);
      assertThat(((Throwable) outcome).getMessage()).as(kb + " KB")
          .contains("leads back to itself");
    }
  }

  /**
   * One the check reaches only inside the answer makes the answer invalid, no incident. json-sKema
   * runs out of stack on it, which shows as a StackOverflowError or, depending on where the stack
   * ends, as its IllegalStateException without a message. Checked on threads with stacks from
   * 64 KB to 2 MB, so both show; both give the same reason, and the answer after is checked as
   * before.
   */
  @Test
  public void aRefCycleInsideTheAnswerMakesItInvalidWhereverTheStackEnds() throws Exception {
    StructuredAnswer format = json("{\"type\": \"object\","
        + " \"properties\": {\"x\": {\"$ref\": \"#/$defs/a\"}}, \"$defs\": {"
        + "\"a\": {\"$ref\": \"#/$defs/b\"}, \"b\": {\"$ref\": \"#/$defs/a\"}}}");

    for (int kb = 64; kb <= 2048; kb += 16) {
      Object outcome = onStackOf(kb, () -> catchInvalid(format, "{\"x\": 1}").reason());
      assertThat(outcome).as(kb + " KB").isInstanceOf(String.class);
      assertThat((String) outcome).as(kb + " KB").contains("leads back to itself");
    }
    assertThat(format.parse("{\"y\": 1}")).as("the schema still checks after")
        .isEqualTo(Collections.singletonMap("y", 1));
  }

  /**
   * A $ref with a space in it: json-sKema throws a URISyntaxException it does not declare, refused
   * like any other schema it cannot use.
   */
  @Test
  public void aSchemaWithARefItCannotTurnIntoAUriIsRefused() {
    assertThatThrownBy(() -> json("{\"properties\": {\"x\": {\"$ref\": \"#/$defs/my type\"}},"
        + " \"$defs\": {\"my type\": {\"type\": \"string\"}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema");
  }

  /**
   * An answer is read as deep as the process can store it: Java serialization recurses per level,
   * so a valid answer nested deeper than that is invalid rather than an incident later.
   */
  @Test
  public void anAnswerDeeperThanTheProcessCanStoreIsInvalid() throws Exception {
    StructuredAnswer format = json("{\"type\": \"array\"}");
    int depth = StructuredAnswer.ANSWER_DEPTH;

    Object deepest = format.parse(repeat("[", depth) + repeat("]", depth));
    try (java.io.ObjectOutputStream out =
        new java.io.ObjectOutputStream(new java.io.ByteArrayOutputStream())) {
      out.writeObject(deepest);
    }
    assertThat(catchInvalid(format, repeat("[", depth + 1) + repeat("]", depth + 1)).reason())
        .contains("nested too deeply");
    assertThat(catchInvalid(format, repeat("[", 999) + repeat("]", 999)).reason())
        .contains("nested too deeply");
  }

  /** A $ref to an anchor that is not there: json-sKema throws a plain Error, refused as well. */
  @Test
  public void aSchemaWithARefToAMissingAnchorIsRefused() {
    assertThatThrownBy(() -> json("{\"properties\": {\"x\": {\"$ref\": \"#zzz\"}}}"))
        .isInstanceOf(AgentConnectorException.class)
        .hasMessageContaining("cannot be used as a JSON Schema")
        .hasMessageContaining("#zzz");
  }

  /** A schema nested deeper than the stack lets json-sKema load it is refused, not an Error. */
  @Test
  public void aSchemaNestedTooDeeplyIsRefused() throws Exception {
    StringBuilder schema = new StringBuilder();
    for (int i = 0; i < 900; i++) {
      schema.append("{\"items\": ");
    }
    schema.append("{}");
    for (int i = 0; i < 900; i++) {
      schema.append('}');
    }

    Object outcome = onStackOf(256, () -> json(schema.toString()));

    assertThat(outcome).isInstanceOf(AgentConnectorException.class);
    assertThat(((Throwable) outcome).getMessage()).contains("nested too deeply");
  }

  /**
   * An answer as deep as it may be read, against a schema that follows it all the way down, may
   * still be deeper than a small stack lets json-sKema check it: then it is invalid, wherever the
   * stack ends, never an Error.
   */
  @Test
  public void anAnswerDeeperThanTheStackLetsItBeCheckedIsInvalid() throws Exception {
    StructuredAnswer format = json("{\"type\": \"array\", \"items\": {\"$ref\": \"#\"}}");
    int depth = StructuredAnswer.ANSWER_DEPTH;
    String answer = repeat("[", depth) + repeat("]", depth);

    // Where the stack ends (json-sKema, or the walk around it) depends on the JVM and the JIT; the
    // reason names the depth either way.
    int ranOut = 0;
    for (int kb = 64; kb <= 512; kb += 16) {
      Object outcome = onStackOf(kb, () -> {
        try {
          return format.parse(answer);
        } catch (StructuredAnswer.InvalidAnswer e) {
          return e.reason();
        }
      });
      if (outcome instanceof String) {
        assertThat((String) outcome).as(kb + " KB").contains("nested too deeply");
        ranOut++;
      } else {
        assertThat(outcome).as(kb + " KB: checked, or invalid; never an Error")
            .isInstanceOf(List.class);
      }
    }
    assertThat(ranOut).as("stacks on which the check ran out").isPositive();
  }

  /**
   * A pattern Java's regex engine matches by recursion runs out of stack on a long string: the
   * answer cannot be checked, and the reason says the pattern, not a $ref or nesting.
   */
  @Test
  public void aPatternThatRunsOutOfStackIsNamed() throws Exception {
    StructuredAnswer format = json("{\"type\": \"object\", \"properties\": {"
        + "\"x\": {\"type\": \"string\", \"pattern\": \"^(a|b)*$\"}}}");
    String answer = "{\"x\": \"" + repeat("a", 20000) + "\"}";

    Object outcome = onStackOf(256, () -> catchInvalid(format, answer).reason());

    assertThat(outcome).isInstanceOf(String.class);
    assertThat((String) outcome).contains("'pattern' runs out of stack")
        .doesNotContain("leads back to itself");
  }

  /**
   * An answer over another of Jackson's limits than the depth, such as a number of more than 1000
   * digits, is too large to read, not nested too deeply; in words of its own, not Jackson's.
   */
  @Test
  public void anAnswerOverAnotherLimitIsTooLargeNotTooDeep() {
    StructuredAnswer.InvalidAnswer invalid =
        catchInvalid(json("{}"), "{\"n\": " + repeat("9", 1001) + "}");

    assertThat(invalid.reason()).contains("too large to be read")
        .doesNotContain("nested too deeply").doesNotContain("99999");
    assertThat(invalid.getMessage()).contains("too large to be read")
        .doesNotContain("StreamReadConstraints").doesNotContain("null");
  }

  /**
   * The stack may run out before json-sKema checks the answer, while it is read or walked: the
   * answer is invalid then too, never an Error. The stack is filled up to the last frame, and the
   * answer read as it frees, one frame at a time: the first read that does not end in an Error is
   * the one that ran out earliest, before the check.
   */
  @Test
  public void anAnswerTheStackRunsOutOnBeforeTheCheckIsInvalid() throws Exception {
    StructuredAnswer format = json("{\"type\": \"array\", \"items\": {\"$ref\": \"#\"}}");
    int depth = StructuredAnswer.ANSWER_DEPTH;
    String answer = repeat("[", depth) + repeat("]", depth);

    Object outcome = onStackOf(4096, () -> new Object() {
      Object first;

      Object dive() {
        try {
          dive();
        } catch (StackOverflowError e) {
          // The bottom of the stack; read as it frees.
        }
        if (first == null) {
          try {
            first = format.parse(answer);
          } catch (StackOverflowError e) {
            // Ran out before parse could catch it; one frame more next time.
          } catch (StructuredAnswer.InvalidAnswer e) {
            first = e.reason();
          }
        }
        return first;
      }
    }.dive());

    assertThat(outcome).isEqualTo(
        "The agent's answer cannot be read: it is nested too deeply for the stack.");
  }

  /** A language tag right before a string, the root of a schema for a string, is a tag too. */
  @Test
  public void aTagRightBeforeAStringIsATag() throws Exception {
    assertThat(json("{\"type\": \"string\"}").parse("```json\"approve\"```"))
        .isEqualTo("approve");
  }

  /** Five failures are named, the rest counted, in the reason and the message alike. */
  @Test
  public void moreThanFiveFailuresAreCounted() {
    StringBuilder properties = new StringBuilder();
    StringBuilder answer = new StringBuilder();
    for (char name = 'a'; name <= 'g'; name++) {
      properties.append(name == 'a' ? "" : ", ").append('"').append(name)
          .append("\": {\"enum\": [1]}");
      answer.append(name == 'a' ? "" : ", ").append('"').append(name).append("\": 2");
    }
    StructuredAnswer.InvalidAnswer invalid = catchInvalid(
        json("{\"type\": \"object\", \"properties\": {" + properties + "}}"),
        "{" + answer + "}");

    assertThat(invalid.reason()).endsWith(" (and 2 more).");
    assertThat(invalid.reason().split("at schema", -1)).hasSize(6);
    assertThat(invalid.getMessage()).contains(" (and 2 more).");
  }

  /** Where JSON breaks counts in the answer as shown: trimmed, the fence before the JSON included. */
  @Test
  public void whereTheJsonBreaksCountsInTheAnswer() {
    StructuredAnswer.InvalidAnswer invalid = catchInvalid(json(SCHEMA),
        "\n\n```json\n{\n  \"decision\": x\n}\n```");

    // Counted in the trimmed answer the excerpt shows, fence included: the x on line 3.
    assertThat(invalid.reason()).isEqualTo(
        "The agent's answer is not valid JSON (line 3, column 15 of the answer).");
    // The process sees where too, not only the log.
    assertThat(invalid.getMessage())
        .startsWith("The agent's answer is not valid JSON (line 3, column 15 of the answer): ")
        .contains(" Answer: ```json\n{\n  \"decision\": x");
  }

  @Test
  public void whereTheJsonBreaksOnTheFenceLineCountsTheTag() {
    assertThat(catchInvalid(json(SCHEMA), "```json{\"decision\": x}```").reason())
        .contains("(line 1, column 21 of the answer)");
  }

  @Test
  public void moreAfterTheJsonValueIsNamedSoWithoutJacksonsWords() {
    String message = catchInvalid(json(SCHEMA),
        "{\"decision\":\"approve\"}\n{\"decision\":\"reject\"}").getMessage();

    assertThat(message).startsWith("The agent's answer goes on after its JSON value"
        + " (line 2, column 1 of the answer). Answer: ")
        .doesNotContain("Trailing token").doesNotContain("JsonNode");
    assertThat(catchInvalid(json(SCHEMA),
        "{\"decision\":\"approve\"} {\"decision\":\"reject\"}").reason())
        .contains("(line 1, column 24 of the answer)");
    // Prose that starts with no JSON token, the usual case.
    String prose = catchInvalid(json(SCHEMA), "{\"decision\":\"approve\"}\n\nI hope this helps.")
        .getMessage();
    assertThat(prose).startsWith("The agent's answer goes on after its JSON value"
        + " (line 3, column 1 of the answer). Answer: ").doesNotContain("Unrecognized token");
    // A second fenced block after the first.
    assertThat(catchInvalid(json(SCHEMA), "```json\n{\"decision\":\"approve\"}\n```\n```json\n"
        + "{\"decision\":\"reject\"}\n```").reason())
        .isEqualTo("The agent's answer goes on after its JSON value (line 3, column 1 of the"
            + " answer).");
    // After a value that is no object, where Jackson may read the space after it already.
    assertThat(catchInvalid(json(SCHEMA), "1 2").reason()).contains("(line 1, column 3 of");
    assertThat(catchInvalid(json(SCHEMA), "1\r\n2").reason()).contains("(line 2, column 1 of");
    assertThat(catchInvalid(json(SCHEMA), "\"a\" x").reason()).contains("(line 1, column 5 of");
    // A control character is no white space: it is where the answer goes on.
    assertThat(catchInvalid(json(SCHEMA), "{\"decision\":\"approve\"}\u0001{}").reason())
        .contains("(line 1, column 23 of");
  }

  /** A character outside the BMP, two chars in Java, is one column. */
  @Test
  public void aCharacterOutsideTheBmpIsOneColumn() {
    assertThat(catchInvalid(json(SCHEMA), "{\"😀\":1, x}").reason())
        .contains("(line 1, column 9 of the answer)");
  }

  /** Where, counted in the answer as shown: the fence before the JSON, and nothing else. */
  @Test
  public void whereTheJsonBreaksCountsTheFenceOnlyBeforeTheJson() {
    // The fence on its own line: the JSON's first line is the answer's second.
    assertThat(catchInvalid(json(SCHEMA), "```json\n{\"decision\": x}\n```").reason())
        .contains("(line 2, column 14 of the answer)");
    // Opened on the fence's line: its later lines are not shifted.
    assertThat(catchInvalid(json(SCHEMA), "```json{\n \"decision\": x\n}```").reason())
        .contains("(line 2, column 14 of the answer)");
    // JSON as short as text in the tag or the fence is still found after them.
    assertThat(catchInvalid(json(SCHEMA), "```json\nn\n```").reason()).contains("(line 2, ");
    assertThat(catchInvalid(json(SCHEMA), "```\n`\n```").reason()).contains("(line 2, ");
    // CRLF counts as one line break.
    assertThat(catchInvalid(json(SCHEMA), "```json\r\n{\r\n \"decision\": x\r\n}\r\n```")
        .reason()).contains("(line 3, column 14 of the answer)");
    // Ending early inside a fence: where the JSON ends, not in the closing fence.
    assertThat(catchInvalid(json(SCHEMA), "```json\n{\"a\":1\n```").reason())
        .contains("(line 2, column 7 of the answer)");
    // A longer fence is cut whole.
    assertThat(catchInvalid(json(SCHEMA), "````json\n{\"decision\": x}\n````").reason())
        .contains("(line 2, column 14 of the answer)");
    // A lone CR ends a line too, as Jackson counts.
    assertThat(catchInvalid(json(SCHEMA), "```json\r{\"decision\": x}\r```").reason())
        .contains("(line 2, column 14 of the answer)");
    // Prose after the JSON, inside the fence.
    assertThat(catchInvalid(json(SCHEMA),
        "```json\n{\"decision\":\"approve\"}\ntrue enough\n```").reason())
        .isEqualTo("The agent's answer goes on after its JSON value (line 3, column 1 of the"
            + " answer).");
  }

  @Test
  public void aDateTimeNeedsItsOffset() {
    StructuredAnswer format = json("{\"type\": \"object\", \"properties\":"
        + " {\"at\": {\"type\": \"string\", \"format\": \"date-time\"}}}");

    assertThat(catchInvalid(format, "{\"at\": \"2026-12-04T10:00:00\"}").reason())
        .contains("format");
    assertThatCode(() -> format.parse("{\"at\": \"2026-12-04T10:00:00Z\"}"))
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\"$schema\": \"https://json-schema.org/draft/2020-12/schema\", "})
  public void aFormatIsCheckedWithOrWithoutTheDialect(String dialect) {
    StructuredAnswer format = json("{" + dialect + "\"type\": \"object\", \"properties\":"
        + " {\"day\": {\"type\": \"string\", \"format\": \"date\"}}}");

    assertThat(catchInvalid(format, "{\"day\": \"someday\"}").reason()).contains("format");
    assertThatCode(() -> format.parse("{\"day\": \"2026-12-04\"}")).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\"$schema\": \"https://json-schema.org/draft/2020-12/schema\", "})
  public void aFormatTheValidatorDoesNotKnowIsNotChecked(String dialect) {
    StructuredAnswer format = json("{" + dialect + "\"type\": \"object\", \"properties\":"
        + " {\"id\": {\"type\": \"string\", \"format\": \"x-custom\"}}}");

    assertThatCode(() -> format.parse("{\"id\": \"anything\"}")).doesNotThrowAnyException();
  }

  /** json-sKema failing without a message is named by its kind, never as "null". */
  @Test
  public void aFailureWithoutAMessageIsNamedByItsKind() {
    assertThat(StructuredAnswer.cannotCheck(new NullPointerException(), null).getMessage())
        .contains("(NullPointerException)").doesNotContain("null");
    assertThat(StructuredAnswer.unusableSchema(new IllegalStateException()).getMessage())
        .endsWith(": IllegalStateException").doesNotContain("null");
    assertThat(StructuredAnswer.cannotCheck(new RuntimeException(""), null).getMessage())
        .as("an empty message").contains("(RuntimeException)");
    assertThat(StructuredAnswer.unusableSchema(new IllegalStateException("  ")).getMessage())
        .as("a blank message").endsWith(": IllegalStateException");
  }

  /** The stack runs out in the regex engine also when it ends in a JDK class the engine calls. */
  @Test
  public void aStackThatEndsInAClassTheRegexEngineCallsIsTheRegex() {
    StackOverflowError inCharacter = new StackOverflowError();
    inCharacter.setStackTrace(new StackTraceElement[] {
        new StackTraceElement("java.lang.Character", "toLowerCase", "Character.java", 1),
        new StackTraceElement("java.lang.CharacterDataLatin1", "toLowerCase", "C.java", 1),
        new StackTraceElement("java.util.regex.Pattern$CharPropertyGreedy", "match", "P.java", 1)});
    StackOverflowError inSkema = new StackOverflowError();
    inSkema.setStackTrace(new StackTraceElement[] {
        new StackTraceElement("java.lang.String", "hashCode", "String.java", 1),
        new StackTraceElement("com.github.erosb.jsonsKema.SchemaVisitor", "visit", "S.kt", 1),
        new StackTraceElement("java.util.regex.Pattern", "matcher", "Pattern.java", 1)});

    assertThat(StructuredAnswer.inRegex(inCharacter)).isTrue();
    assertThat(StructuredAnswer.inRegex(inSkema)).as("json-sKema's own recursion").isFalse();
  }

  /**
   * json-sKema's recursion that happens to run out while it matches a short string at a leaf is
   * not the pattern's doing: the regex engine holds only the top of the stack.
   */
  @Test
  public void aStackMostlyInJsonSkemaThatEndsInTheRegexIsNotThePattern() {
    List<StackTraceElement> frames = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      frames.add(new StackTraceElement("java.util.regex.Pattern$Loop", "match", "P.java", 1));
    }
    for (int i = 0; i < 500; i++) {
      frames.add(new StackTraceElement("com.github.erosb.jsonsKema.DefaultValidator", "visit",
          "V.kt", 1));
    }
    StackOverflowError deep = new StackOverflowError();
    deep.setStackTrace(frames.toArray(new StackTraceElement[0]));

    assertThat(StructuredAnswer.inRegex(deep)).isFalse();
  }

  /** Only json-sKema's own IllegalStateException without a message is taken for the stack. */
  @Test
  public void onlyJsonSkemasMessageLessIllegalStateIsTakenForTheStack() {
    IllegalStateException fromVisitor = new IllegalStateException();
    fromVisitor.setStackTrace(new StackTraceElement[] {new StackTraceElement(
        "com.github.erosb.jsonsKema.SchemaVisitor", "visit", "SchemaVisitor.kt", 1)});
    IllegalStateException elsewhere = new IllegalStateException();
    elsewhere.setStackTrace(new StackTraceElement[] {
        new StackTraceElement("java.util.ArrayDeque", "pop", "ArrayDeque.java", 1)});
    IllegalStateException withMessage = new IllegalStateException("x");
    withMessage.setStackTrace(fromVisitor.getStackTrace());

    assertThat(StructuredAnswer.ranOutOfStack(new StackOverflowError())).isTrue();
    assertThat(StructuredAnswer.ranOutOfStack(fromVisitor)).isTrue();
    assertThat(StructuredAnswer.ranOutOfStack(elsewhere)).isFalse();
    assertThat(StructuredAnswer.ranOutOfStack(withMessage)).isFalse();
    assertThat(StructuredAnswer.ranOutOfStack(new IllegalArgumentException())).isFalse();
  }

  /** What the call gives or throws, run on a thread with a stack of that many KB. */
  private static Object onStackOf(int kb, java.util.concurrent.Callable<?> call)
      throws InterruptedException {
    Object[] outcome = new Object[1];
    Thread thread = new Thread(null, () -> {
      try {
        outcome[0] = call.call();
      } catch (Throwable e) {
        outcome[0] = e;
      }
    }, "stack-" + kb, kb * 1024L);
    thread.start();
    thread.join();
    return outcome[0];
  }

  /** A JSON literal right after the opening fence is the answer, not a language tag. */
  @Test
  public void aFencedLiteralIsNoLanguageTag() throws Exception {
    StructuredAnswer format = json("{\"type\": \"boolean\"}");

    assertThat(format.parse("```true\n```")).isEqualTo(true);
    assertThat(format.parse("``` false ```")).isEqualTo(false);
    assertThat(format.parse("```json true```")).isEqualTo(true);
    assertThat(format.parse("```json\ntrue\n```")).isEqualTo(true);
    assertThat(format.parse("```truthy\ntrue\n```")).as("a tag that starts like one")
        .isEqualTo(true);
    assertThat(catchInvalid(json("{}"), "```null```").reason()).contains("JSON null");
    assertThat(catchInvalid(json("{}"), "```null \n```").reason()).contains("JSON null");
    assertThat(((Map<?, ?>) json("{}").parse("```nullable\n{\"a\": 1}\n```")).get("a"))
        .as("a tag that starts like null").isEqualTo(1);
  }

  // ── parsing the answer ─────────────────────────────────────────────────────

  @Test
  public void anAnswerThatMatchesIsParsedIntoMapsAndLists() throws Exception {
    Object value = json(SCHEMA).parse(
        "{\"decision\": \"approve\", \"items\": [{\"amount\": 12.5}, {\"amount\": 3}]}");

    Map<?, ?> map = (Map<?, ?>) value;
    assertThat(map.get("decision")).isEqualTo("approve");
    List<?> items = (List<?>) map.get("items");
    assertThat(((Map<?, ?>) items.get(0)).get("amount")).isEqualTo(12.5);
    assertThat(((Map<?, ?>) items.get(1)).get("amount")).isEqualTo(3);
  }

  @Test
  public void aMarkdownFenceAroundTheAnswerIsLeftOut() throws Exception {
    Object value = json(SCHEMA).parse("```json\n{\"decision\": \"reject\"}\n```");

    assertThat(((Map<?, ?>) value).get("decision")).isEqualTo("reject");
  }

  @Test
  public void fencesOfEveryShapeAreLeftOut() throws Exception {
    for (String answer : Arrays.asList(
        "```json\n{\"decision\": \"reject\"}\n```",
        "```json\n{\"decision\": \"reject\"}```",
        "```json {\"decision\": \"reject\"}```",
        "``` json\n{\"decision\": \"reject\"}\n```",
        "```\n{\"decision\": \"reject\"}\n```",
        "```{\"decision\": \"reject\"}```",
        "```json\r\n{\"decision\": \"reject\"}\r\n```",
        "```json{\"decision\": \"reject\"}```",
        "```JSON  {\"decision\": \"reject\"}  ```",
        "````json\n{\"decision\": \"reject\"}\n````",
        "~~~json\n{\"decision\": \"reject\"}\n~~~",
        "~~~~\n{\"decision\": \"reject\"}\n~~~~",
        "```json\n{\"decision\": \"reject\"}\n````")) {
      assertThat(((Map<?, ?>) json(SCHEMA).parse(answer)).get("decision"))
          .as(answer).isEqualTo("reject");
    }
  }

  /** Only a fence as Markdown has it is cut: what is not one stays, and is no JSON. */
  @Test
  public void whatIsNoFenceIsNotCut() {
    for (String answer : Arrays.asList(
        "````json\n{\"decision\": \"reject\"}\n```",
        "~~~json\n{\"decision\": \"reject\"}\n```",
        "``{\"decision\": \"reject\"}``",
        "```json\n{\"decision\": \"reject\"}")) {
      assertThat(catchInvalid(json(SCHEMA), answer).reason()).as(answer)
          .startsWith("The agent's answer is not valid JSON (line 1, column 1 ");
    }
  }

  /** A fence, open or closed, costs no backtracking over a long answer. */
  @Test
  public void aFenceOverALongAnswerIsQuick() {
    String spaces = repeat(" ", 50000);
    String letters = repeat("a", 50000);
    Map<String, String> reasons = new LinkedHashMap<String, String>();
    reasons.put("```" + spaces + "x", "not valid JSON");
    reasons.put("```" + spaces + "x```", "not valid JSON");
    reasons.put("```" + letters + "```", "not valid JSON");
    reasons.put("```" + letters + " " + spaces + "```", "holds no JSON");
    reasons.put(repeat("`", 100000), "holds no JSON");
    for (Map.Entry<String, String> answer : reasons.entrySet()) {
      String reason = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
          java.time.Duration.ofSeconds(2),
          () -> catchInvalid(json(SCHEMA), answer.getKey()).reason());
      assertThat(reason).contains(answer.getValue());
    }
  }

  /** A key given twice is no answer the schema can check, whichever value would count. */
  @Test
  public void aKeyGivenTwiceIsNoValidJson() {
    assertThatThrownBy(() -> json(SCHEMA).parse("{\"decision\": \"approve\", \"decision\": 1}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("not valid JSON");
  }

  /** JSON null gives the process nothing to read, even where the schema would allow it. */
  @Test
  public void anAnswerOfNullIsInvalid() {
    assertThatThrownBy(() -> json("{}").parse("null"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("JSON null");
  }

  /** A number too large for a Double would be infinite, which no JSON holds. */
  @Test
  public void aNumberTooLargeForADoubleIsInvalid() {
    StructuredAnswer.InvalidAnswer invalid =
        catchInvalid(json(SCHEMA), "{\"decision\": \"approve\", \"items\": [{\"amount\": 1e999}]}");

    assertThat(invalid.reason()).as("no pointer made of the answer's keys")
        .contains("too large").doesNotContain("amount");
    assertThat(invalid.getMessage()).contains("#/items/0/amount");
  }

  /**
   * The reason for the log names the keyword and its place in the schema, not the answer's values
   * nor its keys: they may be data. The message, for the process, names where in the answer.
   */
  @Test
  public void theReasonNamesNoValuesOfTheAnswer() {
    StructuredAnswer.InvalidAnswer invalid = catchInvalid(json(SCHEMA), "{\"decision\": \"secret-x\"}");

    assertThat(invalid.reason()).contains("enum at schema #/properties/decision")
        .doesNotContain("secret-x");
    assertThat(invalid.getMessage()).contains("#/decision").contains("secret-x");

    StructuredAnswer.InvalidAnswer key = catchInvalid(
        json("{\"type\": \"object\", \"additionalProperties\": false}"),
        "{\"max.mustermann@example.org\": 1}");
    assertThat(key.reason()).contains("additionalProperties").doesNotContain("mustermann");
    assertThat(key.getMessage()).contains("mustermann");

    StructuredAnswer.InvalidAnswer noJson = catchInvalid(json(SCHEMA), "{\"decision\": secret-y}");
    assertThat(noJson.reason()).contains("not valid JSON").contains("line 1")
        .doesNotContain("secret-y");
    assertThat(noJson.getMessage()).contains("secret-y");
  }

  /** A cut text never ends in half a surrogate pair, and fits. */
  @Test
  public void aCutTextKeepsSurrogatePairsWhole() {
    String text = "ab\uD83D\uDE00cdef";

    String cut = StructuredAnswer.cut(text, 6);

    assertThat(cut).isEqualTo("ab...");
    assertThat(StructuredAnswer.cut(text, 7)).isEqualTo("ab\uD83D\uDE00...");
    assertThat(StructuredAnswer.excerpt("x" + repeat("\uD83D\uDE00", 150)))
        .doesNotContain("\uD83D...");
  }

  private static String repeat(String text, int times) {
    StringBuilder result = new StringBuilder();
    for (int i = 0; i < times; i++) {
      result.append(text);
    }
    return result.toString();
  }

  /** The message fits a String variable on every database, the reason alone goes to the log. */
  @Test
  public void theMessageIsCutAndItsReasonHoldsNoAnswer() {
    StringBuilder values = new StringBuilder();
    for (int i = 0; i < 400; i++) {
      values.append(i == 0 ? "" : ", ").append("\"value-").append(i).append('"');
    }
    StructuredAnswer format = json("{\"type\": \"object\", \"properties\": {"
        + "\"a\": {\"enum\": [" + values + "]}, \"b\": {\"enum\": [" + values + "]}}}");

    StructuredAnswer.InvalidAnswer invalid = catchInvalid(format, "{\"a\": 1, \"b\": 2}");

    assertThat(invalid.getMessage().length()).isLessThanOrEqualTo(StructuredAnswer.MESSAGE_CHARS);
    assertThat(invalid.getMessage()).contains("Answer: {\"a\": 1, \"b\": 2}");
    assertThat(invalid.reason()).doesNotContain("Answer: ").doesNotContain("{\"a\": 1");
  }

  private static StructuredAnswer.InvalidAnswer catchInvalid(StructuredAnswer format,
      String answer) {
    try {
      format.parse(answer);
    } catch (StructuredAnswer.InvalidAnswer e) {
      return e;
    }
    throw new AssertionError("no InvalidAnswer for " + answer);
  }

  @Test
  public void anAnswerThatDoesNotMatchNamesWhatIsWrong() {
    assertThatThrownBy(() -> json(SCHEMA).parse(
        "{\"decision\": \"maybe\", \"items\": [{\"amount\": -1}, {}]}"))
        .isInstanceOf(StructuredAnswer.InvalidAnswer.class)
        .hasMessageContaining("does not match the JSON Schema")
        .hasMessageContaining("#/decision: ")
        .hasMessageContaining("#/items/0/amount: -1 is lower than minimum 0")
        .hasMessageContaining("#/items/1: required properties are missing: amount")
        .hasMessageContaining("Answer: {\"decision\": \"maybe\"");
  }

  @Test
  public void textAroundTheJsonIsNoJson() {
    for (String answer : Arrays.asList("Here it is: {\"decision\": \"approve\"}",
        "{\"decision\": \"approve\"} Hope that helps.", "", "   ")) {
      assertThatThrownBy(() -> json(SCHEMA).parse(answer))
          .as(answer).isInstanceOf(StructuredAnswer.InvalidAnswer.class);
    }
  }

  /** A schema may allow an array at the root; the validator takes it, whatever a provider does. */
  @Test
  public void aSchemaForAnArrayTakesAnArray() throws Exception {
    assertThat(json("{\"type\": \"array\"}").parse("[1, 2]")).isEqualTo(Arrays.asList(1, 2));
  }

  @Test
  public void aLongAnswerIsCutInTheMessage() {
    StringBuilder answer = new StringBuilder("no json ");
    while (answer.length() < 1000) {
      answer.append("blah ");
    }

    assertThatThrownBy(() -> json(SCHEMA).parse(answer.toString()))
        .hasMessageContaining("... (" + answer.toString().trim().length() + " characters)");
  }
}
