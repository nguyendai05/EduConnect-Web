package com.educonnect.admin.service;

import com.educonnect.admin.dto.AdminDashboardDTO;
import com.educonnect.admin.dto.AdminDashboardDTO.EscrowMixItem;
import com.educonnect.admin.dto.AdminDashboardDTO.IntegrityCheck;
import com.educonnect.admin.dto.AdminDashboardDTO.MetricCard;
import com.educonnect.admin.dto.AdminDashboardDTO.QueueItem;
import com.educonnect.admin.dto.AdminDashboardDTO.ServiceStatus;
import com.educonnect.admin.dto.AuditLogDTO;
import com.educonnect.admin.dto.OrderStatusCountDTO;
import com.educonnect.admin.dto.RevenueSeriesDTO;
import com.educonnect.admin.dto.RevenueSeriesDTO.Point;
import com.educonnect.admin.dto.RevenueSeriesDTO.ReleaseDay;
import com.educonnect.admin.dto.TutorRevenueDashboardDTO;
import com.educonnect.common.util.DateLabels;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.service.AccountGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DAI-06 (BB10, BB11, A11): dịch vụ thống kê doanh thu, dòng tiền ký quỹ và phân bố trạng thái đơn
 * dùng chung cho Tổng quan quản trị (/admin/dashboard) và tab Doanh thu gia sư (/tutor/manage).
 */
@Service
@Profile("db-dev")
@Transactional(readOnly = true)
public class StatisticsService {
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME_LABEL = DateTimeFormatter.ofPattern("HH:mm");
    private static final LocalDate SEED_FLOOR_DATE = LocalDate.of(2026, 5, 1);
    private static final LocalDate SEED_CEIL_DATE = LocalDate.of(2026, 10, 31);

    private static final List<Map.Entry<String, String>> ORDER_STATUS_DEFS = List.of(
            Map.entry("AWAITING_PAYMENT", "Chờ thanh toán"),
            Map.entry("PAID", "Đã thanh toán"),
            Map.entry("IN_PROGRESS", "Đang thực hiện"),
            Map.entry("COMPLETED", "Hoàn tất"),
            Map.entry("CANCELLATION_PENDING", "Đang chờ hủy"),
            Map.entry("CANCELLED", "Đã hủy"));

