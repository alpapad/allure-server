package ru.iopump.qa.allure.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.iopump.qa.allure.properties.RunProperties;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The executor of the live renders. It is not the executor of the final reports ({@code runCompletionExecutor}):
 * a live render never uses a thread of the completion, and a full live queue never refuses a completion
 * (W09, AC 3).
 */
@Configuration(proxyBeanMethods = false)
public class LiveRenderExecutorConfiguration {

    /**
     * The threads make the live renders. They are daemon threads named {@code live-render-N}. The queue gives the
     * task of the newest viewer first. Put only {@link Comparable} tasks into it, and use {@code execute}.
     *
     * @throws IllegalArgumentException when a value of {@code allure.run.live.*} is not valid
     */
    @Bean(name = "liveRenderExecutor", destroyMethod = "shutdownNow")
    public ExecutorService liveRenderExecutor(RunProperties properties) {
        properties.getLive().validate();
        final int threads = properties.getLive().getMaxConcurrent();
        final AtomicInteger counter = new AtomicInteger();
        final ThreadFactory factory = task -> {
            final Thread thread = new Thread(task, "live-render-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
            new PriorityBlockingQueue<>(), factory);
    }
}
