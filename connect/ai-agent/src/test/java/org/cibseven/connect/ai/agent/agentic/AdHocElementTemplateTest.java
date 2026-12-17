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
package org.cibseven.connect.ai.agent.agentic;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.cibseven.connect.ai.agent.AgentConnector;
import org.cibseven.connect.ai.agent.AgentConnectorConstants;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The element template for an agentic scope is the AI agent service task's template on another
 * element: the same connector, the same fields. Only what the loop owns is left out, and the
 * scope's limits are added. The two files are kept apart, so this is what stops them drifting.
 */
public class AdHocElementTemplateTest {

  protected static final String STANDARD = "/element-templates/cibseven-ai-agent.json";
  protected static final String AD_HOC = "/element-templates/cibseven-ai-agent-adhoc.json";

  /** The scope's setting for a refused model call, as the parse listener and the loop read it. */
  protected static final String ON_MODEL_REFUSAL =
      AgenticAdHocParseListener.PROPERTY_PREFIX + "onModelRefusal";

  /** As {@code ElementTemplateTextTest}: a few sentences the panel shows in full. */
  protected static final int MAX_DESCRIPTION = 500;

  /**
   * Connector fields that exist only on the ad hoc template, because what they mean has no
   * counterpart on a service task that runs once: {@code followUp} (CIB7-2137) replaces the
   * task on the first turn of a re-entry, which only a looping scope ever has, and the turn's
   * outcome (CIB7-2151) says how a turn ended, which a single run does not have.
   */
  protected static final List<String> AD_HOC_ONLY = Arrays.asList(
      "camunda:inputParameter:followUp", "camunda:outputParameter:${outcome}",
      // a service task throws a BPMN error whose message is the reason instead (CIB7-2170)
      "camunda:outputParameter:${invalidResponseReason}",
      // the same for a refused model call, with onModelRefusal = error on a service task
      "camunda:outputParameter:${modelRefusalReason}",
      // the AI agent task gets the same two inputs with CIB7-1843; until then only this template has them
      "camunda:inputParameter:" + AgenticAdHocParseListener.CONTEXT_VARIABLES,
      "camunda:inputParameter:" + AgenticAdHocParseListener.OPTIONAL_CONTEXT_VARIABLES);

  @Test
  public void itIsTheTemplateTheParseListenerLooksFor() throws IOException {
    JsonNode template = read(AD_HOC);

    assertThat(template.get("id").asText()).isEqualTo(AgenticAdHocParseListener.AD_HOC_TEMPLATE_ID);
    assertThat(template.get("name").asText()).isEqualTo(AgenticAdHocParseListener.AD_HOC_TEMPLATE_NAME);
    assertThat(template.get("appliesTo").toString()).isEqualTo("[\"bpmn:AdHocSubProcess\"]");
  }

  @Test
  public void itWritesTheAgentsConnectorAndTheScopesLimitsAndSettingsAsProperties()
      throws IOException {
    JsonNode template = read(AD_HOC);

    JsonNode scope = template.get("scopes").get(0);
    assertThat(scope.get("type").asText()).isEqualTo("camunda:Connector");
    assertThat(fields(scope.get("properties")).get("property:connectorId").get("value").asText())
        .isEqualTo(AgenticTurnRunner.AGENT_CONNECTOR_ID);

    // The agent's limits (CIB7-2148), where its conversation lives and what bounds it across
    // entries (CIB7-2137) and what a limit does (CIB7-2151) -- none of these may be a child's to
    // rewrite, so none is an input parameter of the connector. The process variables it sees are
    // the connector's inputs, as on the AI agent task, read once at deployment (CIB7-2179).
    assertThat(fields(template.get("properties")).keySet()).containsExactlyInAnyOrder(
        "camunda:property:" + AgenticAdHocParseListener.MAX_TURNS,
        "camunda:property:" + AgenticAdHocParseListener.MAX_MODEL_CALLS,
        "camunda:property:" + AgenticAdHocParseListener.MAX_TURNS_TOTAL,
        "camunda:property:" + AgenticAdHocParseListener.CONVERSATION,
        "camunda:property:" + AgenticAdHocParseListener.ON_LIMIT,
        "camunda:property:" + ON_MODEL_REFUSAL);
  }

