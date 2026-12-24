package com.faultlens.processor.kafka;

import com.faultlens.common.dto.LogEventDto;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class LogEventConsumer {
    private final LogEventBatchProcessor batchProcessor;

    /** Consumes raw batches; terminal project failures and unresolved events are sent to the DLQ. */
    @KafkaListener(topics = "log-raw", groupId = "faultlens-processor",
            containerFactory = "logEventKafkaListenerContainerFactory")
    public void consume(List<LogEventDto> events) {
        log.debug("Processing {} raw log events", events.size());
        batchProcessor.process(events);
    }
}
