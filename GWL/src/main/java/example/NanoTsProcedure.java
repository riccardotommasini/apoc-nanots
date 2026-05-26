package example;

import org.neo4j.procedure.Description;
import org.neo4j.procedure.Mode;
import org.neo4j.procedure.Name;
import org.neo4j.procedure.Procedure;

import java.util.Base64;
import java.util.stream.Stream;

public class NanoTsProcedure {

    @Procedure(name = "apoc.nanots.query", mode = Mode.READ)
    @Description("apoc.nanots.query(filePath, streamTag, startTimestamp, endTimestamp, limit) "
            + "- query a NanoTS stream and yield frames in timestamp order.")
    public Stream<NanoTsQueryResult> query(
            @Name("filePath") String filePath,
            @Name("streamTag") String streamTag,
            @Name(value = "startTimestamp", defaultValue = "null") Long startTimestamp,
            @Name(value = "endTimestamp", defaultValue = "null") Long endTimestamp,
            @Name(value = "limit", defaultValue = "null") Long limit
    ) {
        return NanoTsBridge.query(filePath, streamTag, startTimestamp, endTimestamp, limit)
                .map(frame -> new NanoTsQueryResult(
                        streamTag,
                        frame.timestamp(),
                        frame.blockSequence(),
                        (long) frame.flags(),
                        (long) frame.payload().length,
                        frame.metadata(),
                        Base64.getEncoder().encodeToString(frame.payload())
                ));
    }

    public static final class NanoTsQueryResult {
        public String streamTag;
        public Long timestamp;
        public Long blockSequence;
        public Long flags;
        public Long payloadSize;
        public String metadata;
        public String payloadBase64;

        NanoTsQueryResult(String streamTag,
                          Long timestamp,
                          Long blockSequence,
                          Long flags,
                          Long payloadSize,
                          String metadata,
                          String payloadBase64) {
            this.streamTag = streamTag;
            this.timestamp = timestamp;
            this.blockSequence = blockSequence;
            this.flags = flags;
            this.payloadSize = payloadSize;
            this.metadata = metadata;
            this.payloadBase64 = payloadBase64;
        }
    }
}
