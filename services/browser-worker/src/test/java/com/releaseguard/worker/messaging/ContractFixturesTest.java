package com.releaseguard.worker.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

class ContractFixturesTest {

    private static final Path FIXTURES = Path.of(System.getProperty("contracts.dir"), "fixtures");
    private final EventContracts contracts = new EventContracts();

    @TestFactory
    Stream<DynamicTest> everyFixture() throws IOException {
        var files = Files.walk(FIXTURES).filter(p -> p.toString().endsWith(".json")).sorted().toList();
        assertThat(files).hasSizeGreaterThan(90);
        return files.stream().map(file -> DynamicTest.dynamicTest(FIXTURES.relativize(file).toString(), () -> {
            String schema = FIXTURES.relativize(file.getParent().getParent()).toString();
            boolean expectValid = file.getParent().getFileName().toString().equals("valid");
            var violations = contracts.violations(schema, Files.readString(file));
            if (expectValid) {
                assertThat(violations).isEmpty();
            } else {
                assertThat(violations).isNotEmpty();
            }
        }));
    }
}
