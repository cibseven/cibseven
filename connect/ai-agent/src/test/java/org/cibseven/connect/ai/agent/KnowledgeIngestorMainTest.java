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
package org.cibseven.connect.ai.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

/**
 * Coverage tests for the {@link KnowledgeIngestor} CLI entry point.
 *
 * <p>The full {@code main} flow loads a real PDF and connects to pgvector, so
 * these tests focus on the parts that can be exercised in isolation: the
 * private {@code parseArgs} and {@code require} helpers, reached via
 * reflection. The {@code System.exit(1)} branch inside {@code require} is not
 * driven from a test — on the Java 17 baseline used here, intercepting
 * {@code System.exit} requires setting the JVM property
 * {@code -Djava.security.manager=allow}, which the surefire configuration
 * inherited from the connect parent POM does not enable.
 */
public class KnowledgeIngestorMainTest {

  // ── parseArgs ────────────────────────────────────────────────────────────

  @Test
  public void parseArgsShouldReturnEmptyMapForNoArguments() throws Exception {
    Map<String, String> map = invokeParseArgs(new String[] {});
    assertThat(map).isEmpty();
  }

  @Test
  public void parseArgsShouldPairFlagsWithFollowingValues() throws Exception {
    Map<String, String> map = invokeParseArgs(new String[] {
        "--file", "knowledge.pdf",
        "--pgHost", "db.example.test",
        "--pgUser", "u",
        "--pgPassword", "p"
    });
    assertThat(map)
        .containsEntry("--file", "knowledge.pdf")
        .containsEntry("--pgHost", "db.example.test")
        .containsEntry("--pgUser", "u")
        .containsEntry("--pgPassword", "p");
  }

  @Test
  public void parseArgsShouldIgnoreTrailingUnpairedArg() throws Exception {
    // The loop condition is `i < args.length - 1`, so a dangling final token is dropped.
    Map<String, String> map = invokeParseArgs(new String[] {"--file", "x.pdf", "--orphan"});
    assertThat(map).containsExactly(Map.entry("--file", "x.pdf"));
  }

  @Test
  public void parseArgsShouldKeepLastValueForRepeatedFlag() throws Exception {
    Map<String, String> map = invokeParseArgs(new String[] {
        "--file", "first.pdf",
        "--file", "second.pdf"
    });
    assertThat(map).containsEntry("--file", "second.pdf");
  }

  // ── require ──────────────────────────────────────────────────────────────

  @Test
  public void requireShouldReturnValueWhenPresent() throws Exception {
    Map<String, String> args = Map.of("--file", "knowledge.pdf");
    Object value = invokeRequire(args, "--file");
    assertThat(value).isEqualTo("knowledge.pdf");
  }

  // ── pdfParser ────────────────────────────────────────────────────────────

  /** LangChain4j's own limit is 100,000 characters a page. */
  @Test
  public void aPageOfAnyLengthIsRead() throws IOException {
    String text = KnowledgeIngestor.pdfParser()
        .parse(new ByteArrayInputStream(pdf(1, 1_200))).text();

    assertThat(text).hasSizeGreaterThan(120_000).startsWith("line 0 ").contains("line 1199 ");
  }

  /** LangChain4j's own limit is 10,000,000 characters in all. */
  @Test
  public void aDocumentOfAnyLengthIsRead() throws IOException {
    String text = KnowledgeIngestor.pdfParser()
        .parse(new ByteArrayInputStream(pdf(101, 1_000))).text();

    assertThat(text.length()).isGreaterThan(10_000_000);
  }

  /** A PDF that shows one page so many times, with that many lines of 100 characters on it. */
  private static byte[] pdf(int pages, int lines) throws IOException {
    try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      PDPage page = new PDPage(new PDRectangle(700, lines * 6 + 100));
      pdf.addPage(page);
      try (PDPageContentStream content = new PDPageContentStream(pdf, page)) {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.COURIER), 5);
        content.setLeading(6);
        content.newLineAtOffset(20, lines * 6 + 50);
        for (int i = 0; i < lines; i++) {
          content.showText(("line " + i + " " + "x".repeat(100)).substring(0, 100));
          content.newLine();
        }
        content.endText();
      }
      for (int i = 1; i < pages; i++) {
        pdf.importPage(page);
      }
      pdf.save(out);
      return out.toByteArray();
    }
  }

  // ── Reflection helpers ───────────────────────────────────────────────────

  @SuppressWarnings("unchecked")
  private static Map<String, String> invokeParseArgs(String[] args) throws Exception {
    Method m = KnowledgeIngestor.class.getDeclaredMethod("parseArgs", String[].class);
    m.setAccessible(true);
    try {
      return (Map<String, String>) m.invoke(null, (Object) args);
    } catch (InvocationTargetException ite) {
      throw (Exception) ite.getCause();
    }
  }

  private static Object invokeRequire(Map<String, String> params, String key) throws Exception {
    Method m = KnowledgeIngestor.class.getDeclaredMethod("require", Map.class, String.class);
    m.setAccessible(true);
    try {
      return m.invoke(null, params, key);
    } catch (InvocationTargetException ite) {
      throw (Exception) ite.getCause();
    }
  }

}
