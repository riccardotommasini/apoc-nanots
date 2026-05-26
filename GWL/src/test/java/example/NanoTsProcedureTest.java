package example;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;
import org.neo4j.harness.Neo4j;
import org.neo4j.harness.Neo4jBuilders;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NanoTsProcedureTest {

    private static final String STREAM_TAG = "sensors";

    private Neo4j embeddedDatabaseServer;
    private Path nativeLibraryPath;
    private Path nanotsFilePath;

    @BeforeAll
    void initializeNeo4j() throws Exception {
        nativeLibraryPath = buildNanoTsLibrary();
        System.setProperty("nanots.library.path", nativeLibraryPath.toString());

        Path tempDir = Files.createTempDirectory("nanots-procedure-test");
        nanotsFilePath = tempDir.resolve("sensor-data.nts");
        createSampleTimeSeries(nanotsFilePath);

        embeddedDatabaseServer = Neo4jBuilders.newInProcessBuilder()
                .withDisabledServer()
                .withProcedure(NanoTsProcedure.class)
                .build();
    }

    @AfterAll
    void closeNeo4j() {
        if (embeddedDatabaseServer != null) {
            embeddedDatabaseServer.close();
        }
        System.clearProperty("nanots.library.path");
    }

    @Test
    void shouldQueryFramesInTimestampOrder() {
        try (Driver driver = GraphDatabase.driver(embeddedDatabaseServer.boltURI(), AuthTokens.none());
             Session session = driver.session()) {

            List<Record> records = session.run(
                    """
                    CALL apoc.nanots.query($filePath, $streamTag, $startTimestamp, $endTimestamp, $limit)
                    YIELD streamTag, timestamp, blockSequence, flags, payloadSize, metadata, payloadBase64
                    RETURN streamTag, timestamp, blockSequence, flags, payloadSize, metadata, payloadBase64
                    ORDER BY timestamp
                    """,
                    Values.parameters(
                            "filePath", nanotsFilePath.toString(),
                            "streamTag", STREAM_TAG,
                            "startTimestamp", 1_000L,
                            "endTimestamp", 5_000L,
                            "limit", 10L
                    )
            ).list();

            assertThat(records).hasSize(3);
            assertThat(records.stream().map(record -> record.get("streamTag").asString()))
                    .containsOnly(STREAM_TAG);
            assertThat(records.stream().map(record -> record.get("timestamp").asLong()))
                    .containsExactly(1_000L, 2_000L, 3_000L);
            assertThat(records.stream().map(record -> record.get("flags").asLong()))
                    .containsExactly(1L, 2L, 3L);
            assertThat(records.stream().map(record -> record.get("metadata").asString()))
                    .containsOnly("temperature readings");
            assertThat(records.stream().map(record -> decodePayload(record.get("payloadBase64"))))
                    .containsExactly(
                            "{\"tempC\":21.5,\"sensor\":\"alpha\"}",
                            "{\"tempC\":22.0,\"sensor\":\"alpha\"}",
                            "{\"tempC\":22.7,\"sensor\":\"alpha\"}"
                    );
        }
    }

    @Test
    void shouldRespectTimestampRangeAndLimit() {
        try (Driver driver = GraphDatabase.driver(embeddedDatabaseServer.boltURI(), AuthTokens.none());
             Session session = driver.session()) {

            List<Record> records = session.run(
                    """
                    CALL apoc.nanots.query($filePath, $streamTag, $startTimestamp, $endTimestamp, $limit)
                    YIELD timestamp, payloadBase64
                    RETURN timestamp, payloadBase64
                    ORDER BY timestamp
                    """,
                    Values.parameters(
                            "filePath", nanotsFilePath.toString(),
                            "streamTag", STREAM_TAG,
                            "startTimestamp", 1_500L,
                            "endTimestamp", 3_500L,
                            "limit", 1L
                    )
            ).list();

            assertThat(records).hasSize(1);
            assertThat(records.getFirst().get("timestamp").asLong()).isEqualTo(2_000L);
            assertThat(decodePayload(records.getFirst().get("payloadBase64")))
                    .isEqualTo("{\"tempC\":22.0,\"sensor\":\"alpha\"}");
        }
    }

    @Test
    void shouldReturnEmptyStreamForUnknownStreamTag() {
        try (Driver driver = GraphDatabase.driver(embeddedDatabaseServer.boltURI(), AuthTokens.none());
             Session session = driver.session()) {

            List<Record> records = session.run(
                    """
                    CALL apoc.nanots.query($filePath, $streamTag, $startTimestamp, $endTimestamp, $limit)
                    YIELD timestamp
                    RETURN timestamp
                    """,
                    Values.parameters(
                            "filePath", nanotsFilePath.toString(),
                            "streamTag", "missing",
                            "startTimestamp", 1_000L,
                            "endTimestamp", 5_000L,
                            "limit", 10L
                    )
            ).list();

            assertThat(records).isEmpty();
        }
    }

    @Test
    void shouldQueryGeneratedSensorDataset() throws Exception {
        Path generatedFile = Files.createTempDirectory("nanots-generated-dataset")
                .resolve("sensors.nts");

        NanoTsSensorDatasetGenerator.main(new String[]{generatedFile.toString(), "--overwrite"});

        try (Driver driver = GraphDatabase.driver(embeddedDatabaseServer.boltURI(), AuthTokens.none());
             Session session = driver.session()) {

            List<Record> records = session.run(
                    """
                    CALL apoc.nanots.query($filePath, $streamTag, $startTimestamp, $endTimestamp, $limit)
                    YIELD timestamp, flags, payloadBase64
                    RETURN timestamp, flags, payloadBase64
                    ORDER BY timestamp
                    """,
                    Values.parameters(
                            "filePath", generatedFile.toString(),
                            "streamTag", "sensor/temperature/room-a",
                            "startTimestamp", 1_779_782_400_000L,
                            "endTimestamp", 1_779_785_700_000L,
                            "limit", 20L
                    )
            ).list();

            assertThat(records).hasSize(12);
            assertThat(records.getFirst().get("timestamp").asLong()).isEqualTo(1_779_782_400_000L);
            assertThat(records.get(8).get("flags").asLong()).isEqualTo(1L);
            assertThat(decodePayload(records.getFirst().get("payloadBase64")))
                    .contains("\"streamTag\":\"sensor/temperature/room-a\"")
                    .contains("\"value\":21.4")
                    .contains("\"capturedAt\":\"2026-05-26T08:00:00Z\"");
            assertThat(Files.exists(generatedFile.resolveSibling("sensors.manifest.json"))).isTrue();
            assertThat(Files.exists(generatedFile.resolveSibling("sensors.db"))).isTrue();
        }
    }

    private void createSampleTimeSeries(Path filePath) {
        NanoTsBridge.allocateFile(filePath.toString(), 64 * 1024, 8);

        try (NanoTsBridge.NanoTsWriter writer = NanoTsBridge.openWriter(filePath.toString(), false);
             NanoTsBridge.NanoTsWriteContext context = writer.createContext(STREAM_TAG, "temperature readings")) {
            writer.write(context, "{\"tempC\":21.5,\"sensor\":\"alpha\"}".getBytes(StandardCharsets.UTF_8), 1_000L, 1);
            writer.write(context, "{\"tempC\":22.0,\"sensor\":\"alpha\"}".getBytes(StandardCharsets.UTF_8), 2_000L, 2);
            writer.write(context, "{\"tempC\":22.7,\"sensor\":\"alpha\"}".getBytes(StandardCharsets.UTF_8), 3_000L, 3);
        }
    }

    private static String decodePayload(Value payload) {
        return new String(Base64.getDecoder().decode(payload.asString()), StandardCharsets.UTF_8);
    }

    private static Path buildNanoTsLibrary() throws Exception {
        Path repoRoot = Path.of("").toAbsolutePath().normalize();
        Path nanotsRoot = repoRoot.resolve("../nanots").normalize();
        Path amalgamatedDir = nanotsRoot.resolve("amalgamated_src");
        Path buildDir = Files.createTempDirectory("nanots-native-build");

        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String cCompiler = findCompiler("clang", "gcc", "cc");
        String cxxCompiler = findCompiler("clang++", "g++", "c++");
        Path sqliteObject = buildDir.resolve("sqlite3.o");

        List<String> compileSqlite = new ArrayList<>(List.of(
                cCompiler,
                "-std=c11",
                "-O2",
                "-fPIC",
                "-DNDEBUG",
                "-DSQLITE_API=",
                "-DSQLITE_THREADSAFE=1",
                "-DSQLITE_ENABLE_FTS5",
                "-DSQLITE_ENABLE_JSON1",
                "-DSQLITE_ENABLE_RTREE"
        ));

        List<String> linkLibrary = new ArrayList<>(List.of(
                cxxCompiler,
                "-std=c++17",
                "-O2",
                "-fPIC",
                "-I" + amalgamatedDir
        ));

        Path libraryPath;
        if (osName.contains("mac")) {
            compileSqlite.addAll(List.of("-DMACOS", "-DSQLITE_OS_UNIX=1"));
            compileSqlite.addAll(List.of(
                    "-c",
                    amalgamatedDir.resolve("sqlite3.c").toString(),
                    "-o",
                    sqliteObject.toString()
            ));

            libraryPath = buildDir.resolve("libnanots.dylib");
            linkLibrary.addAll(List.of(
                    "-dynamiclib",
                    amalgamatedDir.resolve("nanots.cpp").toString(),
                    sqliteObject.toString(),
                    "-o",
                    libraryPath.toString(),
                    "-lpthread"
            ));
        } else {
            compileSqlite.addAll(List.of("-DLINUX", "-DSQLITE_OS_UNIX=1"));
            compileSqlite.addAll(List.of(
                    "-c",
                    amalgamatedDir.resolve("sqlite3.c").toString(),
                    "-o",
                    sqliteObject.toString()
            ));

            libraryPath = buildDir.resolve("libnanots.so");
            linkLibrary.addAll(List.of(
                    "-shared",
                    amalgamatedDir.resolve("nanots.cpp").toString(),
                    sqliteObject.toString(),
                    "-o",
                    libraryPath.toString(),
                    "-lpthread",
                    "-ldl",
                    "-lm"
            ));
        }

        runCommand(compileSqlite, buildDir);
        runCommand(linkLibrary, buildDir);
        assertThat(libraryPath).exists();
        return libraryPath;
    }

    private static String findCompiler(String... candidates) {
        String pathValue = System.getenv("PATH");
        if (pathValue == null || pathValue.isBlank()) {
            throw new IllegalStateException("PATH is not available; cannot locate a compiler for NanoTS tests.");
        }

        for (String directory : pathValue.split(java.io.File.pathSeparator)) {
            Path pathDir = Path.of(directory);
            for (String candidate : candidates) {
                Path executable = pathDir.resolve(candidate);
                if (Files.isExecutable(executable)) {
                    return executable.toString();
                }
            }
        }

        throw new IllegalStateException("Unable to locate any of these compilers: " + String.join(", ", candidates));
    }

    private static void runCommand(List<String> command, Path workingDirectory) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command)
                .directory(workingDirectory.toFile())
                .redirectErrorStream(true)
                .start();

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();

        assertThat(exitCode)
                .describedAs("Command failed: %s%n%s", String.join(" ", command), output)
                .isZero();
    }
}
