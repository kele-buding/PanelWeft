package org.panelweft.verification;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Compare the actual checked-in Java declarations with the reviewed Markdown, including generics. */
class FrozenContractTest {
    private static final Pattern BLOCK = Pattern.compile(
            "(?ms)^```java\\R// ([\\w-]+) \\| ([\\w.]+)\\R(.*?)^```");
    private static final Pattern TYPE = Pattern.compile(
            "^public (?:sealed )?(interface|enum|record) (\\w+)");

    @Test
    void everyDeclarationLivesInItsAssignedModule() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("docs/design/public-interface-contract-v1.0.md"))) {
            root = root.getParent();
        }
        assertNotNull(root, "run this test from the PanelWeft checkout");
        var blocks = BLOCK.matcher(Files.readString(root.resolve("docs/design/public-interface-contract-v1.0.md")));
        var paths = new HashSet<Path>();
        var counts = new HashMap<String, Integer>();
        int fences = 0;
        while (blocks.find()) {
            fences++;
            String pkg = blocks.group(2);
            Path folder = root.resolve(blocks.group(1)).resolve("src/main/java").resolve(pkg.replace('.', '/'));
            for (String declaration : blocks.group(3).strip().split("(?m)(?=^public )")) {
                var type = TYPE.matcher(declaration);
                assertTrue(type.find(), declaration);
                counts.merge(type.group(1), 1, Integer::sum);
                Path file = folder.resolve(type.group(2) + ".java");
                assertTrue(paths.add(file), () -> "Duplicate declaration " + file);
                String source = Files.readString(file);
                assertTrue(source.startsWith("package " + pkg + ";"), file.toString());
                String actual = source.substring(source.indexOf("public "));
                // Compact constructors and redacted toString bodies are implementation details.
                boolean record = type.group(1).equals("record");
                assertEquals(signature(declaration, record), signature(actual, record), file.toString());
            }
        }
        assertEquals(24, fences);
        assertEquals(Map.of("record", 94, "enum", 31, "interface", 33), counts);
    }

    private static String signature(String text, boolean record) {
        String declaration = record ? text.substring(0, text.indexOf('{')) : text;
        return declaration.replaceAll("\\s+", "");
    }
}