  /**
   * What a refused model call does in an agentic scope: a setting of the scope beside On limit, not
   * an input a child could rewrite. Incident, as before, is the preset; the other choice ends the
   * turn with the refusal's code as the outcome, and its reason has an output field of its own.
   */
  @Test
  public void theOnModelRefusalFieldFailsTheStepOrEndsTheTurn() throws IOException {
    JsonNode template = read(AD_HOC);
    JsonNode field = fields(template.get("properties")).get("camunda:property:" + ON_MODEL_REFUSAL);

    assertThat(field).as("a setting of the scope").isNotNull();
    assertThat(text(field, "label")).isEqualTo("On a model refusal");
    assertThat(text(field, "type")).isEqualTo("Dropdown");
    assertThat(text(field, "group")).isEqualTo("limits");
    assertThat(text(field, "value")).isEqualTo(AgentConnector.ON_MODEL_REFUSAL_INCIDENT);
    Map<String, String> choices = new LinkedHashMap<String, String>();
    for (JsonNode choice : field.get("choices")) {
      choices.put(text(choice, "name"), text(choice, "value"));
    }
    assertThat(choices).containsExactly(
        Map.entry("Incident", AgentConnector.ON_MODEL_REFUSAL_INCIDENT),
        Map.entry("End the turn with the outcome", "outcome"));
    assertThat(text(field, "description"))
        .contains(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED)
        .contains(AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED)
        .contains("${modelRefusalReason}")
        .contains("not asked again in this entry")
        .contains("still finishes, then the sub process ends");
    // Beside On limit, which the modeller reads first.
    List<String> order = new ArrayList<String>(fields(template.get("properties")).keySet());
    assertThat(order.indexOf("camunda:property:" + ON_MODEL_REFUSAL))
        .isEqualTo(order.indexOf("camunda:property:" + AgenticAdHocParseListener.ON_LIMIT) + 1);

    Map<String, JsonNode> outputs = fields(template.get("scopes").get(0).get("properties"));
    JsonNode reason = outputs.get("camunda:outputParameter:${modelRefusalReason}");
    assertThat(reason).as("an output field for the reason").isNotNull();
    assertThat(text(reason, "type")).isEqualTo("String");
    assertThat(text(reason, "value")).as("a default, as the invalid answer's reason has")
        .isEqualTo("agentOutput_refusalReason");
    assertThat(text(reason, "description")).contains("Null in every other turn");
    JsonNode outcome = outputs.get("camunda:outputParameter:${outcome}");
    assertThat(text(outcome, "description"))
        .contains(AgentConnector.ERROR_CODE_RESPONSE_BLOCKED)
        .contains(AgentConnector.ERROR_CODE_CONTEXT_WINDOW_EXCEEDED);

    for (JsonNode changed : Arrays.asList(field, reason, outcome)) {
      assertThat(text(changed, "description").length()).as(text(changed, "label"))
          .isLessThanOrEqualTo(MAX_DESCRIPTION);
    }
  }

  /**
   * The process variables the agent sees (CIB7-2179): the connector's input, as on the AI agent
   * task, in the group with the agent's task; read once at deployment, so no child can widen what
   * its agent is sent. The modeler refuses an empty
   * name before the deployment would.
   */
  @Test
  public void theProcessVariablesAreAnInputThatRefusesAnEmptyName() throws IOException {
    JsonNode field = fields(read(AD_HOC).get("scopes").get(0).get("properties"))
        .get("camunda:inputParameter:" + AgenticAdHocParseListener.CONTEXT_VARIABLES);

    assertThat(text(field, "group")).isEqualTo("input");
    assertThat(text(field, "type")).isEqualTo("String");
    assertThat(field.has("value")).as("none by default").isFalse();
    // As the modeler applies it: JavaScript's RegExp.test, which finds a match anywhere and whose \s
    // is Unicode. Each name can be matched one way only, so a value refused while it is typed, after a
    // comma, costs linear time there; an ambiguous form such as [^,]*X[^,]* is exponential in the
    // number of names and freezes the field.
    Pattern pattern = Pattern.compile(field.get("constraints").get("pattern").get("value").asText(),
        Pattern.UNICODE_CHARACTER_CLASS);
    for (String accepted : Arrays.asList("", " ", "kunde", "kunde, prioritaet",
        " kunde ,prioritaet ", "kunde.name, prioritaet", "kunde, prioritaet")) {
      assertThat(pattern.matcher(accepted).find()).as("'" + accepted + "'").isTrue();
    }
    // A space inside a name is a comma left out, and ${…} or braces an expression or a list: the
    // panel says so before the deployment would (the review pass of 2026-11-02, findings 5 and 7).
    for (String refused : Arrays.asList("kunde,,prioritaet", "kunde,", ",kunde",
        "kunde, , prioritaet", "kunde, ", "kunde name, prioritaet", "${kunde}", "kunde, {a}")) {
      assertThat(pattern.matcher(refused).find()).as("'" + refused + "'").isFalse();
    }
  }

