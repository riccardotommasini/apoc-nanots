package example;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class NanoTsSensorDatasetGenerator {

    private static final long START_TIMESTAMP = Instant.parse("2026-05-26T08:00:00Z").toEpochMilli();
    private static final long STEP_MILLIS = 5 * 60 * 1000L;

    private NanoTsSensorDatasetGenerator() {
    }

    public static void main(String[] args) throws IOException {
        GeneratorOptions options = parseArgs(args);
        Path outputPath = options.outputPath().toAbsolutePath().normalize();

        if (Files.exists(outputPath) && !options.overwrite()) {
            throw new IllegalArgumentException("Output file already exists: " + outputPath
                    + ". Pass --overwrite to replace it.");
        }

        Files.createDirectories(outputPath.getParent());
        deleteIfExists(outputPath);
        deleteIfExists(companionDbPath(outputPath));
        deleteIfExists(manifestPath(outputPath));

        NanoTsBridge.allocateFile(outputPath.toString(), 64 * 1024, 32);

        List<SensorStreamSpec> streams = sensorStreams();
        try (NanoTsBridge.NanoTsWriter writer = NanoTsBridge.openWriter(outputPath.toString(), false)) {
            for (SensorStreamSpec stream : streams) {
                try (NanoTsBridge.NanoTsWriteContext context =
                             writer.createContext(stream.streamTag(), stream.metadata())) {
                    for (SensorSample sample : stream.samples()) {
                        writer.write(
                                context,
                                sample.payload().getBytes(StandardCharsets.UTF_8),
                                sample.timestamp(),
                                sample.flags()
                        );
                    }
                }
            }
        }

        Files.writeString(manifestPath(outputPath), buildManifest(outputPath, streams), StandardCharsets.UTF_8);

        System.out.println("Generated NanoTS sensor dataset:");
        System.out.println("  data:     " + outputPath);
        System.out.println("  metadata: " + companionDbPath(outputPath));
        System.out.println("  manifest: " + manifestPath(outputPath));
    }

    private static GeneratorOptions parseArgs(String[] args) {
        Path outputPath = Path.of("neo4j/data/timeseries/sensors.nts");
        boolean overwrite = false;

        for (String arg : args) {
            if ("--overwrite".equals(arg)) {
                overwrite = true;
            } else if (arg.startsWith("--")) {
                throw new IllegalArgumentException("Unknown option: " + arg);
            } else {
                outputPath = Path.of(arg);
            }
        }

        return new GeneratorOptions(outputPath, overwrite);
    }

    private static List<SensorStreamSpec> sensorStreams() {
        return List.of(
                stream(
                        "sensor/temperature/room-a",
                        metadataJson("temperature", "celsius", "room-a"),
                        List.of(21.4, 21.6, 21.8, 22.1, 22.5, 22.9, 23.4, 24.2, 28.7, 24.6, 24.1, 23.7)
                ),
                stream(
                        "sensor/humidity/room-a",
                        metadataJson("humidity", "percent", "room-a"),
                        List.of(41.2, 41.6, 42.0, 42.5, 43.1, 44.0, 45.3, 47.8, 58.4, 49.2, 47.0, 45.6)
                ),
                stream(
                        "sensor/pressure/room-a",
                        metadataJson("pressure", "hPa", "room-a"),
                        List.of(1012.4, 1012.5, 1012.6, 1012.7, 1012.5, 1012.4, 1012.2, 1012.1, 1011.9, 1011.8, 1011.7, 1011.6)
                ),
                stream(
                        "sensor/co2/lab-1",
                        metadataJson("co2", "ppm", "lab-1"),
                        List.of(472.0, 468.0, 470.0, 475.0, 482.0, 489.0, 497.0, 510.0, 820.0, 540.0, 518.0, 501.0)
                )
        );
    }

    private static SensorStreamSpec stream(String streamTag,
                                           String metadata,
                                           List<Double> values) {
        List<SensorSample> samples = new ArrayList<>(values.size());
        String sensorKind = sensorKind(streamTag);
        String unit = sensorUnit(streamTag);
        String location = sensorLocation(streamTag);

        for (int index = 0; index < values.size(); index++) {
            long timestamp = START_TIMESTAMP + (index * STEP_MILLIS);
            int flags = index == 8 ? 1 : 0;
            String quality = flags == 0 ? "ok" : "alert";
            String payload = payloadJson(
                    streamTag,
                    sensorKind,
                    unit,
                    location,
                    values.get(index),
                    quality,
                    timestamp
            );
            samples.add(new SensorSample(timestamp, flags, payload));
        }

        return new SensorStreamSpec(streamTag, metadata, samples);
    }

    private static String metadataJson(String kind, String unit, String location) {
        return """
                {"kind":"%s","unit":"%s","location":"%s","intervalSeconds":300,"dataset":"demo-sensors-2026-05-26"}
                """.formatted(kind, unit, location).trim();
    }

    private static String payloadJson(String streamTag,
                                      String kind,
                                      String unit,
                                      String location,
                                      double value,
                                      String quality,
                                      long timestamp) {
        String formattedValue = "co2".equals(kind)
                ? Integer.toString((int) Math.round(value))
                : String.format(Locale.ROOT, "%.1f", value);

        return """
                {"streamTag":"%s","sensorKind":"%s","unit":"%s","location":"%s","value":%s,"quality":"%s","capturedAt":"%s"}
                """.formatted(
                streamTag,
                kind,
                unit,
                location,
                formattedValue,
                quality,
                Instant.ofEpochMilli(timestamp)
        ).trim();
    }

    private static String buildManifest(Path outputPath, List<SensorStreamSpec> streams) {
        StringBuilder builder = new StringBuilder();
        builder.append("{\n");
        builder.append("  \"dataset\": \"demo-sensors-2026-05-26\",\n");
        builder.append("  \"output\": \"").append(escapeJson(outputPath.toString())).append("\",\n");
        builder.append("  \"startTimestamp\": ").append(START_TIMESTAMP).append(",\n");
        builder.append("  \"endTimestamp\": ").append(START_TIMESTAMP + (11 * STEP_MILLIS)).append(",\n");
        builder.append("  \"intervalMillis\": ").append(STEP_MILLIS).append(",\n");
        builder.append("  \"streams\": [\n");

        for (int index = 0; index < streams.size(); index++) {
            SensorStreamSpec stream = streams.get(index);
            builder.append("    {\n");
            builder.append("      \"streamTag\": \"").append(escapeJson(stream.streamTag())).append("\",\n");
            builder.append("      \"metadata\": ").append(stream.metadata()).append(",\n");
            builder.append("      \"frames\": ").append(stream.samples().size()).append(",\n");
            builder.append("      \"firstPayload\": ").append(stream.samples().getFirst().payload()).append("\n");
            builder.append("    }");
            if (index < streams.size() - 1) {
                builder.append(",");
            }
            builder.append("\n");
        }

        builder.append("  ]\n");
        builder.append("}\n");
        return builder.toString();
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static void deleteIfExists(Path path) throws IOException {
        Files.deleteIfExists(path);
    }

    private static Path companionDbPath(Path ntsPath) {
        String fileName = ntsPath.getFileName().toString();
        int extensionIndex = fileName.lastIndexOf('.');
        String baseName = extensionIndex >= 0 ? fileName.substring(0, extensionIndex) : fileName;
        return ntsPath.resolveSibling(baseName + ".db");
    }

    private static Path manifestPath(Path ntsPath) {
        String fileName = ntsPath.getFileName().toString();
        int extensionIndex = fileName.lastIndexOf('.');
        String baseName = extensionIndex >= 0 ? fileName.substring(0, extensionIndex) : fileName;
        return ntsPath.resolveSibling(baseName + ".manifest.json");
    }

    private static String sensorKind(String streamTag) {
        return streamTag.split("/")[1];
    }

    private static String sensorUnit(String streamTag) {
        return switch (sensorKind(streamTag)) {
            case "temperature" -> "celsius";
            case "humidity" -> "percent";
            case "pressure" -> "hPa";
            case "co2" -> "ppm";
            default -> "unknown";
        };
    }

    private static String sensorLocation(String streamTag) {
        return streamTag.split("/")[2];
    }

    private record GeneratorOptions(Path outputPath, boolean overwrite) {
    }

    private record SensorStreamSpec(String streamTag, String metadata, List<SensorSample> samples) {
    }

    private record SensorSample(long timestamp, int flags, String payload) {
    }
}
