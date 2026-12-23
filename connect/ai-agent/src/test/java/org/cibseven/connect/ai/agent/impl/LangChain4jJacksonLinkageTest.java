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

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * LangChain4j may declare a newer Jackson than the one we ship (version.jackson, as the Spring Boot BOM manages it).
 * What matters is whether its code links against ours: this test reads the constant pool of every class of the
 * LangChain4j jars on the class path and of the connector, and looks up each Jackson class, field and method they
 * use in the Jackson on the class path, through the supertypes. It fails naming what is missing, so a LangChain4j
 * update that really needs a newer Jackson is caught here, not as a NoSuchMethodError in a distribution. It cannot
 * see a change of behaviour that keeps the signatures.
 */
public class LangChain4jJacksonLinkageTest {

  private static final String JACKSON = "com/fasterxml/jackson/";

  @Test
  public void langChain4jUsesOnlyWhatTheShippedJacksonHas() throws IOException {
    List<Path> jars = langChain4jJars();
    Set<String> refs = new TreeSet<String>();
    for (Path jar : jars) {
      refs.addAll(referencesIn(jar));
    }
    Path connector = Paths.get(locationOf(AgentConnectorImpl.class));
    refs.addAll(referencesIn(connector));

    assertThat(jars).extracting(jar -> jar.getFileName().toString())
        .anyMatch(name -> name.startsWith("langchain4j-core-"))
        .anyMatch(name -> name.startsWith("langchain4j-open-ai-"))
        .anyMatch(name -> name.startsWith("langchain4j-mcp-"));
    // a floor well below the real count, so that a class path read wrongly cannot pass
    assertThat(refs).hasSizeGreaterThan(100);
    assertThat(missing(refs)).as("Jackson members LangChain4j or the connector use that the shipped Jackson lacks")
        .isEmpty();
  }

  /** The check finds what is missing: a made-up method is reported, a real one is not. */
  @Test
  public void aMemberTheShippedJacksonLacksIsReported() {
    Set<String> refs = new TreeSet<String>();
    refs.add("method com/fasterxml/jackson/databind/ObjectMapper.readTree (Ljava/lang/String;)"
        + "Lcom/fasterxml/jackson/databind/JsonNode;");
    refs.add("method com/fasterxml/jackson/annotation/JsonTypeInfo$Id.name ()Ljava/lang/String;");
    refs.add("method com/fasterxml/jackson/databind/ObjectMapper.readTreeFromTheFuture ()V");
    refs.add("field com/fasterxml/jackson/core/JsonToken.NOT_A_TOKEN_YET Lcom/fasterxml/jackson/core/JsonToken;");
    refs.add("class com/fasterxml/jackson/databind/FutureMapper");
    refs.add("field com/fasterxml/jackson/databind/ObjectMapper.serialVersionUID J");

    assertThat(missing(refs)).containsExactlyInAnyOrder(
        "method com/fasterxml/jackson/databind/ObjectMapper.readTreeFromTheFuture ()V",
        "field com/fasterxml/jackson/core/JsonToken.NOT_A_TOKEN_YET Lcom/fasterxml/jackson/core/JsonToken;",
        "class com/fasterxml/jackson/databind/FutureMapper",
        "field com/fasterxml/jackson/databind/ObjectMapper.serialVersionUID J");
  }

  /** The Jackson on the class path is the one the distributions ship, not one LangChain4j pulls in. */
  @Test
  public void theJacksonOnTheClassPathIsTheShippedOne() {
    String core = com.fasterxml.jackson.core.json.PackageVersion.VERSION.toString();
    String databind = com.fasterxml.jackson.databind.cfg.PackageVersion.VERSION.toString();
    assertThat(databind).as("jackson-databind").isEqualTo(core);
    String shipped = System.getProperty("version.jackson");
    if (shipped != null) {   // set by the module's surefire configuration
      assertThat(core).as("jackson-core on the test class path").isEqualTo(shipped);
    }
  }

