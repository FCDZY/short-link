package org.example.shortlink.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 定时任务配置。
 *
 * <p>显式定义 {@link ThreadPoolTaskScheduler} 而非用默认单线程调度器，
 * 避免多个定时任务互相阻塞。比如过期标记任务运行较久时，
 * 统计同步任务会被延迟触发。</p>
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {

    /**
     * 定时任务线程池。
     *
     * <p>线程数建议为「定时任务个数 + 2」。当前有 2 个定时任务，
     * 设为 4 足够应对突发情况。</p>
     */
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("short-link-sched-");
        // 关闭时等待任务完成，避免任务执行到一半被强制中断
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(60);
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }
}