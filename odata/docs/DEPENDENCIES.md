# Dependency and licensing inventory

| Component | Version | License or inventory source |
| --- | --- | --- |
| Trino image and provided SPI | 484 | [Apache License 2.0](https://github.com/trinodb/trino/blob/484/LICENSE) |
| Eclipse Temurin JDK | Java 25 build image | [OpenJDK GPLv2 with Classpath Exception](https://adoptium.net/docs/faq/) |
| Java standard HTTP, XML and concurrency libraries | Java 25 | Distributed with the selected JDK. |
| Jackson core, databind, YAML and Blackbird | 2.22.3 BOM, annotations 2.22 | [Apache License 2.0](https://github.com/FasterXML/jackson) |
| SnakeYAML, resolved by Jackson YAML | 2.5 | [Apache License 2.0](https://bitbucket.org/snakeyaml/snakeyaml/src/master/LICENSE.txt) |
| Maven build tooling | 3.9.11, lifecycle plugins pinned in POM | [Apache License 2.0](https://maven.apache.org/ref/3.9.11/maven-embedder/project-info.html) |
| JUnit Jupiter, test scope | 5.14.3 | [Eclipse Public License 2.0](https://github.com/junit-team/junit-framework/blob/HEAD/LICENSE.md) |
| Python fixture image | 3.14.3 Alpine | [Python Software Foundation License](https://docs.python.org/3/license.html) plus Alpine distribution packages. |
| PostgreSQL fixture image | 17.10 | [PostgreSQL License](https://www.postgresql.org/about/licence/) plus image OS packages. |

Use `mvn -B -f odata/pom.xml dependency:tree` and the files under `odata/connector/target/plugin/` to inventory resolved Java packages. The Trino image supplies the SPI, JDBC driver, PostgreSQL connector and Trino's own runtime libraries. Image digests in the build and Compose files identify the base artifacts for the recipient's SBOM and license scanning. This repository does not declare a source distribution license. Confirm distribution rights before external redistribution.