  /**
   * Every process variable the agent sees is required unless the field beside it names it
   * (CIB7-2179); the field says so, with its limits, and that a secret has no place there.
   */
  @Test
  public void theOptionalProcessVariablesAreAnInputBesideThem() throws IOException {
    Map<String, JsonNode> fields = fields(read(AD_HOC).get("scopes").get(0).get("properties"));
    JsonNode seen =
        fields.get("camunda:inputParameter:" + AgenticAdHocParseListener.CONTEXT_VARIABLES);
    JsonNode optional =
        fields.get("camunda:inputParameter:" + AgenticAdHocParseListener.OPTIONAL_CONTEXT_VARIABLES);

    assertThat(optional).as("a field of its own").isNotNull();
    assertThat(text(seen, "label")).isEqualTo("Context variables");
    assertThat(text(optional, "label")).isEqualTo("Optional context variables");
    assertThat(text(optional, "group")).isEqualTo("input");
    assertThat(text(optional, "type")).isEqualTo("String");
    assertThat(optional.has("value")).as("none by default").isFalse();
    assertThat(optional.get("constraints")).as("names as the field it narrows takes them")
        .isEqualTo(seen.get("constraints"));
    assertThat(text(optional, "description")).contains("Empty: every one is required.")
        .contains("one past the limit of all is left out and named");
    // What a process developer asked of the text (the review pass of 2026-11-02): a name, not a
    // path; when to use it instead of ${name}; what fails, and what the operator then sees, null
    // among it; what the agent never sees; where the value is, since the chat log keeps a marker.
    assertThat(text(seen, "description"))
        .contains("the name of a variable, not a path into it")
        .contains("instead of ${name} in Message")
        .contains("with the state of this sub process")
        .contains("up to 4000 characters each and about 20000 in all")
        .contains("Each one is required unless Optional context variables names it")
        .contains("A file, bytes or a Java object reaches the agent by its name and type only,"
            + " never its content")
        .contains("after the job's retries, the sub process gets an incident naming it")
        .contains("if it is not set or null")
        .contains("the value is in the variable's history")
        .contains("Never list tokens or passwords: the values go to the model's and the"
            + " embedding's provider");
    JsonNode message = fields(read(AD_HOC).get("scopes").get(0).get("properties"))
        .get("camunda:inputParameter:message");
    assertThat(text(message, "description")).as("the task points at the field for data")
        .contains("list the variable under Context variables");
  }

  @Test
  public void itLeavesOutWhatTheLoopOwns() throws IOException {
    Map<String, JsonNode> connector = fields(read(AD_HOC).get("scopes").get(0).get("properties"));

    for (String loopOwned : AgenticAdHocParseListener.LOOP_PARAMETERS) {
      assertThat(connector).doesNotContainKey("camunda:inputParameter:" + loopOwned);
    }
    assertThat(connector).doesNotContainKey("camunda:outputParameter:${memoryId}");
  }

  @Test
  public void anEmptyMemoryWindowUsesTheContextualDefault() throws IOException {
    JsonNode window = fields(read(AD_HOC).get("scopes").get(0).get("properties"))
        .get("camunda:inputParameter:chatMemoryMaxMessages");

    assertThat(window.has("value")).isFalse();
    assertThat(text(window, "description"))
        .contains("Default 20")
        .contains("about the last six calls")
        .contains("With 'Continue across entries' an empty value means at least 53")
        .contains("2 * the effective Max model calls per turn + 3 is rejected")
        // the user sees the dropdown's labels, not the values it writes
        .doesNotContain("perEntry")
        .doesNotContain("perActivity");
  }

