package com.faultlens.collector.adapter;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.faultlens.collector.model.LogSource;
import com.faultlens.common.dto.LogEventDto;
import com.faultlens.common.enums.LogSourceType;
import com.faultlens.common.enums.Severity;
import com.faultlens.common.exception.CollectorException;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class LocalFileAdapter implements ResumableLogSourceAdapter {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final StreamRuns runs = new StreamRuns();
    private final LocalFilePathPolicy pathPolicy;

    public LocalFileAdapter(LocalFilePathPolicy pathPolicy) {
        this.pathPolicy = pathPolicy;
    }

    @Override
    public LogSourceType getType() {
        return LogSourceType.LOCAL_FILE;
    }

    /** The canonical path. */
    @Override
    public String readTarget(LogSource source) {
        try {
            return pathPolicy.requireAllowed(parseConfig(source.getConfig()).get("logFilePath")).toString();
        } catch (CollectorException ex) {
            return null; // the run itself reports it
        }
    }

    @Override
    public void startStreaming(LogSource source, SourceSink onEvent) {
        startStreaming(source, onEvent, new ReadPosition(null));
    }

    @Override
    public void startStreaming(LogSource source, SourceSink onEvent, ReadPosition position) {
        String sourceId = String.valueOf(source.getId());
        Map<String, String> config = parseConfig(source.getConfig());
        String path = config.get("logFilePath");
        if (path == null || path.isBlank()) {
            log.error("Local file path is missing for source {}", sourceId);
            onEvent.error("Log dosyası yolu (logFilePath) tanımlı değil");
            return;
        }
        // Re-checked here too: sources stored before the allow-list existed must not keep reading.
        if (!pathPolicy.isAllowed(path)) {
            log.error("Local file source {} points outside faultlens.collector.file.allowed-dirs; not streaming", sourceId);
            onEvent.error("Dosya izin verilen dizinlerin dışında (COLLECTOR_FILE_ALLOWED_DIRS)");
            return;
        }

        try (StreamRuns.Run run = runs.begin(sourceId)) {
            tail(source, pathPolicy.requireAllowed(path).toFile(), run, position, onEvent);
        }
    }

    private void tail(LogSource source, File file, StreamRuns.Run run, ReadPosition position, SourceSink onEvent) {
        // Start at the end of the file (0 if there is none yet), to avoid reading history on startup,
        // unless this run continues one that an edit has replaced.
        long filePointer = file.length();
        try {
            filePointer = position.awaitStart().orElse(filePointer);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return;
        }
        position.reached(filePointer);

        while (run.isActive() && !Thread.currentThread().isInterrupted()) {
            try {
                if (file.exists()) {
                    long len = file.length();
                    // If file is truncated or rotated, reset pointer
                    if (len < filePointer) {
                        filePointer = 0;
                        position.reached(filePointer);
                    }
                    if (len > filePointer) {
                        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                            raf.seek(filePointer);
                            String line;
                            while (run.isActive() && (line = raf.readLine()) != null) {
                                // RandomAccessFile readLine returns ISO-8859-1, convert to UTF-8
                                String utf8Line = new String(line.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
                                onEvent.accept(toEvent(source, utf8Line));
                                filePointer = raf.getFilePointer();
                                position.reached(filePointer);
                            }
                        }
                    }
                }
                Thread.sleep(1000);
            } catch (InterruptedException ex) {
                // How the collector stops us. Not a read error: going on would keep this reader alive.
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                log.warn("LocalFileAdapter streaming error for source {}", source.getId(), ex);
                onEvent.error(ex);
                sleep(5);
            }
        }
    }

    @Override
    public void stopStreaming(String sourceId) {
        runs.stop(sourceId);
    }

    @Override
    public boolean testConnection(LogSource source) {
        Map<String, String> config = parseConfig(source.getConfig());
        String path = config.get("logFilePath");
        if (path == null || path.isBlank() || !pathPolicy.isAllowed(path)) {
            return false;
        }
        File file = pathPolicy.requireAllowed(path).toFile();
        // It's valid if the parent directory exists or if we can read the file
        return file.exists() || (file.getParentFile() != null && file.getParentFile().exists());
    }

    private LogEventDto toEvent(LogSource source, String line) {
        return LogEventDto.builder()
                .id(UUID.randomUUID().toString())
                .source("local_file")
                .cluster("localhost")
                .serviceName(source.getName())
                .severity(Severity.INFO)
                .message(line)
                .rawLine(line)
                .timestamp(Instant.now())
                .labels(Map.of("sourceId", String.valueOf(source.getId())))
                .build();
    }

    private Map<String, String> parseConfig(String json) {
        try {
            if (json == null || json.isBlank()) {
                return Map.of();
            }
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            throw new CollectorException("Invalid LocalFile source config", "INVALID_SOURCE_CONFIG", ex);
        }
    }

    private void sleep(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