    private final AccountGuard guard;
    private final JdbcTemplate jdbc;
    private final AuditLogService auditLogService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public StatisticsService(AccountGuard guard, JdbcTemplate jdbc, AuditLogService auditLogService,
                             ObjectMapper objectMapper, Clock clock) {
        this.guard = guard;
        this.jdbc = jdbc;
        this.auditLogService = auditLogService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** Dữ liệu tổng quan quản trị (/admin/dashboard) — chỉ ADMIN được phép truy cập. */
    public AdminDashboardDTO adminDashboard(AccountPrincipal principal, String from, String to, String metric) {
        guard.require(principal, "ADMIN");

        Instant now = clock.instant();
        String asOfLabel = DateLabels.vietnam(now);
        String asOfTimeLabel = TIME_LABEL.format(now.atZone(VIETNAM));

        long totalUsers = queryLong("SELECT COUNT(*) FROM user_accounts");
        long approvedTutors = queryLong("SELECT COUNT(*) FROM tutor_profiles WHERE review_status = 'APPROVED'");
        long pendingTutors = queryLong("SELECT COUNT(*) FROM tutor_profiles WHERE review_status = 'PENDING'");
        long inReviewOfferings = queryLong("SELECT COUNT(*) FROM offerings WHERE status = 'IN_REVIEW'");
        long publishedOfferings = queryLong("SELECT COUNT(*) FROM offerings WHERE status = 'PUBLISHED'");
        long pendingJobs = queryLong("SELECT COUNT(*) FROM job_posts WHERE status = 'PENDING'");
        long openJobs = queryLong("SELECT COUNT(*) FROM job_posts WHERE status = 'OPEN'");
        long activeContracts = queryLong("SELECT COUNT(*) FROM contracts WHERE status = 'ACTIVE'");
        long openReports = queryLong("SELECT COUNT(*) FROM reports WHERE status IN ('OPEN', 'INVESTIGATING')");

        LocalDateTime overdueCutoff = LocalDateTime.ofInstant(now.minus(Duration.ofHours(4)), ZoneOffset.UTC);
        long overdueJobs = queryLong(
                "SELECT COUNT(*) FROM job_posts WHERE status = 'PENDING' AND created_at <= ?",
                overdueCutoff);

        OldestPendingJob oldestJob = loadOldestPendingJob(now);

        PendingRefundSummary pendingRefunds = loadPendingRefunds();
        ReleaseTotals releaseTotals = loadReleaseTotals(null);
        BigDecimal escrowHeld = loadEscrowBalanceByLedgerKind();
        BigDecimal escrowByContract = loadEscrowBalanceByContracts(null);
        BigDecimal awaitingPayment = queryMoney("SELECT COALESCE(SUM(amount), 0) FROM payments WHERE status = 'PENDING'");

        List<QueueItem> queues = List.of(
                new QueueItem(
                        "tutor",
                        "Hồ sơ gia sư chờ xác minh",
                        "tutor-verification.svg",
                        pendingTutors,
                        "hồ sơ",
                        pendingTutors > 0 ? "Chờ duyệt" : "Đã xử lý hết",
                        pendingTutors > 0 ? "warning" : "success",
                        "Các hồ sơ gia sư đang chờ quyết định trong hàng đợi xác minh.",
                        "Kiểm tra thông tin chuyên môn và chứng chỉ trước khi duyệt.",
                        pendingTutors > 0,
                        "/admin/tutor-review-queue?status=pending",
                        "Xem hàng đợi"),
                new QueueItem(
                        "job",
                        "Tin tìm gia sư & khóa học chờ duyệt",
                        "tutor-search.svg",
                        pendingJobs + inReviewOfferings,
                        "mục",
                        pendingJobs + " tin · " + inReviewOfferings + " khóa học",
                        (pendingJobs + inReviewOfferings) > 0 ? "warning" : "success",
                        "Bao gồm tin tìm gia sư chờ duyệt và khóa học gia sư gửi duyệt.",
                        "Rà soát nội dung trước khi công khai trên danh mục.",
                        (pendingJobs + inReviewOfferings) > 0,
                        "/admin/job-review-queue?status=pending",
                        "Xem hàng đợi"),
                new QueueItem(
                        "report",
                        "Báo cáo & tranh chấp đang mở",
                        "dispute.svg",
                        openReports,
                        "vụ việc",
                        openReports > 0 ? "Cần xử lý" : "Không có tranh chấp",
                        openReports > 0 ? "danger" : "success",
                        "Các báo cáo vi phạm hoặc khiếu nại hợp đồng chưa đóng.",
                        "Có " + AdminDashboardDTO.formatVnd(pendingRefunds.amount()) + " đang trong luồng yêu cầu hoàn tiền.",
                        openReports > 0,
                        "/admin/reports?status=open",
                        "Xem báo cáo"),
                new QueueItem(
                        "payout",
                        "Yêu cầu hoàn tiền / đối soát chờ xử lý",
                        "wallet.svg",
                        pendingRefunds.count(),
                        "yêu cầu",
                        pendingRefunds.count() > 0 ? "Chờ xử lý" : "Đã đối soát",
                        pendingRefunds.count() > 0 ? "warning" : "info",
                        "Tổng " + AdminDashboardDTO.formatVnd(pendingRefunds.amount()) + " từ " + pendingRefunds.count() + " yêu cầu hoàn tiền đang xử lý.",
                        "Đối chiếu trạng thái thanh toán và bút toán sổ cái.",
                        pendingRefunds.count() > 0,
                        "/admin/manage?tab=orders",
                        "Xem đơn đăng ký"),
                new QueueItem(
                        "sla",
                        "Tin tìm gia sư chờ duyệt quá SLA (4 giờ)",
                        "clock.svg",
                        overdueJobs,
                        "tin",
                        oldestJob != null ? "Chờ " + oldestJob.waitHours() + " giờ" : "Không có tin chờ",
                        overdueJobs > 0 ? "info" : "success",
                        oldestJob != null
                                ? "Tin " + oldestJob.code() + " gửi lúc " + oldestJob.submittedLabel() + " đang chờ kiểm duyệt."
                                : "Hàng đợi kiểm duyệt tin đang trống — mọi tin đã được xử lý.",
                        "Ưu tiên xử lý các tin chờ lâu nhất trước.",
                        false,
                        "/admin/job-review-queue?status=pending",
                        "Xem hàng đợi"));

        int urgentCount = (int) queues.stream().filter(QueueItem::urgent).count();

        List<MetricCard> operations = List.of(
                new MetricCard(
                        "users",
                        "Người dùng",
                        "profile.svg",
                        "count",
                        BigDecimal.valueOf(totalUsers),
                        "tài khoản",
                        null,
                        "Tổng số tài khoản người học, gia sư và quản trị viên trên hệ thống.",
                        null,
                        null,
                        "/admin/manage?tab=users",
                        "Xem người dùng"),
                new MetricCard(
                        "tutors",
                        "Hồ sơ gia sư đã duyệt",
                        "verified.svg",
                        "count",
                        BigDecimal.valueOf(approvedTutors),
                        "hồ sơ",
                        null,
                        "Gia sư đã qua kiểm duyệt hồ sơ và đủ điều kiện mở lớp.",
                        null,
                        null,
                        "/admin/tutor-review-queue?status=approved",
                        "Xem hồ sơ gia sư"),
                new MetricCard(
                        "pending-tutor",
                        "Hồ sơ chờ duyệt",
                        "certificate.svg",
                        "count",
                        BigDecimal.valueOf(pendingTutors),
                        "hồ sơ",
                        "warning",
                        "Chờ xác minh thông tin giảng dạy và minh chứng chuyên môn.",
                        pendingTutors > 0 ? "Cần xử lý" : "Đã duyệt hết",
                        pendingTutors > 0 ? "warning" : "success",
                        "/admin/tutor-review-queue?status=pending",
                        "Xem hàng đợi"),
                new MetricCard(
                        "pending-job",
                        "Tin & khóa học chờ duyệt",
                        "tutor-search.svg",
                        "count",
                        BigDecimal.valueOf(pendingJobs + inReviewOfferings),
                        "bản ghi",
                        "warning",
                        pendingJobs + " tin tìm gia sư và " + inReviewOfferings + " khóa học đang chờ duyệt.",
                        (pendingJobs + inReviewOfferings) > 0 ? (pendingJobs + inReviewOfferings) + " mục cần duyệt" : "Trống",
                        (pendingJobs + inReviewOfferings) > 0 ? "warning" : "success",
                        "/admin/job-review-queue?status=pending",
                        "Xem hàng đợi"),
                new MetricCard(
                        "open-posts",
                        "Tin đăng & khóa học đang mở",
                        "calendar.svg",
                        "count",
                        BigDecimal.valueOf(openJobs + publishedOfferings),
                        "niêm yết",
                        null,
                        publishedOfferings + " khóa học công khai · " + openJobs + " tin tìm gia sư đang mở.",
                        null,
                        null,
                        "/admin/manage?tab=offerings",
                        "Xem khóa học"),
                new MetricCard(
                        "contracts",
                        "Hợp đồng đang hoạt động",
                        "receipt.svg",
                        "count",
                        BigDecimal.valueOf(activeContracts),
                        "hợp đồng",
                        null,
                        "Hợp đồng đã thanh toán ký quỹ và đang trong giai đoạn diễn ra buổi học.",
                        "Theo dõi tiến độ",
                        "info",
                        "/admin/audit-logs?group=order",
                        "Xem nhật ký đơn"),
                new MetricCard(
                        "reports",
                        "Báo cáo đang mở",
                        "shield-alert.svg",
                        "count",
                        BigDecimal.valueOf(openReports),
                        "vụ việc",
                        openReports > 0 ? "danger" : null,
                        "Báo cáo vi phạm nội dung hoặc tranh chấp buổi học, hợp đồng.",
                        openReports > 0 ? "Cần xử lý" : "Ổn định",
                        openReports > 0 ? "danger" : "success",
                        "/admin/reports?status=open",
                        "Xem báo cáo"),
                new MetricCard(
                        "payouts",
                        "Hoàn tiền đang xử lý",
                        "wallet.svg",
                        "count",
                        BigDecimal.valueOf(pendingRefunds.count()),
                        "yêu cầu",
                        "warning",
                        "Tổng " + AdminDashboardDTO.formatVnd(pendingRefunds.amount()) + " đang trong trạng thái yêu cầu hoặc đang xử lý hoàn.",
                        pendingRefunds.count() > 0 ? "Chờ đối soát" : "Không tồn đọng",
                        pendingRefunds.count() > 0 ? "warning" : "info",
                        "/admin/manage?tab=orders",
                        "Xem đơn đăng ký"));

        List<MetricCard> finance = List.of(
                new MetricCard(
                        "gmv",
                        "Tổng giá trị đã giải ngân",
                        "payment-copy.svg",
                        "money",
                        releaseTotals.grossReleased(),
                        "VND",
                        "success",
                        "Tổng gross_amount từ " + releaseTotals.count() + " sự kiện giải ngân hợp lệ.",
                        null,
                        null,
                        "/admin/audit-logs?group=order",
                        "Xem nhật ký đơn"),
                new MetricCard(
                        "fee",
                        "Phí nền tảng đã giải ngân",
                        "receipt.svg",
                        "money",
                        releaseTotals.platformFeeReleased(),
                        "VND",
                        null,
                        "Doanh thu phí nền tảng thu được khi giải ngân buổi học.",
                        null,
                        null,
                        "/admin/manage?tab=orders",
                        "Xem đơn đã đối soát"),
                new MetricCard(
                        "escrow",
                        "Ký quỹ đang giữ",
                        "lock.svg",
                        "money",
                        escrowHeld,
                        "VND",
                        null,
                        "Số dư thực tế đang giữ trên các tài khoản ký quỹ (ESCROW).",
                        null,
                        null,
                        "/admin/reports?status=open",
                        "Xem báo cáo liên quan"),
                new MetricCard(
                        "released",
                        "Đã giải ngân cho gia sư",
                        "check-double.svg",
                        "money",
                        releaseTotals.tutorNetReleased(),
                        "VND",
                        "success",
                        "Tổng phần thực nhận đã cộng vào ví khả dụng của gia sư.",
                        null,
                        null,
                        "/admin/manage?tab=orders",
                        "Xem chi tiết đơn"));

        RevenueSeriesDTO revenueSeries = buildRevenueSeries(null, from, to, metric, "platformFeeReleased");
        List<OrderStatusCountDTO> orderStatuses = loadOrderStatuses(null);

        BigDecimal escrowMixTotal = releaseTotals.tutorNetReleased()
                .add(escrowHeld)
                .add(awaitingPayment)
                .add(pendingRefunds.amount());

        List<EscrowMixItem> escrowMix = List.of(
                new EscrowMixItem("released", "Đã giải ngân (tutorNetReleased)", releaseTotals.tutorNetReleased(), escrowMixTotal),
                new EscrowMixItem("held", "Đang ký quỹ (escrowHeld)", escrowHeld, escrowMixTotal),
                new EscrowMixItem("awaiting", "Phiên thanh toán đang chờ", awaitingPayment, escrowMixTotal),
                new EscrowMixItem("disputed", "Đang chờ hoàn tiền", pendingRefunds.amount(), escrowMixTotal));

        List<IntegrityCheck> integrityChecks = buildIntegrityChecks(escrowHeld, escrowByContract, releaseTotals.count());
        int integrityPassed = (int) integrityChecks.stream().filter(IntegrityCheck::passed).count();

        List<ServiceStatus> services = List.of(
                new ServiceStatus("Task tự động xác nhận & giải ngân 48 giờ", "Bình thường", "success", true),
                new ServiceStatus("Luồng kiểm duyệt hồ sơ, khóa học & tin đăng", "Đang chạy", "info", true),
                new ServiceStatus("Đối soát sổ cái bút toán kép (Ledger & Escrow)", integrityPassed == integrityChecks.size() ? "Khớp 100%" : "Cần kiểm tra",
                        integrityPassed == integrityChecks.size() ? "success" : "danger",
                        integrityPassed == integrityChecks.size()),
                new ServiceStatus("Cổng xác thực Webhook thanh toán PayOS", "Sẵn sàng", "info", true));

        List<AuditLogDTO.Row> recentActivities = auditLogService
                .load(principal, "all", "", "all", "all", "", "", "newest", 0)
                .rows()
                .stream()
                .limit(6)
                .toList();

        Map<String, Long> sidebarCounts = new LinkedHashMap<>();
        sidebarCounts.put("/admin/tutor-review-queue", pendingTutors);
        sidebarCounts.put("/admin/job-review-queue", pendingJobs);
        sidebarCounts.put("/admin/reports", openReports);
        sidebarCounts.put("/admin/payout-requests", pendingRefunds.count());

        return new AdminDashboardDTO(
                asOfLabel,
                asOfTimeLabel,
                urgentCount,
                queues,
                operations,
                finance,
                revenueSeries.from(),
                revenueSeries.to(),
                revenueSeries.metric(),
                revenueSeries,
                orderStatuses,
                escrowMix,
                escrowMixTotal,
                integrityChecks,
                integrityPassed,
                services,
                recentActivities,
                toJson(revenueSeries.dailyEvents()),
                toJson(revenueSeries),
                toJson(orderStatuses),
                toJson(sidebarCounts));
    }

    /** Dữ liệu tab Doanh thu của gia sư trên /tutor/manage — chỉ TUTOR xem được dữ liệu của chính mình. */
    public TutorRevenueDashboardDTO tutorRevenue(AccountPrincipal principal, String from, String to, String metric) {
        guard.require(principal, "TUTOR");
        Long tutorId = principal.getId();

        ReleaseTotals releaseTotals = loadReleaseTotals(tutorId);
        BigDecimal escrowHeld = loadEscrowBalanceByContracts(tutorId);
        BigDecimal plannedNet = loadTutorPlannedNet(tutorId);
        BigDecimal refundedGross = queryMoney("""
                SELECT COALESCE(SUM(rf.amount), 0)
                FROM refunds rf
                JOIN contracts c ON c.id = rf.contract_id
                WHERE c.tutor_id = ? AND rf.status = 'SUCCEEDED'
                """, tutorId);
        BigDecimal walletAvailable = queryMoney("""
                SELECT COALESCE(SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount ELSE -le.amount END), 0)
                FROM wallets w
                LEFT JOIN ledger_entries le ON le.ledger_account_id = w.ledger_account_id
                WHERE w.user_id = ?
                """, tutorId);

        String feeRateLabel = loadFeeRateLabel(tutorId);
        RevenueSeriesDTO series = buildRevenueSeries(tutorId, from, to, metric, "tutorNetReleased");
        List<OrderStatusCountDTO> orderStatuses = loadOrderStatuses(tutorId);

        return new TutorRevenueDashboardDTO(
                releaseTotals.grossReleased(),
                releaseTotals.tutorNetReleased(),
                releaseTotals.platformFeeReleased(),
                feeRateLabel,
                escrowHeld,
                plannedNet,
                refundedGross,
                walletAvailable,
                series.from(),
                series.to(),
                series.metric(),
                series,
                orderStatuses,
                toJson(series.dailyEvents()),
                toJson(series),
                toJson(orderStatuses));
    }

    /**
     * Xây dựng chuỗi doanh thu/phí/số buổi theo ngày từ bảng releases.
     * Nếu from > to hoặc sai định dạng ngày, trả invalid=true và invalidReason="from-after-to".
     */
    public RevenueSeriesDTO buildRevenueSeries(Long tutorId, String from, String to, String metric, String defaultMetric) {
        String safeMetric = normalizeMetric(metric, defaultMetric);
        String metricLabel = metricLabel(safeMetric);
        String unit = "count".equals(safeMetric) ? "buổi" : "đ";

        LocalDate todayVn = LocalDate.now(clock.withZone(VIETNAM));
        LocalDate defaultToDate = todayVn.isAfter(SEED_CEIL_DATE) ? todayVn : SEED_CEIL_DATE;

        String effectiveFrom = (from == null || from.isBlank()) ? SEED_FLOOR_DATE.toString() : from.strip();
        String effectiveTo = (to == null || to.isBlank()) ? defaultToDate.toString() : to.strip();

        List<ReleaseDay> allDailyEvents = loadDailyReleaseEvents(tutorId);

        LocalDate fromDate;
        LocalDate toDate;
        try {
            fromDate = LocalDate.parse(effectiveFrom);
            toDate = LocalDate.parse(effectiveTo);
        } catch (DateTimeParseException ex) {
            return new RevenueSeriesDTO(
                    safeMetric,
                    metricLabel,
                    unit,
                    effectiveFrom,
                    effectiveTo,
                    true,
                    "from-after-to",
                    BigDecimal.ZERO,
                    List.of(),
                    allDailyEvents);
        }

        if (fromDate.isAfter(toDate)) {
            return new RevenueSeriesDTO(
                    safeMetric,
                    metricLabel,
                    unit,
                    effectiveFrom,
                    effectiveTo,
                    true,
                    "from-after-to",
                    BigDecimal.ZERO,
                    List.of(),
                    allDailyEvents);
        }

        String fromKey = fromDate.toString();
        String toKey = toDate.toString();

        List<Point> rows = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;

        for (ReleaseDay day : allDailyEvents) {
            if (day.key().compareTo(fromKey) < 0 || day.key().compareTo(toKey) > 0) {
                continue;
            }
            BigDecimal val = switch (safeMetric) {
                case "grossReleased" -> day.grossReleased();
                case "platformFeeReleased" -> day.platformFeeReleased();
                case "count" -> BigDecimal.valueOf(day.count());
                default -> day.tutorNetReleased();
            };
            rows.add(new Point(day.key(), day.label(), val));
            total = total.add(val);
        }

        return new RevenueSeriesDTO(
                safeMetric,
                metricLabel,
                unit,
                fromKey,
                toKey,
                false,
                null,
                total,
                rows,
                allDailyEvents);
    }

    /** Phân bố trạng thái đơn đăng ký cho toàn hệ thống (tutorId == null) hoặc của một gia sư (tutorId != null). */
    public List<OrderStatusCountDTO> loadOrderStatuses(Long tutorId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Map.Entry<String, String> def : ORDER_STATUS_DEFS) {
            counts.put(def.getKey(), 0L);
        }

        if (tutorId == null) {
            jdbc.query("SELECT status, COUNT(*) AS total FROM orders GROUP BY status", rs -> {
                String status = rs.getString("status");
                long count = rs.getLong("total");
                if (counts.containsKey(status)) {
                    counts.put(status, count);
                }
            });
        } else {
            jdbc.query("""
                    SELECT o.status, COUNT(*) AS total
                    FROM contracts c
                    JOIN order_items oi ON oi.id = c.order_item_id
                    JOIN orders o ON o.id = oi.order_id
                    WHERE c.tutor_id = ?
                    GROUP BY o.status
                    """, rs -> {
                String status = rs.getString("status");
                long count = rs.getLong("total");
                if (counts.containsKey(status)) {
                    counts.put(status, count);
                }
            }, tutorId);
        }

        return ORDER_STATUS_DEFS.stream()
                .map(def -> new OrderStatusCountDTO(def.getKey(), def.getValue(), counts.getOrDefault(def.getKey(), 0L)))
                .toList();
    }

