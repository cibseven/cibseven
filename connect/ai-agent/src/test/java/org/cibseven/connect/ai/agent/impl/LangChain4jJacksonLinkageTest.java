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

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;

/**
 * LangChain4j may declare a newer Jackson than the one we ship (version.jackson, as the Spring Boot BOM manages it).
 * What matters is whether its code links against ours: this test reads every class file of the LangChain4j jars on
 * the class path and of the connector, and looks up each Jackson class, field and method they use in the Jackson on
 * the class path, through the supertypes: also a member called on a subclass of a Jackson class, and each attribute
 * and enum constant of a Jackson annotation, which the JVM would drop or refuse only when it is read. It fails
 * naming what is missing, so a LangChain4j update that really needs a newer Jackson is caught here, not as a
 * NoSuchMethodError in a distribution. It does not check whether a member became protected or static, and it cannot
 * see a change of behaviour that keeps the signatures.
 */
public class LangChain4jJacksonLinkageTest {

  private static final String JACKSON = "com/fasterxml/jackson/";
  /** Whose classes may extend a Jackson class; a member called on one is looked up as well. */
  private static final List<String> SCANNED = Arrays.asList("dev/langchain4j/", "org/cibseven/connect/ai/agent/");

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
    assertThat(refs).filteredOn(ref -> ref.contains(" " + JACKSON)).hasSizeGreaterThan(100);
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
    refs.add("attribute com/fasterxml/jackson/annotation/JsonProperty.value Ljava/lang/String;");
    refs.add("attribute com/fasterxml/jackson/annotation/JsonProperty.value I");
    refs.add("attribute com/fasterxml/jackson/annotation/JsonProperty.fromTheFuture I");
    refs.add("method " + MAPPER + ".fromTheFuture ()V");

