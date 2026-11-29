package com.wlf.note.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 定时任务开关。
 *
 * <p>四个任务：孤儿对象对账（打 OSS，可能慢）、上传幂等记录清理（一条 DELETE，很快）、
 * 浏览量回写（60s 一轮）、死信队列深度巡检（一次 AMQP 查询，很快）。
 * 线程池配 2（{@code spring.task.scheduling.pool.size}）：最慢的 purge 最多占一个线程，
 * 另一个留给三个快任务，避免它把 60s 回写顶住。
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
