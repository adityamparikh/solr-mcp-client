/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.solr.mcp.client;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.enofex.taikai.Taikai;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.springframework.modulith.core.ApplicationModules;

/**
 * Executable architecture and convention rules. AGENTS.md explains the rules; this test is what
 * enforces them, for people and coding agents alike.
 *
 * <p>If a rule fails, fix the code. Do not delete, disable or loosen a rule to get a green build; if
 * a rule is wrong for a real case, say so in review and change it on purpose.
 *
 * <p>Ordered first (see {@code junit-platform.properties}) so a structural mistake is reported before
 * the behavioural suite runs.
 *
 * <p>Pure bytecode analysis (ArchUnit): no Spring context starts. Disabled in the native test binary
 * because classpath scanning does not work under GraalVM's closed world.
 */
@Order(1)
@DisabledInNativeImage
class ArchitectureTest {

    private static final String BASE_PACKAGE = "org.apache.solr.mcp.client";

    /** Each direct sub-package is a module: no cycles, no use of another module's internals. */
    @Test
    void modulesHaveNoCyclesAndKeepTheirInternals() {
        ApplicationModules.of(SolrMcpClientApplication.class).verify();
    }

    @Test
    void codeFollowsJavaSpringAndTestConventions() {
        Taikai.builder()
                .namespace(BASE_PACKAGE)
                .java(java -> java.noUsageOfSystemOutOrErr()
                        .methodsShouldNotDeclareGenericExceptions()
                        .utilityClassesShouldBeFinalAndHavePrivateConstructor()
                        .imports(imports -> imports.shouldHaveNoCycles())
                        .naming(naming -> naming.classesShouldNotMatch(".*Impl").interfacesShouldNotHavePrefixI()))
                .spring(spring -> spring.noAutowiredFields()
                        .noInjectionIntoStaticFields()
                        .boot(boot -> boot.applicationClassShouldResideInPackage(BASE_PACKAGE))
                        .configurations(configurations -> configurations.namesShouldEndWithConfiguration())
                        .controllers(controllers -> controllers
                                .shouldBeAnnotatedWithRestController()
                                .namesShouldEndWithController()
                                .shouldNotDependOnOtherControllers()))
                // A disabled test is a gate that has been switched off; see AGENTS.md.
                .test(test -> test.junit(junit ->
                        junit.classesShouldNotBeAnnotatedWithDisabled().methodsShouldNotBeAnnotatedWithDisabled()))
                .build()
                .checkAll();
    }

    /**
     * {@code @ConditionalOnBean} in application configuration is evaluated before auto-configurations
     * register their beans, so it silently never matches. Three defects came from exactly that.
     */
    @Test
    void applicationConfigurationNeverUsesConditionalOnBean() {
        noClasses()
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("org.springframework.boot.autoconfigure.condition.ConditionalOnBean")
                .because("it is evaluated before auto-configurations register their beans and never matches")
                .check(productionClasses());
    }

    /** Provider names belong in the build file and application.yml, never in code. */
    @Test
    void applicationCodeStaysModelAgnostic() {
        noClasses()
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.ai.openai..", "org.springframework.ai.anthropic..")
                .because("switching the model provider must only touch the starter dependency and its properties")
                .check(productionClasses());
    }

    /** The assistant is the transport-independent seam; transports depend on it, never the reverse. */
    @Test
    void assistantDoesNotDependOnTransports() {
        noClasses()
                .that()
                .resideInAPackage(BASE_PACKAGE + ".assistant..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(BASE_PACKAGE + ".web..", BASE_PACKAGE + ".cli..")
                .check(productionClasses());
    }

    private static JavaClasses productionClasses() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(BASE_PACKAGE);
    }
}
