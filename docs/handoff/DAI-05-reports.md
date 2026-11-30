# Bàn giao DAI-05 — Báo cáo vi phạm & xử lý tranh chấp (`TC05`, hợp đồng `A09`)

## Phạm vi đã hoàn thành

1. **Nghiệp vụ phía người gửi (`A09`) — `ReportService`, `ReportController`, `ReportModelAdvice`**
   - Tài khoản `LEARNER` / `TUTOR` đang hoạt động (`AccountGuard.require(principal, null)`) có thể gửi báo cáo vi phạm tại:
     - Trang chuyên biệt [`/reports`](file:///d:/project%20ca%20nhan/TMDT-WEB/src/main/java/com/educonnect/report/web/ReportController.java) (và xem chi tiết tiến độ/kết luận tại `/reports/detail?id=...`).
     - Khối tích hợp trực tiếp trong chi tiết hợp đồng [`fragments/report-section.html`](file:///d:/project%20ca%20nhan/TMDT-WEB/src/main/resources/templates/fragments/report-section.html) (gắn vào `fragments/contract-info.html` cho cả học viên và gia sư).
     - Nút **Báo cáo vi phạm** trên hồ sơ gia sư công khai [`pages/tutor/profile.html`](file:///d:/project%20ca%20nhan/TMDT-WEB/src/main/resources/templates/pages/tutor/profile.html) (dành cho người dùng đăng nhập khác chính gia sư đó).
   - Quy tắc kiểm tra:
     - Chặn tự báo cáo chính mình (`400`, khớp `ck_report_self`).
     - Khi gắn `relatedContractId`, kiểm tra người gửi phải là học viên hoặc gia sư của hợp đồng (`403` nếu là người ngoài) và đối tượng bị báo cáo khớp với đối tác còn lại (`400` nếu sai).
     - Lý do hợp lệ theo `ReportReason` (`CONTENT`, `CONDUCT`, `PAYMENT`, `NO_SHOW`, `OTHER`), mô tả `10–2.000` ký tự.
     - Đính kèm tối đa 5 tệp minh chứng (`PDF`, `PNG`, `JPG`, ≤ 5 MB/tệp) qua `PrivateFileService` (`FilePurpose.REPORT_EVIDENCE`) và `report_evidence`; chỉ người gửi và `ADMIN` mở được qua `/files/private/{id}` (`404` với người khác).

2. **Nghiệp vụ quản trị (`/admin/reports`, `/admin/report-detail`) — `ReportPageController`, `ReportService`**
   - Toàn bộ trang `pages/admin/reports.html` và `pages/admin/report-detail.html` chuyển sang Thymeleaf render dữ liệu thật từ MySQL (`preview = false`), bỏ toàn bộ script mock preview.
   - Hàng đợi `/admin/reports` hỗ trợ lọc theo trạng thái (`all`/`OPEN`/`INVESTIGATING`/`RESOLVED`/`DISMISSED`, nhận cả chữ thường như `status=open` từ `/admin/dashboard`), nhóm lý do, từ khóa tìm kiếm, đếm badge theo trạng thái và phân trang 10 dòng/trang.
   - Chi tiết `/admin/report-detail` hiển thị thông tin hai bên, hợp đồng & số tiền ký quỹ đang giữ/đã giải ngân (chỉ đọc), danh sách tệp minh chứng riêng tư, tiến trình 3 bước, biểu mẫu chuyển `OPEN -> INVESTIGATING` và kết luận `RESOLVED` / `DISMISSED` (bắt buộc nhập kết luận `10–1.500` ký tự).
   - Khóa bi quan `PESSIMISTIC_WRITE` + kiểm tra `version` (`409` nếu xung đột hoặc đã có kết luận cuối, idempotent khi gửi lại đúng cùng quyết định).
   - **Không** tự động chuyển tiền ví/escrow trong quyết định báo cáo; nếu hợp đồng liên quan đang `ACTIVE` hoặc `CANCELLATION_PENDING` và còn tiền ký quỹ, màn hình chi tiết cung cấp form tách riêng gửi tới `POST /contract/refund` (kèm `returnTo` quay lại an toàn trang báo cáo hoặc `/admin/manage?tab=orders`).

3. **Nhật ký & thông báo & bảo mật**
   - Mỗi lần tạo báo cáo (`REPORT_CREATED`), tiếp nhận xác minh (`REPORT_INVESTIGATED`) và kết luận (`REPORT_DECIDED`) đều ghi `audit_logs` và `notifications` (`REPORT_STATUS`, gắn `report_id`, `event_key` duy nhất) trong cùng một transaction.
   - `AuditLogService` & `AuditLogDTO` hỗ trợ hiển thị `REPORT_INVESTIGATED` và dẫn link chi tiết thẳng tới `/admin/report-detail?id=...`.
   - `DatabaseSecurityConfig`: `/admin/**` yêu cầu `ADMIN`, `/reports/**` yêu cầu `LEARNER` hoặc `TUTOR`, mọi form multipart dùng token CSRF qua query param (`?_csrf=${_csrf?.token}`).

## Các tệp chính đã tạo / cập nhật

- Backend: `ReportService.java`, `ReportController.java`, `ReportModelAdvice.java`, `ReportPageController.java`, `ReportJpaRepository.java`, `ReportEvidenceJpaRepository.java`, `AuditLogService.java`, `AuditLogDTO.java`, `DatabaseSecurityConfig.java`, `src/main/java/com/educonnect/report/dto/*`.
- Frontend: `pages/admin/reports.html`, `pages/admin/report-detail.html`, `pages/report/index.html`, `pages/report/detail.html`, `fragments/report-section.html`, `fragments/contract-info.html`, `fragments/session-header.html`, `pages/contract/student-detail.html`, `pages/contract/tutor-detail.html`, `pages/tutor/profile.html`, `report-section.css`, `js/pages/report/live.js`, `js/pages/admin/reports.js`, `js/pages/admin/report-detail.js`.
- Kiểm thử: `ReportServiceTest.java`, `AuthFlowTest.java`, `TutorProfileMySqlTest.java`, `PagesSmokeTest.java`.
