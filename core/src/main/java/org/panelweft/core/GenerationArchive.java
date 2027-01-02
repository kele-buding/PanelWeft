package org.panelweft.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** A version owns a copy of the approved generation facts, independent of future task changes. */
final class GenerationArchive {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private GenerationArchive() {}

    private record Snapshot(int format, TaskId task, int attempt, CandidateId candidate,
                            Endpoint endpoint, Ref shot, List<Link> inputs, Ref originalFrame,
                            String prompt, Parameters sent, String confirmedAt) {
        GenerationSource source() {
            if (format != 1) throw new IllegalStateException("Unsupported generation snapshot");
            return new GenerationSource(task, attempt, candidate, endpoint, shot, inputs, originalFrame,
                    prompt, sent, Instant.parse(confirmedAt));
        }
    }

    static String encode(GenerationSource source) {
        try {
            return JSON.writeValueAsString(new Snapshot(1, source.task(), source.attempt(), source.candidate(),
                    source.endpoint(), source.shot(), source.inputs(), source.originalFrame(), source.prompt(),
                    source.sent(), source.confirmedAt().toString()));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid generation snapshot");
        }
    }

    static boolean valid(GenerationSource source) {
        if (source.endpoint().model().isBlank() || source.sent().count() != null && source.sent().count() != 1) {
            return false;
        }
        if (source.endpoint().address() != null) {
            try {
                var address = URI.create(source.endpoint().address());
                if (address.getUserInfo() != null || address.getRawQuery() != null || address.getRawFragment() != null
                        || source.endpoint().mode() == Mode.REAL && (address.getHost() == null
                        || address.getPort() == 0 || address.getPort() > 65535
                        || !"https".equalsIgnoreCase(address.getScheme()))) return false;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        int shots = 0;
        for (var link : source.inputs()) {
            if (link.use() == Use.SOURCE && source.shot().equals(link.input())) shots++;
            else if (link.use() != Use.CHARACTER && link.use() != Use.SCENE && link.use() != Use.PROP) return false;
        }
        return shots == 1;
    }

    static void save(Ref saved, String snapshot) {
        sql().update("INSERT INTO generation_archive(version_id,snapshot) VALUES(?,?)",
                LinkRepository.id(saved), snapshot);
    }

    static void copy(Ref restored, Ref saved) {
        if (sql().update("""
                INSERT INTO generation_archive(version_id,snapshot)
                SELECT ?,snapshot FROM generation_archive WHERE version_id=?""",
                LinkRepository.id(saved), LinkRepository.id(restored)) != 1) {
            throw new IllegalStateException("Missing restored generation snapshot");
        }
    }

    static GenerationSource read(Ref saved, List<Link> original) {
        var rows = sql().query("SELECT snapshot FROM generation_archive WHERE version_id=?",
                r -> r.getString(1), LinkRepository.id(saved));
        if (rows.isEmpty()) throw new IllegalStateException("Missing generation snapshot");
        return decode(rows.getFirst(), original);
    }

    static GenerationSource decode(String snapshot, List<Link> original) {
        try {
            var source = JSON.readValue(snapshot, Snapshot.class).source();
            if (!valid(source) || !source.inputs().equals(original)) {
                throw new IllegalStateException("Inconsistent generation snapshot");
            }
            return source;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid generation snapshot");
        }
    }
}
