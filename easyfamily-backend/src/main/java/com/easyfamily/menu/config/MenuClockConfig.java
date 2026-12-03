package com.easyfamily.menu.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
public class MenuClockConfig {

    /** Family menus follow China time: weeks start Monday 00:00 Asia/Shanghai. */
    public static final ZoneId MENU_ZONE = ZoneId.of("Asia/Shanghai");

    /** Clock used by the menu feature; tests can replace this bean to pin "today". */
    @Bean
    public Clock menuClock() {
        return Clock.system(MENU_ZONE);
    }
}