    assertThat(missing(refs)).containsExactlyInAnyOrder(
        "method com/fasterxml/jackson/databind/ObjectMapper.readTreeFromTheFuture ()V",
        "field com/fasterxml/jackson/core/JsonToken.NOT_A_TOKEN_YET Lcom/fasterxml/jackson/core/JsonToken;",
        "class com/fasterxml/jackson/databind/FutureMapper",
        "field com/fasterxml/jackson/databind/ObjectMapper.serialVersionUID J",
        "attribute com/fasterxml/jackson/annotation/JsonProperty.value I",
        "attribute com/fasterxml/jackson/annotation/JsonProperty.fromTheFuture I",
        "method " + MAPPER + ".fromTheFuture ()V");
  }

  /** What the scan has to see in a class file, wherever it stands. */
  @Test
  public void aMemberOfASubclassAndEveryAnnotationAreRead() throws IOException {
    Set<String> refs = new TreeSet<String>();
    for (Class<?> type : Arrays.asList(Mapper.class, Value.class)) {
      try (InputStream in = type.getResourceAsStream(type.getName().replaceAll(".*\\.", "") + ".class")) {
        refs.addAll(references(in.readAllBytes()));
      }
    }

    assertThat(refs).as("called on the subclass")
        .contains("method " + MAPPER + ".getFactory ()Lcom/fasterxml/jackson/core/JsonFactory;");
    assertThat(refs).as("on a constructor parameter").contains(
        "attribute com/fasterxml/jackson/annotation/JsonProperty.access "
            + "Lcom/fasterxml/jackson/annotation/JsonProperty$Access;",
        "field com/fasterxml/jackson/annotation/JsonProperty$Access.WRITE_ONLY "
            + "Lcom/fasterxml/jackson/annotation/JsonProperty$Access;");
    assertThat(refs).as("inside another annotation")
        .contains("attribute com/fasterxml/jackson/annotation/JsonSubTypes$Type.names [Ljava/lang/String;");
    assertThat(missing(refs)).isEmpty();
  }

  private static final String MAPPER = Mapper.class.getName().replace('.', '/');

  static class Mapper extends com.fasterxml.jackson.databind.ObjectMapper {
    private static final long serialVersionUID = 1L;

    Object factory() {
      return getFactory();
    }
  }

  @JsonSubTypes(@JsonSubTypes.Type(value = Object.class, names = "any"))
  static class Value {
    Value(@JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String secret) {
    }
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
    // jackson-annotations is released once for a minor version: 2.21 goes with 2.21.8
    String annotations = JsonProperty.class.getPackage().getImplementationVersion();
    assertThat(core + ".").as("jackson-annotations").startsWith(annotations + ".");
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

  // ── reading the class files ────────────────────────────────────────────────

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

  /**
   * The references of one class file into Jackson: "class C", "field C.name type", "method C.name descriptor" and,
   * of an annotation, "attribute C.name type". The owner C of a field or method may be a scanned class instead,
   * which counts only when it extends a Jackson class ({@link #present}).
   */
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
        if (owner.startsWith(JACKSON) || SCANNED.stream().anyMatch(owner::startsWith)) {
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
    in.skipBytes(6);   // access flags, this class, superclass
    in.skipBytes(2 * in.readUnsignedShort());   // interfaces
    for (int kind = 0; kind < 2; kind++) {   // fields, then methods
      for (int left = in.readUnsignedShort(); left > 0; left--) {
        in.skipBytes(6);
        attributes(in, pool, refs);
      }
    }
    attributes(in, pool, refs);
    return refs;
  }

  /** The annotations among the attributes of a class, a field or a method. */
  private static void attributes(DataInputStream in, Object[] pool, Set<String> refs) throws IOException {
    for (int left = in.readUnsignedShort(); left > 0; left--) {
      Object name = pool[in.readUnsignedShort()];
      byte[] content = new byte[in.readInt()];
      in.readFully(content);
      DataInputStream attribute = new DataInputStream(new ByteArrayInputStream(content));
      if ("RuntimeVisibleAnnotations".equals(name)) {
        annotations(attribute, pool, refs);
      } else if ("RuntimeVisibleParameterAnnotations".equals(name)) {
        for (int parameters = attribute.readUnsignedByte(); parameters > 0; parameters--) {
          annotations(attribute, pool, refs);
        }
      }
    }
  }

  private static void annotations(DataInputStream in, Object[] pool, Set<String> refs) throws IOException {
    for (int left = in.readUnsignedShort(); left > 0; left--) {
      annotation(in, pool, refs);
    }
  }

  /** Reads one annotation and returns its type. */
  private static String annotation(DataInputStream in, Object[] pool, Set<String> refs) throws IOException {
    String type = (String) pool[in.readUnsignedShort()];
    for (int left = in.readUnsignedShort(); left > 0; left--) {
      Object attribute = pool[in.readUnsignedShort()];
      String value = annotationValue(in, pool, refs);
      if (type.startsWith("L" + JACKSON)) {
        refs.add("attribute " + type.substring(1, type.length() - 1) + "." + attribute + " " + value);
      }
    }
    return type;
  }

  /** Reads the value of an annotation's attribute and returns its type, "[" for an empty array. */
  private static String annotationValue(DataInputStream in, Object[] pool, Set<String> refs) throws IOException {
    char tag = (char) in.readUnsignedByte();
    switch (tag) {
      case 'e':
        String type = (String) pool[in.readUnsignedShort()];
        Object constant = pool[in.readUnsignedShort()];
        if (type.startsWith("L" + JACKSON)) {
          refs.add("field " + type.substring(1, type.length() - 1) + "." + constant + " " + type);
        }
        return type;
      case '@':
        return annotation(in, pool, refs);
      case '[':
        String element = "";
        for (int left = in.readUnsignedShort(); left > 0; left--) {
          element = annotationValue(in, pool, refs);
        }
        return "[" + element;
      default:
        in.skipBytes(2);   // a constant or a class, which the constant pool shows
        return tag == 's' ? "Ljava/lang/String;" : tag == 'c' ? "Ljava/lang/Class;" : String.valueOf(tag);
    }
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
    String type = dot < 0 ? member : member.substring(0, dot);
    Class<?> owner = load(type);
    if (!type.startsWith(JACKSON) && (owner == null || !extendsJackson(owner))) {
      return true;   // not Jackson's concern, or a class that needs an optional library that is not here
    }
    if (owner == null || dot < 0) {
      return owner != null;
    }
    String name = member.substring(dot + 1);
    if (parts[0].equals("attribute")) {
      return Arrays.stream(owner.getDeclaredMethods()).anyMatch(method -> method.getName().equals(name)
          && (parts[2].equals("[") ? method.getReturnType().isArray()
              : descriptor(method.getReturnType()).equals(parts[2])));
    }
    return parts[0].equals("field") ? hasField(owner, name, parts[2]) : hasMethod(owner, name, parts[2]);
  }

  /**
   * The class, or null when it or a supertype is not here. Any other LinkageError goes on and fails the test: a class
   * that extends what the shipped Jackson has as final cannot be loaded either, and that is what this test is for.
   */
  private static Class<?> load(String internalName) {
    try {
      return Class.forName(internalName.replace('/', '.'), false, LangChain4jJacksonLinkageTest.class.getClassLoader());
    } catch (ClassNotFoundException | NoClassDefFoundError e) {
      return null;
    }
  }

  private static boolean extendsJackson(Class<?> type) {
    return hierarchy(type).stream().anyMatch(c -> c.getName().startsWith(JACKSON.replace('/', '.')));
  }

  private static boolean hasField(Class<?> type, String name, String descriptor) {
    for (Class<?> c : hierarchy(type)) {
      for (Field field : c.getDeclaredFields()) {
        if (field.getName().equals(name) && descriptor(field.getType()).equals(descriptor)
            && visible(c, field.getModifiers())) {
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
            && visible(type, constructor.getModifiers())) {
          return true;
        }
      }
      return false;
    }
    for (Class<?> c : hierarchy(type)) {
      for (Method method : c.getDeclaredMethods()) {
        if (method.getName().equals(name)
            && descriptor(method.getParameterTypes(), method.getReturnType()).equals(descriptor)
            && visible(c, method.getModifiers())) {
          return true;
        }
      }
    }
    return false;
  }

  /** Code outside Jackson reaches a public member, or a protected one from a subclass; its own members are its own. */
  private static boolean visible(Class<?> owner, int modifiers) {
    return !owner.getName().startsWith(JACKSON.replace('/', '.'))
        || java.lang.reflect.Modifier.isPublic(modifiers) || java.lang.reflect.Modifier.isProtected(modifiers);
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
