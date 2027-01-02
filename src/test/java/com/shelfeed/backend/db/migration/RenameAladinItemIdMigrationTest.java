package com.shelfeed.backend.db.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 컬럼을 손대는 마이그레이션을 실제 MySQL 에서 검증한다.
 * V2(books.aladin_item_id 보정)의 세 분기, V4(reviews.view_count 추가)의 멱등 분기,
 * V5·V6(notifications(member_id) 인덱스를 INVISIBLE 로 만든 뒤 VISIBLE 로 전환),
 * V7(알림 읽음 기준 번호 추가와 기존 알림 전부 읽음 초기화), V8(notifications.is_read 삭제)을 본다.
 *
 * <p>공유 컨테이너({@code TestContainerSupport})는 이미 Flyway 가 적용된 상태라 "옛 스키마"를 만들 수 없어
 * 전용 컨테이너를 쓴다. 상태별로 DB 를 새로 만들고 V1 을 실행한 뒤 컬럼을 되돌려 옛 덤프를 흉내 낸다.
 * {@code flyway_schema_history} 는 만들지 않으므로 baseline-on-migrate 경로(V1 건너뜀 → V2 부터)가 그대로 탄다.
 */
@DisplayName("Flyway 마이그레이션: V2 컬럼 보정 · V4 조회수 컬럼 추가 · V5·V6 알림 인덱스 · V7·V8 읽음 기준 번호")
class RenameAladinItemIdMigrationTest {

    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withUsername("root").withPassword("root");

    @BeforeAll
    static void start() { MYSQL.start(); }

    @AfterAll
    static void stop() { MYSQL.stop(); }

    @Test
    @DisplayName("옛 덤프(aladin_item_id 만 있음): RENAME 되고 값이 보존된다")
    void renamesLegacyColumn() throws Exception {
        String db = "legacy_a";
        prepareLegacySchema(db, false);
        exec(db, "INSERT INTO books (created_at,updated_at,isbn13,author,title,aladin_item_id) "
                + "VALUES (NOW(),NOW(),'9788937460449','헤르만 헤세','데미안','176787')");

        Flyway flyway = migrate(db);

        assertThat(columns(db)).containsExactly("external_item_id");
        assertThat(query(db, "SELECT external_item_id FROM books WHERE isbn13='9788937460449'")).containsExactly("176787");
        assertHistoryAndNoRoutine(db, flyway);
    }

    @Test
    @DisplayName("두 컬럼 공존(ddl-auto=update 가 먼저 돈 DB): 값을 옮기고 옛 컬럼을 DROP 한다")
    void mergesAndDropsWhenBothExist() throws Exception {
        String db = "legacy_b";
        prepareLegacySchema(db, true);
        exec(db, "INSERT INTO books (created_at,updated_at,isbn13,author,title,aladin_item_id,external_item_id) VALUES "
                + "(NOW(),NOW(),'9788937460449','헤르만 헤세','데미안','176787',NULL),"
                + "(NOW(),NOW(),'9791164453115','헤르만 헤세','초판본 데미안','999','already-set')");

        Flyway flyway = migrate(db);

        assertThat(columns(db)).containsExactly("external_item_id");
        assertThat(query(db, "SELECT external_item_id FROM books ORDER BY isbn13"))
                .containsExactly("176787", "already-set"); // NULL 이던 행만 채우고, 이미 있던 값은 덮어쓰지 않는다
        assertHistoryAndNoRoutine(db, flyway);
    }

    @Test
    @DisplayName("새 DB(V1 부터 적용): V2·V3 는 no-op 이고 검증만 통과한다")
    void noopOnFreshSchema() throws Exception {
        String db = "fresh";
        exec(null, "CREATE DATABASE " + db + " CHARACTER SET utf8mb4");

        Flyway flyway = migrate(db);

        assertThat(columns(db)).containsExactly("external_item_id");
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
        assertThat(query(db, "SELECT COUNT(*) FROM genres")).containsExactly("15");
        assertThat(query(db, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='" + db
                + "' AND table_name='member_user_id_seq'")).containsExactly("1");
        // V4: 조회수 컬럼이 like_count 와 같은 정의(int NOT NULL)로 생겼는지
        assertThat(query(db, "SELECT CONCAT(COLUMN_TYPE,' ',IS_NULLABLE) FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA='" + db + "' AND TABLE_NAME='reviews' AND COLUMN_NAME='view_count'"))
                .containsExactly("int NO");
        // V5·V6: 알림 member_id 인덱스가 보이는 상태로 있다
        assertThat(notificationMemberIndexVisibility(db)).containsExactly("YES");
        // V8: 읽음 여부는 members 의 기준 번호로만 판단하고 알림 행에는 칸이 없다
        assertThat(query(db, "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='" + db
                + "' AND TABLE_NAME='notifications' AND COLUMN_NAME='is_read'")).containsExactly("0");
    }

