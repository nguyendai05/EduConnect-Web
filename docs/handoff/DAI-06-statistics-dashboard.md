# Bàn giao DAI-06 — Thống kê & Biểu đồ cột / tròn (`BB10`, `BB11`, `A11`)

## 1. Phạm vi hoàn thành
- **`BB10` — Thống kê doanh thu / số lượng theo thời gian (Biểu đồ cột)**:
  - Tổng hợp theo ngày từ bảng `releases` (`gross_amount`, `tutor_net_amount`, `fee_amount`, số đợt giải ngân) theo múi giờ `Asia/Ho_Chi_Minh`.
  - Hỗ trợ chọn khoảng ngày (`from` / `to`) và chỉ số (`tutorNetReleased`, `platformFeeReleased`, `grossReleased`, `count`).
  - Bảo toàn bất biến `grossReleased = tutorNetReleased + platformFeeReleased`.
  - Khi `from > to`, hệ thống trả trạng thái `invalid = true`, `invalidReason = "from-after-to"` (HTTP `400` trên server + cảnh báo `role="alert"` trên biểu đồ), tuyệt đối không tự động đảo ngược khoảng ngày.
- **`BB11` — Phân bố theo trạng thái đơn (Biểu đồ tròn)**:
  - Tổng hợp phân bố 6 trạng thái đơn (`AWAITING_PAYMENT`, `PAID`, `IN_PROGRESS`, `COMPLETED`, `CANCELLATION_PENDING`, `CANCELLED`) cho toàn hệ thống (`/admin/dashboard`) và theo từng gia sư (`/tutor/manage`).
  - Render biểu đồ tròn/donut bằng SVG (`stroke-dasharray`) kèm chú giải và bảng số liệu accessible (`<table>`), xử lý an toàn trường hợp `total = 0` (không phát sinh `NaN`/`Infinity`).
- **`/admin/dashboard` (`DashboardPageController`, `dashboard.html`, `dashboard.js`)**:
  - Chuyển sang `@Profile("db-dev")`, kiểm quyền `ROLE_ADMIN` tại `StatisticsService.adminDashboard(...)`.
  - Gỡ bỏ toàn bộ `preview-scripts` (`fixtures`, `store`, `tutor-review-data`, `payout-data`) và tắt `previewBanner`.
  - Hiển thị hàng đợi vận hành, 8 thẻ chỉ số vận hành, 4 thẻ tài chính, biểu đồ cột `BB10`, biểu đồ tròn `BB11`, cơ cấu dòng tiền ký quỹ, 3 kiểm tra toàn vẹn sổ cái thực tế và 6 hoạt động hệ thống gần nhất từ `AuditLogService`.
- **Hợp đồng bàn giao `A11` (`fragments/tutor-revenue :: panel`)**:
  - Cung cấp `TutorRevenueAdvice` (`@ControllerAdvice(assignableTypes = TutorManagePageController.class)`) tự động gắn `@ModelAttribute("tutorRevenue")` (`TutorRevenueDashboardDTO`).
  - Gia sư chỉ đọc được số liệu doanh thu, ký quỹ, dự kiến giải ngân, hoàn tiền, số dư ví khả dụng và đơn đăng ký của chính mình (`principal.getId()`).
  - Nhúng trực tiếp `<th:block th:replace="~{fragments/tutor-revenue :: panel}"></th:block>` vào `#tm-panel-revenue` trên `src/main/resources/templates/pages/tutor/manage.html`.

## 2. Danh sách file chính
- `src/main/java/com/educonnect/admin/dto/OrderStatusCountDTO.java`
- `src/main/java/com/educonnect/admin/dto/RevenueSeriesDTO.java`
- `src/main/java/com/educonnect/admin/dto/TutorRevenueDashboardDTO.java`
- `src/main/java/com/educonnect/admin/dto/AdminDashboardDTO.java`
- `src/main/java/com/educonnect/admin/service/StatisticsService.java`
- `src/main/java/com/educonnect/admin/web/DashboardPageController.java`
- `src/main/java/com/educonnect/admin/web/TutorRevenueAdvice.java`
- `src/main/resources/templates/fragments/tutor-revenue.html`
- `src/main/resources/templates/pages/admin/dashboard.html`
- `src/main/resources/static/js/pages/admin/dashboard.js`
- `src/main/resources/static/js/core/charts.js`
