# Adding the API

How to add the NavAuth API to your Velocity plugin. These docs are for NavAuth
`%NAVAUTH_VERSION%`, the version used in the examples below. Next: [Events](./events.md) and
[Holding players before login](./pre-auth-hold.md).

## Adding the Dependency

Include the NavAuth API in your Maven or Gradle build files.

### Maven
You need to update your .m2/settings.xml file. Please check [GitHub Maven registry](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-apache-maven-registry) page for more info.

```xml
<repository>
  <id>github</id>
  <url>https://maven.pkg.github.com/Navio1430/NavAuth</url>
  <snapshots>
    <enabled>true</enabled>
  </snapshots>
</repository>
```
```xml
<dependency>
  <groupId>pl.spcode.navauth</groupId>
  <artifactId>navauth-api</artifactId>
  <version>%NAVAUTH_VERSION%</version>
</dependency>
```

### Gradle
You need to update your .gradle/gradle.properties file. Please check [GitHub Gradle registry](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry) page for more info.

#### Gradle (Groovy)
```groovy
repositories {
  maven {
    url = uri("https://maven.pkg.github.com/Navio1430/NavAuth")
    credentials {
      username = project.findProperty("gpr.user") ?: System.getenv("USERNAME")
      password = project.findProperty("gpr.key") ?: System.getenv("TOKEN")
    }
  }
}

dependencies {
  compileOnly 'pl.spcode.navauth:navauth-api:%NAVAUTH_VERSION%'
}
```

#### Gradle (Kotlin DSL)
```kotlin
repositories {
  maven {
    url = uri("https://maven.pkg.github.com/Navio1430/NavAuth")
    credentials {
      username = project.findProperty("gpr.user") as String? ?: System.getenv("USERNAME")
      password = project.findProperty("gpr.key") as String? ?: System.getenv("TOKEN")
    }
  }
}

dependencies {
  compileOnly("pl.spcode.navauth:navauth-api:%NAVAUTH_VERSION%")
}
```

## Velocity Plugin Dependency

Declare NavAuth as a plugin dependency in your main class using the `@Plugin` annotation.

```java
@Plugin(
    id = "navauthexamples",
    name = "NavAuthExamples",
    // ...
    dependencies = {@Dependency(id = "navauth")})
public class Main implements NavAuthEventListener {
  // ...
}
```