    @Test
    @DisplayName("V5 까지만 적용하면 알림 인덱스는 INVISIBLE 이고, V6 에서 VISIBLE 이 된다")
    void notificationIndexIsInvisibleUntilV6() throws Exception {
        String db = "noti_index";
        exec(null, "CREATE DATABASE " + db + " CHARACTER SET utf8mb4");

        migrate(db, "5");
        assertThat(notificationMemberIndexVisibility(db)).containsExactly("NO");
        assertThat(query(db, "SELECT GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) FROM information_schema.STATISTICS "
                + "WHERE TABLE_SCHEMA='" + db + "' AND TABLE_NAME='notifications' AND INDEX_NAME='idx_notifications_member'"))
                .containsExactly("member_id");

        Flyway flyway = migrate(db);
        assertThat(notificationMemberIndexVisibility(db)).containsExactly("YES");
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("8");
    }

    @Test
    @DisplayName("V7: 기존 알림은 전부 읽음 — 기준 번호가 회원별 최신 알림 번호가 되고, 알림 없는 회원은 0 이다")
    void readCursorStartsAtEachMembersLatestNotification() throws Exception {
        String db = "read_cursor";
        exec(null, "CREATE DATABASE " + db + " CHARACTER SET utf8mb4");
        migrate(db, "6");
        for (int i = 1; i <= 3; i++) {
            exec(db, "INSERT INTO members (created_at,updated_at,email,password,nickname,member_user_id,role,status,"
                    + "library_visibility,notification_preferences,email_verified,onboarding_completed,"
                    + "follower_count,following_count,review_count) VALUES (NOW(),NOW(),'m" + i + "@shelfeed.com','x','m" + i + "',"
                    + (900100 + i) + ",'USER','ACTIVE','PUBLIC','{}',b'1',b'1',0,0,0)");
        }
        List<String> ids = query(db, "SELECT member_id FROM members ORDER BY member_user_id");
        // 회원1: 알림 두 건(읽음 섞임), 회원2: 한 건, 회원3: 없음
        for (String[] row : new String[][]{{ids.get(0), "1"}, {ids.get(1), "0"}, {ids.get(0), "0"}}) {
            exec(db, "INSERT INTO notifications (member_id, type, is_read, is_deleted, created_at) VALUES ("
                    + row[0] + ", 'SYSTEM', b'" + row[1] + "', b'0', NOW())");
        }

        migrate(db);

        assertThat(query(db, "SELECT CONCAT(m.member_user_id, ':', (m.notification_read_cursor = "
                + "COALESCE((SELECT MAX(n.notification_id) FROM notifications n WHERE n.member_id = m.member_id), 0))) "
                + "FROM members m ORDER BY m.member_user_id"))
                .containsExactly("900101:1", "900102:1", "900103:1");
        assertThat(query(db, "SELECT notification_read_cursor FROM members WHERE member_user_id = 900103")).containsExactly("0");
    }