  /**
   * The Conversation dropdown sends the reader to the field that bounds what is remembered, by
   * the label the modeler shows; what that field holds when left empty is said there, once.
   */
  @Test
  public void theConversationTextNamesTheWindowField() throws IOException {
    JsonNode template = read(AD_HOC);
    JsonNode conversation = fields(template.get("properties"))
        .get("camunda:property:" + AgenticAdHocParseListener.CONVERSATION);
    JsonNode window = fields(template.get("scopes").get(0).get("properties"))
        .get("camunda:inputParameter:chatMemoryMaxMessages");

    assertThat(text(conversation, "description")).contains(text(window, "label"));
  }

  /**
   * With 'Throw a BPMN error' a deployment is refused unless boundary error events catch every
   * limit the scope can reach, each by its code. The On limit text is where the modeller looks for
   * those codes.
   */
  @Test
  public void theOnLimitTextNamesEveryLimitCode() throws IOException {
    JsonNode onLimit = fields(read(AD_HOC).get("properties"))
        .get("camunda:property:" + AgenticAdHocParseListener.ON_LIMIT);

    assertThat(text(onLimit, "description")).contains(AgenticOutcome.LIMITS);
  }

  /**
   * The modeller's instruction is added to the agent's built-in prompt (CIB7-2235) only when the
   * two are combined; without a value the connector replaces it. So the template presets append.
   */
  @Test
  public void theTemplatePresetsAppend() throws IOException {
    JsonNode mode = fields(read(AD_HOC).get("scopes").get(0).get("properties"))
        .get("camunda:inputParameter:instructionMode");

    assertThat(text(mode, "value")).isEqualTo(AgentConnectorConstants.INSTRUCTION_MODE_APPEND);
  }

  /**
   * The texts are read in the modeler by whoever models the process. A ticket key or a release
   * phase tells them nothing there, and it stays behind once the ticket is closed. Every text of
   * the template is read, not only the fields': a group's label, a placeholder and the message of
   * a check are shown as well.
   */
  @Test
  public void noTextNamesATicketOrAReleasePhase() throws IOException {
    List<String> naming = new ArrayList<String>();
    findInTexts(read(AD_HOC), "", Pattern.compile("CIB7-\\d+|\\bMVP\\b"), naming);
    assertThat(naming).as("texts naming a ticket or a release phase").isEmpty();
  }

  /**
   * What reads as a credential in a template's text: an expression that reads a key, token,
   * secret or password ({@code ${apiKey}}, {@code ${azureKey}}, {@code ${authToken}},
   * {@code ${secrets.OPENAI_API_KEY}}), an Authorization or API key header, a bearer or basic
   * credential with a digit or sign in it, or an OpenAI key. Prose such as "bearer
   * authentication" is not one, nor is a setting such as {@code ${maxTokens}}; a credential of
   * letters only, outside a header, is not found either.
   */
  protected static final Pattern CREDENTIAL = Pattern.compile(
      "[$#]\\{[^}]*(?:(?:api|ai|azure|openai|access|auth|secret|private)[_-]?key|secret"
          + "|passw(?:or)?d|(?:auth|access|bearer|api|id|refresh)[_-]?token|credential)[^}]*\\}"
          + "|\"(?:proxy-)?authorization\"\\s*:\\s*\"|\"(?:x-)?api-key\"\\s*:\\s*\""
          + "|\\b(?:bearer|basic)\\s+[\\w.~+/=-]*[\\d.~+/=-][\\w.~+/=-]*"
          + "|\\bsk-",
      Pattern.CASE_INSENSITIVE);

  /**
   * A key read from a process variable is stored in the runtime tables and, at history level audit
   * or full, in the history tables, where Cockpit and the REST API show it after the process has
   * ended; a key written into a field is stored in the BPMN XML of the deployment. So no text of
   * this module's templates may suggest either (see {@link #CREDENTIAL}). The connector takes the
   * server's key when the field is empty. Every template in the folder is read, so a new one is
   * checked as well.
   */
  @Test
  public void noTemplateSuggestsAKeyInAProcessVariableOrInTheModel() throws IOException {
    List<String> templates = templates();
    assertThat(templates).contains(STANDARD, AD_HOC);

    List<String> suggesting = new ArrayList<String>();
    for (String resource : templates) {
      findInTexts(read(resource), resource, CREDENTIAL, suggesting);
    }
    assertThat(suggesting).as("texts suggesting a key in a process variable or in the model")
        .isEmpty();
  }