  /**
   * A Jackson annotation whose enum constant the shipped Jackson lacks fails only when it is read:
   * read every Jackson annotation on the LangChain4j classes, with all its values.
   */
  @Test
  public void everyJacksonAnnotationOfLangChain4jReadsBack() throws IOException {
    List<String> broken = new ArrayList<String>();
    int loaded = 0;
    for (Path jar : langChain4jJars()) {
      try (JarFile file = new JarFile(jar.toFile())) {
        for (Enumeration<JarEntry> entries = file.entries(); entries.hasMoreElements();) {
          String name = entries.nextElement().getName();
          if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("-info.class")) {
            continue;
          }
          Class<?> type = load(name.substring(0, name.length() - ".class".length()));
          if (type == null) {
            continue;   // needs an optional library that is not here
          }
          loaded++;
          try {
            List<java.lang.reflect.AnnotatedElement> elements = new ArrayList<java.lang.reflect.AnnotatedElement>();
            elements.add(type);
            elements.addAll(Arrays.asList(type.getDeclaredFields()));
            elements.addAll(Arrays.asList(type.getDeclaredMethods()));
            elements.addAll(Arrays.asList(type.getDeclaredConstructors()));
            for (java.lang.reflect.AnnotatedElement element : elements) {
              for (java.lang.annotation.Annotation annotation : element.getDeclaredAnnotations()) {
                if (annotation.annotationType().getName().startsWith("com.fasterxml.jackson.")) {
                  for (Method member : annotation.annotationType().getDeclaredMethods()) {
                    member.invoke(annotation);
                  }
                }
              }
            }
          } catch (java.lang.reflect.InvocationTargetException e) {
            broken.add(type.getName() + ": " + e.getCause());
          } catch (LinkageError | RuntimeException e) {
            // a member that needs an absent optional library: not Jackson's concern
          } catch (IllegalAccessException e) {
            broken.add(type.getName() + ": " + e);
          }
        }
      }
    }
    assertThat(loaded).as("LangChain4j classes loaded").isGreaterThan(500);
    assertThat(broken).as("Jackson annotations that do not read back").isEmpty();
  }

  // ── the class path ─────────────────────────────────────────────────────────

  /** The jars of dev.langchain4j as Maven put them on the test class path (found through their manifests). */
  private static List<Path> langChain4jJars() throws IOException {
    Set<String> seen = new TreeSet<String>();
    List<Path> jars = new ArrayList<Path>();
    Enumeration<URL> manifests = LangChain4jJacksonLinkageTest.class.getClassLoader()
        .getResources("META-INF/MANIFEST.MF");
    while (manifests.hasMoreElements()) {
      String url = manifests.nextElement().toString();
      if (!url.startsWith("jar:file:") || !url.contains("/dev/langchain4j/")) {
        continue;
      }
      String file = url.substring("jar:".length(), url.indexOf("!/"));
      if (seen.add(file)) {
        jars.add(Paths.get(java.net.URI.create(file)));   // a + in a path stays a +
      }
    }
    return jars;
  }

  private static String locationOf(Class<?> type) {
    try {
      return Paths.get(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  // ── reading the constant pools ─────────────────────────────────────────────

  private static Set<String> referencesIn(Path where) throws IOException {
    Set<String> refs = new TreeSet<String>();
    if (Files.isDirectory(where)) {
      try (Stream<Path> files = Files.walk(where)) {
        for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".class"))::iterator) {
          refs.addAll(references(Files.readAllBytes(file)));
        }
      }
      return refs;
    }
    try (JarFile jar = new JarFile(where.toFile())) {
      Enumeration<JarEntry> entries = jar.entries();
      while (entries.hasMoreElements()) {
        JarEntry entry = entries.nextElement();
        String name = entry.getName();
        if (name.endsWith(".class") && loaded(name) && !name.endsWith("module-info.class")) {
          try (InputStream in = jar.getInputStream(entry)) {
            refs.addAll(references(in.readAllBytes()));
          }
        }
      }
    }
    return refs;
  }

  /** A class the JVM loads: outside META-INF, or a multi-release class up to the running Java version. */
  private static boolean loaded(String entry) {
    if (!entry.startsWith("META-INF/")) {
      return true;
    }
    if (!entry.startsWith("META-INF/versions/")) {
      return false;
    }
    String version = entry.substring("META-INF/versions/".length(), entry.indexOf('/', "META-INF/versions/".length()));
    try {
      return Integer.parseInt(version) <= Runtime.version().feature();
    } catch (NumberFormatException e) {
      return false;
    }
  }

  /** The references of one class file into Jackson: "class C", "field C.name type", "method C.name descriptor". */
  static Set<String> references(byte[] classFile) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(classFile));
    in.skipBytes(8);
    int count = in.readUnsignedShort();
    Object[] pool = new Object[count];
    int[][] links = new int[count][];
    int[] tags = new int[count];
    for (int i = 1; i < count; i++) {
      int tag = in.readUnsignedByte();
      tags[i] = tag;
      switch (tag) {
        case 1: pool[i] = in.readUTF(); break;
        case 3: case 4: in.skipBytes(4); break;
        case 5: case 6: in.skipBytes(8); i++; break;
        case 7: case 8: case 16: case 19: case 20: links[i] = new int[] {in.readUnsignedShort()}; break;
        case 9: case 10: case 11: case 12: case 17: case 18:
          links[i] = new int[] {in.readUnsignedShort(), in.readUnsignedShort()};
          break;
        case 15: in.skipBytes(3); break;
        default: throw new IOException("unknown constant pool tag " + tag);
      }
    }
    Set<String> refs = new TreeSet<String>();
    for (int i = 1; i < count; i++) {
      if (tags[i] == 9 || tags[i] == 10 || tags[i] == 11) {
        String owner = (String) pool[links[links[i][0]][0]];
        int[] nameAndType = links[links[i][1]];
        if (owner.startsWith(JACKSON)) {
          refs.add((tags[i] == 9 ? "field " : "method ") + owner + "." + pool[nameAndType[0]] + " "
              + pool[nameAndType[1]]);
        }
      } else if (tags[i] == 1) {
        String text = (String) pool[i];
        for (int start = text.indexOf("L" + JACKSON); start >= 0; start = text.indexOf("L" + JACKSON, start + 1)) {
          int end = text.indexOf(';', start);
          int generic = text.indexOf('<', start);
          if (end < 0) {
            break;
          }
          refs.add("class " + text.substring(start + 1, generic >= 0 && generic < end ? generic : end));
        }
      } else if (tags[i] == 7) {
        String name = (String) pool[links[i][0]];
        if (name.startsWith(JACKSON)) {
          refs.add("class " + name);
        }
      }
    }
    return refs;
  }

  // ── looking them up in the shipped Jackson ─────────────────────────────────

  private static Set<String> missing(Set<String> refs) {
    Set<String> missing = new TreeSet<String>();
    for (String ref : refs) {
      if (!present(ref)) {
        missing.add(ref);
      }
    }
    return missing;
  }

  private static boolean present(String ref) {
    String[] parts = ref.split(" ");
    String member = parts[1];
    int dot = parts[0].equals("class") ? -1 : member.lastIndexOf('.');
    Class<?> owner = load(dot < 0 ? member : member.substring(0, dot));
    if (owner == null || dot < 0) {
      return owner != null;
    }
    String name = member.substring(dot + 1);
    return parts[0].equals("field") ? hasField(owner, name, parts[2]) : hasMethod(owner, name, parts[2]);
  }

  private static Class<?> load(String internalName) {
    try {
      return Class.forName(internalName.replace('/', '.'), false, LangChain4jJacksonLinkageTest.class.getClassLoader());
    } catch (ClassNotFoundException | LinkageError e) {
      return null;
    }
  }

  private static boolean hasField(Class<?> type, String name, String descriptor) {
    for (Class<?> c : hierarchy(type)) {
      for (Field field : c.getDeclaredFields()) {
        if (field.getName().equals(name) && descriptor(field.getType()).equals(descriptor)
            && visible(field.getModifiers())) {
          return true;
        }
      }
    }
    return false;
  }

  private static boolean hasMethod(Class<?> type, String name, String descriptor) {
    if (name.equals("<init>")) {
      for (Constructor<?> constructor : type.getDeclaredConstructors()) {
        if (descriptor(constructor.getParameterTypes(), void.class).equals(descriptor)
            && visible(constructor.getModifiers())) {
          return true;
        }
      }
      return false;
    }
    for (Class<?> c : hierarchy(type)) {
      for (Method method : c.getDeclaredMethods()) {
        if (method.getName().equals(name)
            && descriptor(method.getParameterTypes(), method.getReturnType()).equals(descriptor)
            && visible(method.getModifiers())) {
          return true;
        }
      }
    }
    return false;
  }

  /** Code outside Jackson reaches a public member, or a protected one from a subclass. */
  private static boolean visible(int modifiers) {
    return java.lang.reflect.Modifier.isPublic(modifiers) || java.lang.reflect.Modifier.isProtected(modifiers);
  }

  private static List<Class<?>> hierarchy(Class<?> type) {
    List<Class<?>> all = new ArrayList<Class<?>>();
    collect(type, all);
    all.add(Object.class);
    return all;
  }

  private static void collect(Class<?> type, List<Class<?>> all) {
    if (type == null || all.contains(type)) {
      return;
    }
    all.add(type);
    collect(type.getSuperclass(), all);
    for (Class<?> parent : type.getInterfaces()) {
      collect(parent, all);
    }
  }

  private static String descriptor(Class<?>[] parameters, Class<?> result) {
    StringBuilder text = new StringBuilder("(");
    for (Class<?> parameter : parameters) {
      text.append(descriptor(parameter));
    }
    return text.append(')').append(descriptor(result)).toString();
  }

  private static String descriptor(Class<?> type) {
    if (type.isArray()) {
      return type.getName().replace('.', '/');
    }
    if (type.isPrimitive()) {
      return type == void.class ? "V" : type == boolean.class ? "Z" : type == byte.class ? "B"
          : type == char.class ? "C" : type == short.class ? "S" : type == int.class ? "I"
          : type == long.class ? "J" : type == float.class ? "F" : "D";
    }
    return "L" + type.getName().replace('.', '/') + ";";
  }
}
