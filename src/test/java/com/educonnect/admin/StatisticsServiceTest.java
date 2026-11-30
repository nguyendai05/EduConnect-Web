package com.educonnect.admin;

import com.educonnect.admin.dto.AuditLogDTO;
import com.educonnect.admin.dto.OrderStatusCountDTO;
import com.educonnect.admin.dto.RevenueSeriesDTO;
import com.educonnect.admin.dto.TutorRevenueDashboardDTO;
import com.educonnect.admin.service.AuditLogService;
import com.educonnect.admin.service.StatisticsService;
import com.educonnect.common.exception.ServiceProblem;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.user.service.AccountGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** DAI-06 (BB10, BB11, A11): kiểm thử đơn vị cho StatisticsService và các DTO thống kê/biểu đồ. */
class StatisticsServiceTest {

    private AccountGuard guard;
    private JdbcTemplate jdbc;
    private AuditLogService auditLogService;
    private StatisticsService service;

    private AccountPrincipal adminPrincipal;
    private AccountPrincipal tutorPrincipal;
    private AccountPrincipal learnerPrincipal;

    @BeforeEach
    void setUp() {
        guard = mock(AccountGuard.class);
        jdbc = mock(JdbcTemplate.class);
        auditLogService = mock(AuditLogService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-10-20T09:30:00Z"), ZoneOffset.UTC);
        service = new StatisticsService(guard, jdbc, auditLogService, new ObjectMapper(), clock);

        adminPrincipal = new AccountPrincipal(new UserAccount(100L, "admin@example.test", "{noop}x", "Admin", "ACTIVE", true, 0L, Set.of("ADMIN")));
        tutorPrincipal = new AccountPrincipal(new UserAccount(201L, "tutor@example.test", "{noop}x", "Gia sư", "ACTIVE", true, 0L, Set.of("TUTOR")));
        learnerPrincipal = new AccountPrincipal(new UserAccount(301L, "learner@example.test", "{noop}x", "Học viên", "ACTIVE", true, 0L, Set.of("LEARNER")));

        doThrow(ServiceProblem.forbidden("Chỉ quản trị viên được truy cập"))
                .when(guard).require(eq(learnerPrincipal), eq("ADMIN"));
        doThrow(ServiceProblem.forbidden("Chỉ quản trị viên được truy cập"))
                .when(guard).require(eq(tutorPrincipal), eq("ADMIN"));
        doThrow(ServiceProblem.forbidden("Chỉ gia sư được truy cập"))
                .when(guard).require(eq(learnerPrincipal), eq("TUTOR"));
    }

    @Test
    void tutorRevenueDtoFormatsVndAndComputesOrderTotalsSafely() {
        var empty = TutorRevenueDashboardDTO.empty();
        assertEquals(BigDecimal.ZERO, empty.grossReleased());
        assertEquals(BigDecimal.ZERO, empty.tutorNetReleased());
        assertEquals(BigDecimal.ZERO, empty.platformFeeReleased());
        assertEquals(0L, empty.totalOrders());
        assertEquals("0", empty.grossReleasedLabel());
        assertEquals("1.250.000 ₫", TutorRevenueDashboardDTO.formatVnd(new BigDecimal("1250000")));

        var statuses = List.of(
                new OrderStatusCountDTO("AWAITING_PAYMENT", "Chờ thanh toán", 2L),
                new OrderStatusCountDTO("COMPLETED", "Hoàn tất", 5L));
        var dto = new TutorRevenueDashboardDTO(
                new BigDecimal("1000000"),
                new BigDecimal("900000"),
                new BigDecimal("100000"),
                "10% (theo hợp đồng)",
                new BigDecimal("500000"),
                new BigDecimal("450000"),
                BigDecimal.ZERO,
                new BigDecimal("900000"),
                "2026-05-01",
                "2026-10-31",
                "tutorNetReleased",
                RevenueSeriesDTO.empty(),
                statuses,
                "[]",
                "{}",
                "[]");

        assertEquals(7L, dto.totalOrders());
        assertEquals(dto.grossReleased(), dto.tutorNetReleased().add(dto.platformFeeReleased()));
        assertEquals("1.000.000", dto.grossReleasedLabel());
        assertEquals("900.000", dto.tutorNetReleasedLabel());
        assertEquals("100.000", dto.platformFeeReleasedLabel());
    }

    @Test
    void buildRevenueSeriesAggregatesDailyAndRejectsFromAfterTo() throws Exception {
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);

            when(rs.getBigDecimal("gross_amount")).thenReturn(new BigDecimal("650025"), new BigDecimal("1100025"));
            when(rs.getBigDecimal("tutor_net_amount")).thenReturn(new BigDecimal("585022"), new BigDecimal("990022"));
            when(rs.getBigDecimal("fee_amount")).thenReturn(new BigDecimal("65003"), new BigDecimal("110003"));
            when(rs.getObject("released_at", LocalDateTime.class)).thenReturn(
                    LocalDateTime.of(2026, 5, 10, 10, 0),
                    LocalDateTime.of(2026, 10, 3, 10, 0));

            handler.processRow(rs);
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class));

        RevenueSeriesDTO feeSeries = service.buildRevenueSeries(null, "2026-05-01", "2026-10-31", "platformFeeReleased", "platformFeeReleased");
        assertFalse(feeSeries.invalid());
        assertEquals(2, feeSeries.rows().size());
        assertEquals(new BigDecimal("175006"), feeSeries.total());
        assertEquals("đ", feeSeries.unit());

        RevenueSeriesDTO countSeries = service.buildRevenueSeries(null, "2026-10-01", "2026-10-31", "count", "tutorNetReleased");
        assertFalse(countSeries.invalid());
        assertEquals(1, countSeries.rows().size());
        assertEquals(BigDecimal.ONE, countSeries.total());
        assertEquals("buổi", countSeries.unit());

        RevenueSeriesDTO invalidRange = service.buildRevenueSeries(null, "2026-10-31", "2026-05-01", "tutorNetReleased", "tutorNetReleased");
        assertTrue(invalidRange.invalid());
        assertEquals("from-after-to", invalidRange.invalidReason());
        assertTrue(invalidRange.rows().isEmpty());
        assertEquals(BigDecimal.ZERO, invalidRange.total());
    }

    @Test
    void roleIsolationAndDashboardInvariantsAreEnforced() {
        assertThrows(ServiceProblem.class, () -> service.adminDashboard(learnerPrincipal, null, null, null));
        assertThrows(ServiceProblem.class, () -> service.adminDashboard(tutorPrincipal, null, null, null));
        assertThrows(ServiceProblem.class, () -> service.tutorRevenue(learnerPrincipal, null, null, null));

        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any())).thenReturn(0L);
        when(jdbc.queryForObject(anyString(), eq(BigDecimal.class))).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(anyString(), eq(BigDecimal.class), any())).thenReturn(new BigDecimal("0.100000"));
        when(jdbc.query(anyString(), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.queryForObject(contains("FROM releases"), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("cnt")).thenReturn(2L);
            when(rs.getBigDecimal("gross_amt")).thenReturn(new BigDecimal("1750050"));
            when(rs.getBigDecimal("net_amt")).thenReturn(new BigDecimal("1575044"));
            when(rs.getBigDecimal("fee_amt")).thenReturn(new BigDecimal("175006"));
            return mapper.mapRow(rs, 0);
        });
        when(jdbc.queryForObject(contains("FROM refunds"), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getLong("cnt")).thenReturn(1L);
            when(rs.getBigDecimal("amt")).thenReturn(new BigDecimal("500000"));
            return mapper.mapRow(rs, 0);
        });
        when(auditLogService.load(any(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyInt()))
                .thenReturn(new AuditLogDTO("all", "", "all", "all", "", "", "newest", List.of(), 0, 10, 0L, Map.of()));

        var dashboard = service.adminDashboard(adminPrincipal, "2026-05-01", "2026-10-31", "platformFeeReleased");
        assertNotNull(dashboard);
        assertEquals(6, dashboard.orderStatuses().size());
        assertEquals(3, dashboard.integrityChecks().size());
        assertEquals(3, dashboard.integrityPassed());
    }
}
