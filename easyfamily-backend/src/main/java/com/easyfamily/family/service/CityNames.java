package com.easyfamily.family.service;

import java.util.List;

/** City names used for menus. Only Chinese characters are kept, so a city can't smuggle text into a prompt. */
public final class CityNames {

    public static final String NATIONWIDE = "全国";

    /** Cities offered to guests and in the city picker; guest menus are cached per city. */
    public static final List<String> SUPPORTED = List.of(
            "北京", "上海", "天津", "重庆", "广州", "深圳", "杭州", "南京", "苏州", "宁波",
            "成都", "武汉", "长沙", "西安", "郑州", "济南", "青岛", "合肥", "福州", "厦门",
            "南昌", "昆明", "贵阳", "南宁", "海口", "沈阳", "大连", "长春", "哈尔滨", "石家庄",
            "太原", "呼和浩特", "兰州", "西宁", "银川", "乌鲁木齐", "拉萨", "无锡", "佛山", "东莞");

    private CityNames() {
    }

    /** Keeps CJK characters only and drops a trailing 市; returns null when nothing usable is left. */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.replaceAll("[^\\p{IsHan}]", "");
        if (s.length() > 2 && s.endsWith("市")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.length() < 2 || s.length() > 10) {
            return null;
        }
        return s;
    }
}
