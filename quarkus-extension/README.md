# CIB seven Engine Quarkus Extensions

[![Maven Central](https://img.shields.io/maven-central/v/org.cibseven.bpm.quarkus/cibseven-bpm-quarkus-engine
)](https://mvnrepository.com/artifact/org.cibseven.bpm.quarkus/cibseven-bpm-quarkus-engine) [![cibseven manual latest](https://img.shields.io/badge/manual-latest-brown.svg)](https://docs.cibseven.org/manual/latest/user-guide/quarkus-integration/)

This sub-project provides CIB seven Engine Quarkus Extensions that allow you to add behavior to your Quarkus 
application by adding dependencies to the classpath.

You can find the documentation on the CIB seven Engine Quarkus Extensions 
[here](https://docs.cibseven.org/manual/latest/user-guide/quarkus-integration/).

We also provide some useful examples at our 
[cibseven-quarkus-examples](https://github.com/cibseven/cibseven-quarkus-examples) repository.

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

To configure a CIB seven Engine Quarkus extension, you can use an `application.properties` file. It
can look like the following:

```properties
# process engine configuration
quarkus.cibseven.generic-config.cmmn-enabled=false
quarkus.cibseven.generic-config.dmn-enabled=false
quarkus.cibseven.generic-config.history=none

# job executor configuration
quarkus.cibseven.job-executor.thread-pool.max-pool-size=12
quarkus.cibseven.job-executor.thread-pool.queue-size=5
quarkus.cibseven.job-executor.generic-config.max-jobs-per-acquisition=5
quarkus.cibseven.job-executor.generic-config.lock-time-in-millis=500000
quarkus.cibseven.job-executor.generic-config.wait-time-in-millis=7000
quarkus.cibseven.job-executor.generic-config.max-wait=65000
quarkus.cibseven.job-executor.generic-config.backoff-time-in-millis=5

# custom data source configuration and selection
quarkus.datasource.my-datasource.db-kind=h2
quarkus.datasource.my-datasource.username=camunda
quarkus.datasource.my-datasource.password=camunda
quarkus.datasource.my-datasource.jdbc.url=jdbc:h2:mem:camunda;TRACE_LEVEL_FILE=0;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=10000
quarkus.cibseven.datasource=my-datasource
```

### Local Build

#### Executing the Tests
```mvn clean install -Pquarkus-tests```


---------
#### Quarkus and JUEL bytecode incompatibilities

**Context**: JUEL was built with a different Java version. Quarkus won't pick up new build changes. For more information, see the upstream Camunda 7 issue camunda/camunda-bpm-platform#3419 ([comment](https://github.com/camunda/camunda-bpm-platform/issues/3419#issuecomment-1720916174))

**Solution**: If you notice juel exceptions like below, delete `/juel/target` folder and run the Quarkus build again.

<details>

<summary>Stacktrace</summary>

```java
Caused by: java.lang.VerifyError: Bad type on operand stack
Exception Details:
Location:
org/cibseven/bpm/engine/impl/el/JuelExpressionManager.<init>(Ljava/util/Map;)V @28: putfield
Reason:
Type 'org/cibseven/bpm/impl/juel/ExpressionFactoryImpl' (current frame, stack[1]) is not assignable to 'org/cibseven/bpm/impl/juel/jakarta/el/ExpressionFactory'
Current Frame:
bci: @28
flags: { }
locals: { 'org/cibseven/bpm/engine/impl/el/JuelExpressionManager', 'java/util/Map' }
stack: { 'org/cibseven/bpm/engine/impl/el/JuelExpressionManager', 'org/cibseven/bpm/impl/juel/ExpressionFactoryImpl' }
Bytecode:
0000000: 2ab7 0007 2abb 000c 59b7 000e b500 0f2a
0000010: 03b5 0013 2abb 0017 59b7 0019 b500 1a2a
0000020: 2bb5 001e b1```
</details>