    private List<ReleaseDay> loadDailyReleaseEvents(Long tutorId) {
        String sql = tutorId == null
                ? "SELECT r.gross_amount, r.tutor_net_amount, r.fee_amount, r.released_at FROM releases r ORDER BY r.released_at ASC, r.id ASC"
                : """
                  SELECT r.gross_amount, r.tutor_net_amount, r.fee_amount, r.released_at
                  FROM releases r
                  JOIN contracts c ON c.id = r.contract_id
                  WHERE c.tutor_id = ?
                  ORDER BY r.released_at ASC, r.id ASC
                  """;

        Map<LocalDate, DailyAccumulator> byDate = new LinkedHashMap<>();
        if (tutorId == null) {
            jdbc.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs -> accumulateReleaseRow(byDate,
                    rs.getBigDecimal("gross_amount"),
                    rs.getBigDecimal("tutor_net_amount"),
                    rs.getBigDecimal("fee_amount"),
                    rs.getObject("released_at", LocalDateTime.class)));
        } else {
            jdbc.query(sql, (org.springframework.jdbc.core.RowCallbackHandler) rs -> accumulateReleaseRow(byDate,
                    rs.getBigDecimal("gross_amount"),
                    rs.getBigDecimal("tutor_net_amount"),
                    rs.getBigDecimal("fee_amount"),
                    rs.getObject("released_at", LocalDateTime.class)), tutorId);
        }