  /**
   * Every template of this module is named like the other templates CIB seven ships: "CIB seven - "
   * and its own name in title case ("CIB seven - AI Agent"), the name the Modeler's list shows. A
   * word starts with a capital or a digit and may hold digits and hyphens ("OAuth2", "E-Mail").
   * Every template in the module's folder is read, so a new one is checked as well; the templates
   * of the other connector modules are not on this module's classpath.
   */
  @Test
  public void everyTemplateIsNamedLikeTheOtherCibSevenTemplates() throws IOException {
    List<String> templates = templates();
    assertThat(templates).contains(STANDARD, AD_HOC);

    for (String resource : templates) {
      JsonNode template = read(resource);
      assertThat(template.has("name")).as(resource + " has a name").isTrue();
      assertThat(template.get("name").asText()).as(resource)
          .matches("CIB seven - [A-Z0-9][A-Za-z0-9-]*(?: [A-Z0-9][A-Za-z0-9-]*)*");
    }
  }

  /**
   * The AI agent task's Tool classes field tells the reader that on an ad hoc sub process the
   * other template gives the tools; it names that template, so the name must be the current one.
   */
  @Test
  public void theToolClassesTextNamesTheAdHocTemplateByItsName() throws IOException {
    JsonNode toolClasses = fields(read(STANDARD).get("scopes").get(0).get("properties"))
        .get("camunda:inputParameter:toolClasses");

    assertThat(toolClasses).as("the Tool classes field").isNotNull();
    assertThat(text(toolClasses, "description"))
        .contains("\"" + AgenticAdHocParseListener.AD_HOC_TEMPLATE_NAME + "\"");
  }

  @Test
  public void theCredentialCheckFindsKeysAndPassesProse() {
    for (String credential : new String[] { "${apiKey}", "${ apiKey }", "#{apiKey}",
        "${secrets.OPENAI_API_KEY}", "${execution.getVariable('apiKey')}", "${openAiKey}",
        "${pgPassword}", "${authToken}", "{\"Authorization\": \"Bearer token\"}",
        "{\"authorization\":\"x\"}", "Bearer sk-...", "bearer abc123", "Basic dXNlcjpwYXNz=",
        "sk-proj-abc", "${azureKey}", "${azure_api_key}", "{\"api-key\": \"abc\"}",
        "{\"X-API-Key\": \"abc\"}" }) {
      assertThat(CREDENTIAL.matcher(credential).find()).as(credential).isTrue();
    }
    for (String prose : new String[] { "uses Bearer authentication", "a bearer token",
        "basic settings", "the task-specific prompt", "${output}", "${memoryId}",
        "environment variable OPENAI_API_KEY", "{\"X-Request-Source\": \"cibseven\"}",
        "${maxTokens}", "${max_tokens}", "${processDefinitionKey}", "${businessKey}" }) {
      assertThat(CREDENTIAL.matcher(prose).find()).as(prose).isFalse();
    }
  }

