package com.easyfamily.menu.scheduler;

import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.menu.service.MenuService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Every Sunday at 15:00 China time, generates next week's shared menu for
 * every family so all members see it when the week starts. Runs again every
 * hour until 23:00: families already generated are skipped (no LLM call),
 * so later runs only retry failures and families created in the meantime.
 */
@Component
public class MenuScheduler {

    private static final Logger log = LoggerFactory.getLogger(MenuScheduler.class);

    private final MenuService menuService;
    private final FamilyAccessService familyAccessService;

    public MenuScheduler(MenuService menuService, FamilyAccessService familyAccessService) {
        this.menuService = menuService;
        this.familyAccessService = familyAccessService;
    }

    @Scheduled(cron = "${easyfamily.menu.generate-cron:0 0 15-23 * * SUN}", zone = "Asia/Shanghai")
    public void generateNextWeekMenusForAllFamilies() {
        log.info("[MenuScheduler] Starting next-week family menu generation");
        List<String> families = familyAccessService.listFamiliesInUse();
        if (families.isEmpty()) {
            log.info("[MenuScheduler] No families to process");
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(families.size(), 10));
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        try {
            for (String familyId : families) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        menuService.generateNextWeekForFamily(familyId);
                        return true;
                    } catch (Exception e) {
                        log.warn("[MenuScheduler] Failed for family {}: {}", familyId, e.getMessage());
                        return false;
                    }
                }, pool));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        } finally {
            pool.shutdown();
        }
        long success = futures.stream().filter(CompletableFuture::join).count();
        log.info("[MenuScheduler] Done — success={}, failed={}, total={}", success, families.size() - success, families.size());
    }
}
