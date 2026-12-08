# CIB seven Engine Quarkus Extension

You can add the CIB seven Engine Quarkus Extension into your Quarkus application by adding
the following dependency into your `pom.xml` file.

```xml
<dependency>
  <groupId>org.cibseven.bpm.quarkus</groupId>
  <artifactId>cibseven-bpm-quarkus-engine</artifactId>
  <version>${version.cibseven}</version><!-- place CIB seven version here -->
</dependency>
```

Quarkus adds the matching `cibseven-bpm-quarkus-engine-deployment` artifact to the build
automatically. If you import the CIB seven BOM (`org.cibseven.bpm:cibseven-bom`) in the
`<dependencyManagement>` section of your `pom.xml`, you can omit the `<version>` element:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.cibseven.bpm</groupId>
      <artifactId>cibseven-bom</artifactId>
      <version>${version.cibseven}</version><!-- place CIB seven version here -->
      <scope>import</scope>
      <type>pom</type>
    </dependency>
  </dependencies>
</dependencyManagement>
```