  /**
   * The guidance itself is kept, not only the absence of bad examples: every API key field names
   * the server's {@code OPENAI_API_KEY}, warns against a process variable and against the BPMN
   * XML, and has no placeholder to copy; every field for headers says where a token is stored
   * (the BPMN XML, or with the process variable) and that there is no server-side place yet,
   * without forbidding the field: the connector reads these headers only from there.
   */
  @Test
  public void everyCredentialFieldSaysWhereTheKeyGoesAndWhereNot() throws IOException {
    List<String> missing = new ArrayList<String>();
    int apiKeyFields = 0;
    for (String resource : templates()) {
      JsonNode template = read(resource);
      List<JsonNode> all = new ArrayList<JsonNode>();
      template.path("properties").forEach(all::add);
      for (JsonNode scope : template.path("scopes")) {
        scope.path("properties").forEach(all::add);
      }
      for (JsonNode property : all) {
        String name = property.path("binding").path("name").asText();
        String description = text(property, "description");
        String where = resource + " -> " + text(property, "label");
        if (AgentConnector.PARAM_NAME_API_KEY.equals(name)) {
          apiKeyFields++;
          for (String needed : new String[] { "OPENAI_API_KEY", "process variable",
              "history", "BPMN XML" }) {
            if (!description.contains(needed)) {
              missing.add(where + ": no '" + needed + "'");
            }
          }
          if (property.has("placeholder")) {
            missing.add(where + ": a placeholder");
          }
        } else if (AgentConnector.PARAM_NAME_CUSTOM_HEADERS.equals(name)
            || AgentConnector.PARAM_NAME_MCP_SERVERS.equals(name)) {
          for (String needed : new String[] { "BPMN XML", "stored with the variable",
              "no server-side place" }) {
            if (!description.contains(needed)) {
              missing.add(where + ": no '" + needed + "'");
            }
          }
          for (String forbidding : new String[] { "Do not write", "Not for" }) {
            if (description.contains(forbidding)) {
              missing.add(where + ": '" + forbidding + "'");
            }
          }
        }
      }
    }
    assertThat(apiKeyFields).as("API key fields found").isGreaterThanOrEqualTo(3);
    assertThat(missing).as("credential fields without their guidance").isEmpty();
  }

