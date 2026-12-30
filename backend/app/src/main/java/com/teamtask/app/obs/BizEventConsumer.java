package com.teamtask.app.obs;

import com.teamtask.app.outbox.RabbitTopology;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
public class BizEventConsumer {

    private final BizEventIngestService ingest;

    public BizEventConsumer(BizEventIngestService ingest) {
        this.ingest = ingest;
    }

    @RabbitListener(queues = RabbitTopology.METRICS_QUEUE)
    public void onMessage(Message message) {
        ingest.ingest(message);
    }
}
