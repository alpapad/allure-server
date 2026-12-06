package ru.iopump.qa.allure.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.iopump.qa.allure.properties.RunProperties;

import java.time.Clock;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Beans of the run completion: the clock and the executor of the final reports. The run code reads the time
 * only from the {@link Clock}, so a test can move it.
 */
@Configuration(proxyBeanMethods = false)
public class RunCompletionExecutorConfiguration {

    /** Size of the queue of the executor. A full queue refuses new work with 503. */
    private static final int QUEUE_SIZE = 64;

    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock clock() {
        return Clock.systemUTC();
    }

    /** The threads make the final reports and compact runs. They are daemon threads named {@code run-completion-N}. */
    @Bean(name = "runCompletionExecutor", destroyMethod = "shutdown")
    public ExecutorService runCompletionExecutor(RunProperties properties) {
        final int threads = Math.max(1, properties.getCompletionThreads());
        final AtomicInteger counter = new AtomicInteger();
        final ThreadFactory factory = task -> {
            final Thread thread = new Thread(task, "run-completion-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(QUEUE_SIZE), factory);
    }
}
