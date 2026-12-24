package org.panelweft.verification;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ModuleBoundaryTest {
    // Allowed production edges from architecture §3.1. Maven also checks for reactor cycles.
    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "core-api", Set.of(),
            "persistence", Set.of(),
            "core", Set.of("core-api", "persistence"),
            "ui-common", Set.of("core-api"),
            "asset-editor", Set.of("core-api", "ui-common"),
            "generation", Set.of("core-api", "ui-common", "persistence"),
            "test-support", Set.of("core-api"),
            "app", Set.of("core-api", "core", "persistence", "ui-common", "asset-editor", "generation"));

    @Test
    void enforceModuleOwnershipAndKeepTestDependenciesOutOfProduction() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        if (root.endsWith("app")) {
            root = root.getParent();
        }
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var parser = factory.newDocumentBuilder();
        for (var module : ALLOWED.entrySet()) {
            var pom = parser.parse(root.resolve(module.getKey()).resolve("pom.xml").toFile());
            var dependencies = pom.getElementsByTagName("dependency");
            for (int i = 0; i < dependencies.getLength(); i++) {
                Element dep = (Element) dependencies.item(i);
                String group = dep.getElementsByTagName("groupId").item(0).getTextContent();
                String name = dep.getElementsByTagName("artifactId").item(0).getTextContent();
                String edge = module.getKey() + " -> " + name;
                var scope = dep.getElementsByTagName("scope").item(0);
                if (scope != null && "test".equals(scope.getTextContent())) {
                    continue;
                }
                assertFalse(group.startsWith("org.junit"), edge);
                if ("org.panelweft".equals(group)) {
                    assertTrue(module.getValue().contains(name), edge);
                } else {
                    assertFalse(Set.of("core-api", "test-support").contains(module.getKey()), edge);
                }
            }
        }
    }
}
