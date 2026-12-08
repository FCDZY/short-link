package org.example.shortlink.controller;

import lombok.RequiredArgsConstructor;
import org.example.shortlink.common.result.Result;
import org.example.shortlink.support.StatisticsService;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * 短链接统计查询接口。
 */
@RestController
@RequestMapping("/short-link/stats")
@RequiredArgsConstructor
public class ShortLinkStatisticsController {

    private final StatisticsService statisticsService;

    /**
     * 查询指定短链指定日期的 PV/UV。
     *
     * @param shortCode 短码
     * @param date      日期，格式 yyyyMMdd，不传则查今天
     */
    @GetMapping("/{shortCode}")
    public Result<Map<String, Object>> stats(@PathVariable String shortCode,
                                             @RequestParam(required = false) String date) {
        String queryDate = (date == null || date.isEmpty())
                ? LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                : date;

        Map<String, Object> data = new HashMap<>();
        data.put("shortCode", shortCode);
        data.put("date", queryDate);
        data.put("pv", statisticsService.getPv(shortCode, queryDate));
        data.put("uv", statisticsService.getUv(shortCode, queryDate));

        return Result.success(data);
    }
}