  /** The resource paths of every element template this module ships. */
  protected static List<String> templates() throws IOException {
    URL folder = AdHocElementTemplateTest.class.getResource("/element-templates");
    assertThat(folder).as("the element template folder").isNotNull();
    try (Stream<Path> files = Files.list(Paths.get(folder.toURI()))) {
      return files.map(file -> file.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .sorted()
          .map(name -> "/element-templates/" + name)
          .collect(Collectors.toList());
    } catch (URISyntaxException e) {
      throw new IOException(e);
    }
  }

  /** Adds where {@code pattern} is found in any text under {@code node}, and what it found. */
  protected static void findInTexts(JsonNode node, String path, Pattern pattern,
      List<String> found) {
    if (node.isTextual()) {
      Matcher match = pattern.matcher(node.asText());
      if (match.find()) {
        found.add(path + " -> " + match.group());
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        findInTexts(node.get(i), path + "/" + i, pattern, found);
      }
    } else {
      for (Map.Entry<String, JsonNode> field : node.properties()) {
        findInTexts(field.getValue(), path + "/" + field.getKey(), pattern, found);
      }
    }
  }

  /**
   * A dropdown's text names its choices as the modeler shows them, not by a word of its own: the
   * reader looks for the quoted name in the list.
   */
  @Test
  public void aDropdownsTextQuotesOnlyTheChoicesItShows() throws IOException {
    JsonNode template = read(AD_HOC);
    List<JsonNode> all = new ArrayList<JsonNode>();
    template.get("properties").forEach(all::add);
    template.get("scopes").get(0).get("properties").forEach(all::add);

    List<String> unknown = new ArrayList<String>();
    for (JsonNode property : all) {
      if (!"Dropdown".equals(text(property, "type"))) {
        continue;
      }
      Set<String> shown = new HashSet<String>();
      for (JsonNode choice : property.path("choices")) {
        shown.add(text(choice, "name"));
      }
      Matcher quoted = Pattern.compile("'([^']+)'").matcher(text(property, "description"));
      while (quoted.find()) {
        if (!shown.contains(quoted.group(1))) {
          unknown.add(text(property, "label") + " -> '" + quoted.group(1) + "'");
        }
      }
    }
    assertThat(unknown).as("quoted names that are no choice of their dropdown").isEmpty();
  }

  /**
   * An activity whose Model field is empty runs on the server's default model, so the field
   * stays empty and shows that default, in its placeholder and its text, in both templates: what
   * the modeller sees in an empty field is what runs. The ad hoc template's text also names the
   * minimum for agentic work. A preset value would hide the
   * server's default from every new activity.
   */
  @Test
  public void anEmptyModelFieldShowsTheServersDefaultAndTheMinimumForAgenticWork()
      throws IOException {
    String binding = "camunda:inputParameter:" + AgentConnector.PARAM_NAME_MODEL;
    String fallback = AgentConnectorConstants.DEFAULT_MODEL;
    for (String resource : new String[] { STANDARD, AD_HOC }) {
      JsonNode model = fields(read(resource).get("scopes").get(0).get("properties")).get(binding);
      assertThat(model.has("value")).as(resource + ": no preset model").isFalse();
      assertThat(text(model, "placeholder")).as(resource + ": the placeholder").isEqualTo(fallback);
      assertThat(text(model, "description")).as(resource + ": the text")
          .contains("Empty: the server's default model, " + fallback)
          .contains("the default can be configured")
          .contains("openai/" + fallback);
    }
    JsonNode adHoc = fields(read(AD_HOC).get("scopes").get(0).get("properties")).get(binding);
    assertThat(text(adHoc, "description"))
        .contains("built for agentic tool calling")
        .contains(fallback + " or stronger");
  }

  /** Same label, type and binding as the service task's field; defaults and texts may differ. */
  @Test
  public void everyConnectorFieldIsTheServiceTasksField() throws IOException {
    Map<String, JsonNode> standard = fields(read(STANDARD).get("scopes").get(0).get("properties"));
    Map<String, JsonNode> adHoc = fields(read(AD_HOC).get("scopes").get(0).get("properties"));

    List<String> differing = new ArrayList<String>();
    for (Map.Entry<String, JsonNode> field : adHoc.entrySet()) {
      if (AD_HOC_ONLY.contains(field.getKey())) {
        continue;
      }
      JsonNode same = standard.get(field.getKey());
      if (same == null
          || !text(same, "label").equals(text(field.getValue(), "label"))
          || !text(same, "type").equals(text(field.getValue(), "type"))
          || !same.get("binding").equals(field.getValue().get("binding"))) {
        differing.add(field.getKey());
      }
    }
    assertThat(differing).as("fields of the ad hoc template that the service task's lacks or"
        + " declares otherwise").isEmpty();
  }

  /**
   * A condition names another field of the same template by its id. One that names a field the
   * template does not have is never met: the modeler then hides its field for good and never
   * writes it. That is how the chat memory window went missing once useChatMemory was left out.
   */
  @Test
  public void everyConditionNamesAFieldTheTemplateHas() throws IOException {
    for (String resource : new String[] { STANDARD, AD_HOC }) {
      List<JsonNode> all = new ArrayList<JsonNode>();
      JsonNode template = read(resource);
      template.get("properties").forEach(all::add);
      for (JsonNode scope : template.path("scopes")) {
        scope.get("properties").forEach(all::add);
      }
      Set<String> ids = new HashSet<String>();
      for (JsonNode property : all) {
        if (property.has("id")) {
          ids.add(property.get("id").asText());
        }
      }

      List<String> dangling = new ArrayList<String>();
      for (JsonNode property : all) {
        JsonNode condition = property.path("condition");
        List<JsonNode> simple = new ArrayList<JsonNode>();
        if (condition.has("allMatch")) {
          condition.get("allMatch").forEach(simple::add);
        } else if (condition.has("property")) {
          simple.add(condition);
        }
        for (JsonNode one : simple) {
          if (!ids.contains(one.get("property").asText())) {
            dangling.add(text(property, "label") + " -> " + one.get("property").asText());
          }
        }
      }
      assertThat(dangling).as(resource + ": conditions naming no field of the template").isEmpty();
    }
  }

  /** The fields of a template or scope, keyed by what they write. */
  protected static Map<String, JsonNode> fields(JsonNode properties) {
    Map<String, JsonNode> byBinding = new LinkedHashMap<String, JsonNode>();
    for (JsonNode property : properties) {
      JsonNode binding = property.get("binding");
      String target = binding.has("name") ? binding.get("name").asText()
          : binding.get("source").asText();
      byBinding.put(binding.get("type").asText() + ":" + target, property);
    }
    return byBinding;
  }

  protected static String text(JsonNode node, String field) {
    return node.has(field) ? node.get(field).asText() : "";
  }

  protected static JsonNode read(String resource) throws IOException {
    try (InputStream in = AdHocElementTemplateTest.class.getResourceAsStream(resource)) {
      return new ObjectMapper().readTree(in);
    }
  }
}
