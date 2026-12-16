package com.easyfamily.menu.service;

import com.easyfamily.common.exception.BusinessException;
import com.easyfamily.family.model.FamilyContext;
import com.easyfamily.family.service.CityNames;
import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.menu.dto.MealDtos.MenuPreferences;
import com.easyfamily.menu.dto.MealDtos.UpdateMenuPreferencesRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** 饮食偏好: the menu's city and cuisines. Only the head edits; the city never switches by itself. */
@Service
public class MenuPreferenceService {

    private final JdbcTemplate jdbc;
    private final FamilyAccessService access;
    private final MenuService menuService;

    public MenuPreferenceService(JdbcTemplate jdbc, FamilyAccessService access, MenuService menuService) {
        this.jdbc = jdbc;
        this.access = access;
        this.menuService = menuService;
    }

    public MenuPreferences get(FamilyContext ctx) {
        String city = menuService.familyCity(ctx.familyId());
        Map<String, Object> row = jdbc.queryForMap("SELECT head_user_id FROM family WHERE family_id = ?", ctx.familyId());
        String headCity = access.userCity((String) row.get("head_user_id"));
        String suggested = headCity != null && !headCity.equals(city) ? headCity : null;
        return new MenuPreferences(city, menuService.familyCuisines(ctx.familyId()), suggested, ctx.isHead());
    }

    public MenuPreferences update(FamilyContext head, UpdateMenuPreferencesRequest req) {
        String city = CityNames.normalize(req.city());
        if (city == null) {
            throw new BusinessException("MENU_INVALID_CITY", "invalid city");
        }
        LinkedHashSet<String> cuisines = new LinkedHashSet<>();
        for (String raw : req.cuisines() == null ? List.<String>of() : req.cuisines()) {
            String c = raw == null ? "" : raw.replaceAll("[^\\p{IsHan}]", "");
            if (c.isEmpty()) continue;
            if (c.length() < 2 || c.length() > 6) {
                throw new BusinessException("MENU_INVALID_CITY", "invalid cuisine");
            }
            cuisines.add(c);
        }
        if (cuisines.size() > 5) {
            throw new BusinessException("MENU_INVALID_CITY", "at most 5 cuisines");
        }
        jdbc.update("UPDATE family SET city = ?, cuisines = ?, updated_at = CURRENT_TIMESTAMP WHERE family_id = ?",
                city, cuisines.isEmpty() ? null : String.join("、", cuisines), head.familyId());
        return get(head);
    }
}
