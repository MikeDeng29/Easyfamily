package com.easyfamily.family;

import com.easyfamily.family.service.FamilyAccessService;
import com.easyfamily.family.service.FamilyModelMigrator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Legacy families (id = head user_id, members by phone) move to the family table with their menus. */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestPropertySource(properties = {
        "spring.datasource.url=${TEST_DB_PREFIX:jdbc:h2:mem:}family_migration_${random.uuid}${TEST_DB_SUFFIX:;MODE=MySQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE}",
        "spring.datasource.username=${TEST_DB_USER:sa}",
        "spring.datasource.password=${TEST_DB_PASSWORD:}",
        "spring.datasource.driver-class-name=${TEST_DB_DRIVER:org.h2.Driver}",
        "spring.jpa.properties.hibernate.dialect=${TEST_DB_DIALECT:org.hibernate.dialect.H2Dialect}",
        "easyfamily.query.provider-key=simulated",
        "easyfamily.query.aliyun-market.base-url=https://example.aliyun-market.com",
        "easyfamily.query.aliyun-market.path=/phone/binding/query",
        "easyfamily.query.aliyun-market.app-code=test-appcode",
        "easyfamily.sms.provider=mock",
        "spring.mail.host=localhost",
        "easyfamily.mail.enabled=false"
})
class FamilyModelMigratorTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FamilyModelMigrator migrator;
    @Autowired
    private FamilyAccessService access;

    @Test
    void legacyFamilyMovesWithMenuAndMembersCountAsJoined() {
        jdbc.update("INSERT INTO users(user_id, phone, nickname, status) VALUES ('U13900000001', '13900000001', '老王', 'ACTIVE')");
        jdbc.update("INSERT INTO family_members(user_id, member_id, member_name, member_phone, relation_to_user) "
                + "VALUES ('U13900000001', 'FMold1', '小王', '13900000002', '儿子')");
        jdbc.update("INSERT INTO family_weekly_menu(family_id, week_of, city) VALUES ('U13900000001', '2026-11-30', '上海')");
        jdbc.update("INSERT INTO family_menu_item(item_id, family_id, week_of, menu_date, meal_type, dish_name, source, created_by) "
                + "VALUES ('MIold', 'U13900000001', '2026-11-30', '2026-12-01', 'DINNER', '红烧肉', 'MANUAL', 'U13900000001')");
        // A user who never had members but already has a menu under their own id.
        jdbc.update("INSERT INTO family_weekly_menu(family_id, week_of, city) VALUES ('U13900000050', '2026-11-30', '北京')");

        migrator.migrate();
        migrator.migrate(); // idempotent

        List<String> families = jdbc.queryForList("SELECT family_id FROM family ORDER BY id", String.class);
        assertEquals(2, families.size());
        String fid = families.get(0);
        assertTrue(fid.startsWith("F") && fid.length() == 33, "opaque id, no phone inside");
        assertEquals("老王的家", jdbc.queryForObject("SELECT name FROM family WHERE family_id = ?", String.class, fid));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(1) FROM family_weekly_menu WHERE family_id = ?", Integer.class, fid));
        assertEquals(fid, jdbc.queryForObject("SELECT family_id FROM family_menu_item WHERE item_id = 'MIold'", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(1) FROM family_weekly_menu WHERE family_id LIKE 'U%'", Integer.class));

        // The listed member links on first sight and lands in the head's family by default.
        assertEquals(fid, access.ensureUserHasFamily("U13900000002", "13900000002"));
        assertEquals("MEMBER", access.findActiveMembershipOfUser(fid, "U13900000002").role());
        assertEquals("HEAD", access.findActiveMembershipOfUser(fid, "U13900000001").role());
        assertEquals(fid, access.ensureUserHasFamily("U13900000001", "13900000001"));
    }
}
