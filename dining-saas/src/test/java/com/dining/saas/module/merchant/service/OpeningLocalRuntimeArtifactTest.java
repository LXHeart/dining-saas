package com.dining.saas.module.merchant.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dining.saas.module.merchant.service.OpeningLocalBootstrapProtocolTest.rejected;

class OpeningLocalRuntimeArtifactTest {
    @TempDir Path temporary;
    final Path jar=Path.of("/owned/frozen.jar");
    List<String> valid(){return new ArrayList<>(List.of("-XX:+DisableAttachMechanism","-Duser.timezone=Asia/Shanghai","-Xmx512m","-jar",jar.toString(),"--server.port=19548","--dining.opening.writer-w1a-enabled=true"));}
    @Test void frozenDirectJarInvocationIsAcceptedAsData(){assertDoesNotThrow(()->OpeningLocalRuntimeArtifact.invocation(valid(),Map.of(),jar));}
    @ParameterizedTest @ValueSource(strings={"-javaagent:/tmp/a.jar","-agentlib:jdwp","-agentpath:/tmp/a","-Xbootclasspath/a:/tmp/classes","-cp","--class-path","-Dloader.path=/tmp/classes","--patch-module","-Dspring.profiles.active=test"})
    void runtimeClassOrAgentOverridesAreRejected(String option){var args=valid();args.add(0,option);rejected(()->OpeningLocalRuntimeArtifact.invocation(args,Map.of(),jar));}
    @ParameterizedTest @ValueSource(strings={"JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS","CLASSPATH","LOADER_PATH","SPRING_APPLICATION_JSON","SPRING_CONFIG_LOCATION","SPRING_CONFIG_ADDITIONAL_LOCATION","SPRING_PROFILES_ACTIVE"})
    void hiddenEnvironmentOverridesAreRejected(String key){rejected(()->OpeningLocalRuntimeArtifact.invocation(valid(),Map.of(key,"override"),jar));}
    @ParameterizedTest @ValueSource(strings={"missing-jar","wrong-jar","duplicate-jar","attach-allowed","unknown-app","duplicate-app","bare-app","secret-on-command"})
    void launcherInvocationMustBeExactAndCannotBeReinterpreted(String kind){
        var args=valid();switch(kind){
            case "missing-jar"->args.remove("-jar");case "wrong-jar"->args.set(args.indexOf(jar.toString()),"/other.jar");case "duplicate-jar"->args.add("-jar");case "attach-allowed"->args.remove("-XX:+DisableAttachMechanism");
            case "unknown-app"->args.add("--spring.main.sources=Other");case "duplicate-app"->args.add("--server.port=19408");case "bare-app"->args.add("--debug");default->args.add("--spring.datasource.password=not-a-real-secret");
        }
        rejected(()->OpeningLocalRuntimeArtifact.invocation(args,Map.of(),jar));
    }
    @Test void explodedTestClassesCannotAcquireAnActualRuntimeArtifact()throws Exception{
        // The current JUnit process is deliberately not a frozen java -jar application.
        var fixture=new OpeningLocalBootstrapFilesTest();fixture.root=temporary.toRealPath();fixture.uid=String.valueOf(Files.getAttribute(fixture.root,"unix:uid"));
        fixture.jarFile("frozen.jar",true,OpeningLocalBootstrapProtocol.MAIN,OpeningCoverageCodec.encode(OpeningLocalBootstrapProtocolTest.core()));
        String hash=OpeningLocalBootstrapFiles.digest(fixture.root.resolve("frozen.jar"));
        assertNotNull(OpeningLocalBootstrapFiles.jar(fixture.root,"frozen.jar",fixture.uid,hash));
        rejected(()->OpeningLocalRuntimeArtifact.current(fixture.root,"frozen.jar",fixture.uid,hash));
    }
}
