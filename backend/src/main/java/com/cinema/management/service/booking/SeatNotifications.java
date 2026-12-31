package com.cinema.management.service.booking;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only a screening id crosses the network. Local updates and periodic snapshots work during a Redis outage. */
@Component
@ConditionalOnProperty(name = "cinema.booking.seat-events.redis-enabled", havingValue = "true")
public class SeatNotifications {
    private final StringRedisTemplate redis;
    private final RedisMessageListenerContainer listener = new RedisMessageListenerContainer();
    private final ScheduledExecutorService subscriber = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("seat-subscribe").factory());
    private final ThreadPoolExecutor publisher;
    private final String topic;
    private final MeterRegistry meters;
    private final AtomicBoolean started = new AtomicBoolean();

    public SeatNotifications(StringRedisTemplate redis, SeatStreams streams, MeterRegistry meters,
                             @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix) {
        this.redis = redis;
        this.meters = meters;
        topic = prefix + "seats";
        publisher = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128),
                Thread.ofPlatform().daemon().name("seat-publish").factory(), (task, pool) -> error());
        listener.setConnectionFactory(redis.getRequiredConnectionFactory());
        listener.setTaskExecutor(publisher);
        listener.setErrorHandler(ex -> error());
        listener.addMessageListener((message, pattern) -> streams.invalidate(
                Integer.parseInt(new String(message.getBody(), StandardCharsets.US_ASCII))), new ChannelTopic(topic));
        listener.afterPropertiesSet();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void subscribe() {
        if (!started.compareAndSet(false, true)) return;
        subscriber.scheduleWithFixedDelay(() -> {
            if (!listener.isRunning()) {
                try { listener.start(); }
                catch (RuntimeException failed) { error(); }
            }
        }, 0, 10, TimeUnit.SECONDS);
    }

    @TransactionalEventListener
    public void publish(SeatsChanged event) {
        publisher.execute(() -> {
            try { redis.convertAndSend(topic, Integer.toString(event.showtimeId())); }
            catch (RuntimeException failed) { error(); }
        });
    }

    private void error() {
        meters.counter("cinema.seats.redis.errors").increment();
    }

    @PreDestroy
    public void stop() throws Exception {
        subscriber.shutdownNow();
        listener.destroy();
        publisher.shutdownNow();
    }
}