        return byDate.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> {
                    LocalDate date = entry.getKey();
                    DailyAccumulator acc = entry.getValue();
                    return new ReleaseDay(
                            date.toString(),
                            DAY_LABEL.format(date),
                            acc.gross,
                            acc.net,
                            acc.fee,
                            acc.count);
                })
                .toList();
    }

    private static void accumulateReleaseRow(Map<LocalDate, DailyAccumulator> byDate,
                                             BigDecimal gross, BigDecimal net, BigDecimal fee,
                                             LocalDateTime releasedAtUtc) {
        if (releasedAtUtc == null) return;
        LocalDate vnDate = releasedAtUtc.toInstant(ZoneOffset.UTC).atZone(VIETNAM).toLocalDate();
        DailyAccumulator acc = byDate.computeIfAbsent(vnDate, d -> new DailyAccumulator());
        acc.gross = acc.gross.add(gross == null ? BigDecimal.ZERO : gross);
        acc.net = acc.net.add(net == null ? BigDecimal.ZERO : net);
        acc.fee = acc.fee.add(fee == null ? BigDecimal.ZERO : fee);
        acc.count += 1L;
    }

    private static final class DailyAccumulator {
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal fee = BigDecimal.ZERO;
        long count = 0L;
    }

    private record ReleaseTotals(long count, BigDecimal grossReleased, BigDecimal tutorNetReleased, BigDecimal platformFeeReleased) {}

    private ReleaseTotals loadReleaseTotals(Long tutorId) {
        if (tutorId == null) {
            return jdbc.queryForObject("""
                    SELECT COUNT(*) AS cnt,
                           COALESCE(SUM(gross_amount), 0) AS gross_amt,
                           COALESCE(SUM(tutor_net_amount), 0) AS net_amt,
                           COALESCE(SUM(fee_amount), 0) AS fee_amt
                    FROM releases
                    """, (rs, rowNum) -> new ReleaseTotals(
                    rs.getLong("cnt"),
                    rs.getBigDecimal("gross_amt"),
                    rs.getBigDecimal("net_amt"),
                    rs.getBigDecimal("fee_amt")));
        }
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS cnt,
                       COALESCE(SUM(r.gross_amount), 0) AS gross_amt,
                       COALESCE(SUM(r.tutor_net_amount), 0) AS net_amt,
                       COALESCE(SUM(r.fee_amount), 0) AS fee_amt
                FROM releases r
                JOIN contracts c ON c.id = r.contract_id
                WHERE c.tutor_id = ?
                """, (rs, rowNum) -> new ReleaseTotals(
                rs.getLong("cnt"),
                rs.getBigDecimal("gross_amt"),
                rs.getBigDecimal("net_amt"),
                rs.getBigDecimal("fee_amt")), tutorId);
    }

    private BigDecimal loadEscrowBalanceByLedgerKind() {
        return queryMoney("""
                SELECT COALESCE(SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount ELSE -le.amount END), 0)
                FROM ledger_accounts la
                LEFT JOIN ledger_entries le ON le.ledger_account_id = la.id
                WHERE la.account_kind = 'ESCROW'
                """);
    }

    private BigDecimal loadEscrowBalanceByContracts(Long tutorId) {
        if (tutorId == null) {
            return queryMoney("""
                    SELECT COALESCE(SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount ELSE -le.amount END), 0)
                    FROM contracts c
                    JOIN escrow_accounts ea ON ea.contract_id = c.id
                    LEFT JOIN ledger_entries le ON le.ledger_account_id = ea.ledger_account_id
                    """);
        }
        return queryMoney("""
                SELECT COALESCE(SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount ELSE -le.amount END), 0)
                FROM contracts c
                JOIN escrow_accounts ea ON ea.contract_id = c.id
                LEFT JOIN ledger_entries le ON le.ledger_account_id = ea.ledger_account_id
                WHERE c.tutor_id = ?
                """, tutorId);
    }

    private BigDecimal loadTutorPlannedNet(Long tutorId) {
        return queryMoney("""
                SELECT COALESCE(SUM(
                    CASE
                        WHEN c.status = 'AWAITING_PAYMENT' THEN ROUND(oi.line_total * (1 - oi.fee_rate_snapshot), 0)
                        WHEN c.status = 'ACTIVE' THEN ROUND(GREATEST(COALESCE(eb.bal, 0), 0) * (1 - oi.fee_rate_snapshot), 0)
                        ELSE 0
                    END
                ), 0)
                FROM contracts c
                JOIN order_items oi ON oi.id = c.order_item_id
                LEFT JOIN (
                    SELECT ea.contract_id,
                           COALESCE(SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount ELSE -le.amount END), 0) AS bal
                    FROM escrow_accounts ea
                    LEFT JOIN ledger_entries le ON le.ledger_account_id = ea.ledger_account_id
                    GROUP BY ea.contract_id
                ) eb ON eb.contract_id = c.id
                WHERE c.tutor_id = ? AND c.status IN ('AWAITING_PAYMENT', 'ACTIVE')
                """, tutorId);
    }

    private String loadFeeRateLabel(Long tutorId) {
        BigDecimal avgRate = jdbc.queryForObject("""
                SELECT COALESCE(AVG(oi.fee_rate_snapshot), 0.100000)
                FROM contracts c
                JOIN order_items oi ON oi.id = c.order_item_id
                WHERE c.tutor_id = ?
                """, BigDecimal.class, tutorId);
        BigDecimal pct = (avgRate == null ? new BigDecimal("0.10") : avgRate)
                .multiply(BigDecimal.valueOf(100))
                .setScale(0, RoundingMode.HALF_UP);
        return pct.toPlainString() + "% (theo hợp đồng)";
    }

    private record PendingRefundSummary(long count, BigDecimal amount) {}

    private PendingRefundSummary loadPendingRefunds() {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS cnt, COALESCE(SUM(amount), 0) AS amt
                FROM refunds
                WHERE status IN ('REQUESTED', 'PROCESSING')
                """, (rs, rowNum) -> new PendingRefundSummary(
                rs.getLong("cnt"),
                rs.getBigDecimal("amt")));
    }

    private record OldestPendingJob(String code, String submittedLabel, long waitHours) {}

    private OldestPendingJob loadOldestPendingJob(Instant now) {
        List<OldestPendingJob> list = jdbc.query("""
                SELECT public_code, created_at
                FROM job_posts
                WHERE status = 'PENDING'
                ORDER BY created_at ASC
                LIMIT 1
                """, (rs, rowNum) -> {
            String code = rs.getString("public_code");
            Instant created = rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC);
            long hours = Math.max(0L, Duration.between(created, now).toHours());
            return new OldestPendingJob(code, TIME_LABEL.format(created.atZone(VIETNAM)), hours);
        });
        return list.isEmpty() ? null : list.get(0);
    }

    private List<IntegrityCheck> buildIntegrityChecks(BigDecimal escrowHeld, BigDecimal escrowByContract, long releaseCount) {
        long walletCount = queryLong("SELECT COUNT(*) FROM wallets");
        long negativeCount = queryLong("""
                SELECT COUNT(*) FROM (
                    SELECT la.id,
                           COALESCE(SUM(CASE WHEN le.entry_side = 'CREDIT' THEN le.amount ELSE -le.amount END), 0) AS bal
                    FROM ledger_accounts la
                    LEFT JOIN ledger_entries le ON le.ledger_account_id = la.id
                    WHERE la.account_kind IN ('USER_WALLET', 'ESCROW')
                    GROUP BY la.id
                    HAVING bal < 0
                ) neg
                """);
        long unbalancedReleases = queryLong("""
                SELECT COUNT(*)
                FROM releases
                WHERE gross_amount <> tutor_net_amount + fee_amount
                """);
        BigDecimal escrowDelta = escrowHeld.subtract(escrowByContract).abs();

        return List.of(
                new IntegrityCheck(
                        "1. Không có số dư âm",
                        negativeCount == 0 ? "Đạt" : negativeCount + " tài khoản âm",
                        negativeCount == 0 ? "success" : "danger",
                        "Kiểm tra toàn bộ tài khoản ví người dùng và ký quỹ trên sổ cái.",
                        negativeCount + " tài khoản bất thường trên tổng " + walletCount + " ví"),
                new IntegrityCheck(
                        "2. Ký quỹ khớp giữa hai đường tính",
                        escrowDelta.signum() == 0 ? "Đạt" : "Lệch " + AdminDashboardDTO.formatVnd(escrowDelta),
                        escrowDelta.signum() == 0 ? "success" : "danger",
                        "Đối chiếu tổng số dư tài khoản ESCROW và tổng ký quỹ theo từng hợp đồng.",
                        "Theo sổ cái: " + AdminDashboardDTO.formatVnd(escrowHeld)
                                + " · Theo hợp đồng: " + AdminDashboardDTO.formatVnd(escrowByContract)),
                new IntegrityCheck(
                        "3. gross = net + fee",
                        unbalancedReleases == 0 ? "Đạt" : unbalancedReleases + " release lệch",
                        unbalancedReleases == 0 ? "success" : "danger",
                        "Mọi bản ghi giải ngân bảo toàn bất biến tổng tiền = thực nhận gia sư + phí nền tảng.",
                        releaseCount + " sự kiện giải ngân, " + unbalancedReleases + " lệch bất biến"));
    }

    private long queryLong(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    private BigDecimal queryMoney(String sql, Object... args) {
        BigDecimal value = jdbc.queryForObject(sql, BigDecimal.class, args);
        return value == null ? BigDecimal.ZERO : value;
    }

    private static String normalizeMetric(String metric, String fallback) {
        if (metric == null || metric.isBlank()) {
            return fallback;
        }
        String trimmed = metric.strip();
        return switch (trimmed) {
            case "tutorNetReleased", "platformFeeReleased", "grossReleased", "count" -> trimmed;
            default -> fallback;
        };
    }

    private static String metricLabel(String metric) {
        return switch (metric) {
            case "platformFeeReleased" -> "Phí nền tảng";
            case "grossReleased" -> "Tổng giải ngân (GMV)";
            case "count" -> "Số buổi giải ngân";
            default -> "Thực nhận gia sư";
        };
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ignored) {
            return "[]";
        }
    }
}