    @Test
    @DisplayName("V4: 컬럼이 이미 있는 DB(ddl-auto=update 가 먼저 돈 경우)에서는 값을 보존하고 no-op 이다")
    void viewCountMigrationIsIdempotent() throws Exception {
        String db = "legacy_view_count";
        prepareLegacySchema(db, false);
        // ddl-auto=update 로 컬럼이 이미 만들어진 상태를 흉내 낸다. 쌓여 있던 조회수도 함께.
        exec(db, "ALTER TABLE reviews ADD COLUMN view_count int NOT NULL DEFAULT 0");
        exec(db, "INSERT INTO members (created_at,updated_at,email,password,nickname,member_user_id,role,status,"
                + "library_visibility,notification_preferences,email_verified,onboarding_completed,"
                + "follower_count,following_count,review_count) "
                + "VALUES (NOW(),NOW(),'v@shelfeed.com','x','v',900001,'USER','ACTIVE','PUBLIC','{}',b'1',b'1',0,0,0)");
        exec(db, "INSERT INTO books (created_at,updated_at,isbn13,author,title,aladin_item_id) "
                + "VALUES (NOW(),NOW(),'9788937460449','헤르만 헤세','데미안','176787')");
        exec(db, "INSERT INTO reviews (created_at,updated_at,member_id,book_id,content,rating,is_spoiler,is_deleted,"
                + "review_status,review_visibility,view_count,like_count,comment_count) "
                + "SELECT NOW(),NOW(),m.member_id,b.book_id,'본문',5,b'0',b'0','PUBLISHED','PUBLIC',4242,0,0 "
                + "FROM members m, books b LIMIT 1");

        Flyway flyway = migrate(db);

        // 컬럼은 하나만 남고 쌓여 있던 값이 0 으로 밀리지 않는다
        assertThat(query(db, "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='" + db
                + "' AND TABLE_NAME='reviews' AND COLUMN_NAME='view_count'")).containsExactly("1");
        assertThat(query(db, "SELECT view_count FROM reviews")).containsExactly("4242");
        assertHistoryAndNoRoutine(db, flyway);
    }

    // ---- helpers ----

    /** V1 스키마를 만들고 external_item_id 를 aladin_item_id 로 되돌린다. bothColumns 면 빈 external_item_id 도 추가. */
    private static void prepareLegacySchema(String db, boolean bothColumns) throws Exception {
        exec(null, "CREATE DATABASE " + db + " CHARACTER SET utf8mb4");
        String v1 = new String(RenameAladinItemIdMigrationTest.class.getResourceAsStream("/db/migration/V1__baseline.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        try (Connection con = connect(db); Statement st = con.createStatement()) {
            for (String stmt : v1.split(";\\s*\\n")) {
                String sql = stmt.replaceAll("(?m)^--.*$", "").trim();
                if (!sql.isEmpty()) st.execute(sql);
            }
        }
        exec(db, "ALTER TABLE books RENAME COLUMN external_item_id TO aladin_item_id");
        if (bothColumns) exec(db, "ALTER TABLE books ADD COLUMN external_item_id varchar(50) NULL");
    }

    private static Flyway migrate(String db) {
        return migrate(db, "latest");
    }

    private static Flyway migrate(String db, String target) {
        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl(db), "root", "root")
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .target(target)
                .load();
        flyway.migrate();
        return flyway;
    }

    private static void assertHistoryAndNoRoutine(String db, Flyway flyway) throws Exception {
        MigrationInfo current = flyway.info().current();
        assertThat(current.getVersion().getVersion()).isEqualTo("8");
        List<String> applied = new ArrayList<>();
        for (MigrationInfo mi : flyway.info().applied()) applied.add(mi.getDescription());
        assertThat(applied).contains("<< Flyway Baseline >>", "rename aladin item id", "ensure member user id seq",
                "add review view count", "add notification member index", "make notification member index visible",
                "add notification read cursor", "drop notification is read", "genres seed");
        assertThat(query(db, "SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA='" + db + "'"))
                .containsExactly("0");
        assertThat(query(db, "SELECT COUNT(*) FROM genres")).containsExactly("15");
    }

    private static List<String> notificationMemberIndexVisibility(String db) throws Exception {
        return query(db, "SELECT DISTINCT IS_VISIBLE FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='" + db
                + "' AND TABLE_NAME='notifications' AND INDEX_NAME='idx_notifications_member'");
    }

    private static List<String> columns(String db) throws Exception {
        return query(db, "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='" + db
                + "' AND TABLE_NAME='books' AND COLUMN_NAME LIKE '%item_id' ORDER BY COLUMN_NAME");
    }

    private static List<String> query(String db, String sql) throws Exception {
        List<String> out = new ArrayList<>();
        try (Connection con = connect(db); Statement st = con.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    private static void exec(String db, String sql) throws Exception {
        try (Connection con = connect(db); Statement st = con.createStatement()) { st.execute(sql); }
    }

    private static Connection connect(String db) throws Exception {
        return DriverManager.getConnection(jdbcUrl(db), "root", "root");
    }

    private static String jdbcUrl(String db) {
        String base = MYSQL.getJdbcUrl(); // jdbc:mysql://host:port/test
        String root = base.substring(0, base.lastIndexOf('/') + 1);
        return root + (db == null ? "" : db) + "?allowMultiQueries=false&useSSL=false&allowPublicKeyRetrieval=true";
    }
}
