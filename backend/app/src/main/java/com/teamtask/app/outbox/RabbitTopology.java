package com.teamtask.app.outbox;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitTopology {

    public static final String EXCHANGE = "biz.events";
    public static final String DLX = "biz.events.dlx";
    public static final String METRICS_QUEUE = "metrics.events";
    public static final String METRICS_DLQ = "metrics.events.dlq";

    @Bean
    public TopicExchange bizEventsExchange() {
        return new TopicExchange(EXCHANGE, true, false);
    }

    @Bean
    public TopicExchange bizEventsDlx() {
        return new TopicExchange(DLX, true, false);
    }

    @Bean
    public Queue metricsEventsQueue() {
        return QueueBuilder.durable(METRICS_QUEUE)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(METRICS_DLQ)
                .build();
    }

    @Bean
    public Queue metricsEventsDlq() {
        return QueueBuilder.durable(METRICS_DLQ).build();
    }

    @Bean
    public Binding metricsEventsBinding(Queue metricsEventsQueue, TopicExchange bizEventsExchange) {
        return BindingBuilder.bind(metricsEventsQueue).to(bizEventsExchange).with("#");
    }

    @Bean
    public Binding metricsDlqBinding(Queue metricsEventsDlq, TopicExchange bizEventsDlx) {
        return BindingBuilder.bind(metricsEventsDlq).to(bizEventsDlx).with(METRICS_DLQ);
    }
}
