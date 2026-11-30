# DAI-04 — Đánh giá sau mua (`TC04`, hợp đồng bàn giao `A08`)

Chủ luồng: Nguyễn Xuân Đại. Phạm vi: `TC04` (đánh giá sau khi hoàn thành hợp đồng) và hợp đồng bàn giao `A08` (tổng hợp điểm đánh giá & danh sách đánh giá công khai cho hồ sơ gia sư, chi tiết khóa học và tìm kiếm gia sư).

## URL và luồng xử lý (`@Profile("db-dev")`)

| Method | URL | Vai trò | Ý nghĩa |
|---|---|---|---|
| POST | `/reviews/submit` | `LEARNER` | Học viên gửi đánh giá (1–5 sao, nhận xét 10–1000 ký tự) cho hợp đồng đã ở trạng thái `COMPLETED` của chính mình. Sau khi lưu chuyển hướng về `/contract/student-detail?contract={id}#review-section`. |
| POST | `/admin/reviews/{id}/moderate` | `ADMIN` | Quản trị viên tạm ẩn (`action=hide`, bắt buộc lý do ≥ 10 ký tự) hoặc khôi phục (`action=restore`) một đánh giá và chuyển hướng về `returnTo` thuộc danh sách nội bộ an toàn. |

## Điểm gắn giao diện (dùng `@ControllerAdvice` + fragment, không sửa controller của Huy/Đạt)

- [`ReviewModelAdvice.java`](../../src/main/java/com/educonnect/review/web/ReviewModelAdvice.java) tự động cấp model cho 3 controller:
  - `ContractPageController` (`/contract/student-detail`, `/contract/tutor-detail`) → model attribute `contractReview` (`ContractReviewStateDTO`) và `reviewForm` (`ReviewForm`), hiển thị qua [`fragments/review-section.html :: contractPanel`](../../src/main/resources/templates/fragments/review-section.html) trong [`fragments/contract-info.html`](../../src/main/resources/templates/fragments/contract-info.html).
  - `TutorDiscoveryPageController` (`/tutor/profile`) → model attribute `tutorReviews` (`ReviewSectionDTO`), hiển thị huy hiệu điểm trung bình ở phần đầu và khối đánh giá phân trang (`reviewPage`) qua `fragments/review-section :: publicList`.
  - `CatalogPageController` (`/catalog/detail`) → model attribute `offeringReviews` (`ReviewSectionDTO`), hiển thị đánh giá gắn với khóa học qua `fragments/review-section :: publicList`.

## Quy tắc đã cài

- **Điều kiện gửi đánh giá (`ReviewService.submit`)**:
  - Kiểm quyền `LEARNER` qua `AccountGuard` (tài khoản `ACTIVE`, đã xác minh email, `authenticationVersion` khớp phiên).
  - Khóa `Contract` bằng `PESSIMISTIC_WRITE`: trả `404` nếu không tồn tại, `403` nếu không phải `learner_id` của hợp đồng, `409` nếu `status != COMPLETED` hoặc hợp đồng đã có đánh giá (bảo vệ hai lớp cùng ràng buộc `uq_review_contract` trong MySQL).
  - Điểm sao nằm trong `1..5`; nhận xét sau chuẩn hóa (loại bỏ ký tự điều khiển) từ 10 đến 1.000 ký tự; hiển thị qua `th:text` để tránh XSS.
  - Ghi đồng thời `audit_logs` (`action_code = 'REVIEW_CREATED'`) và `notifications` (`notification_type = 'REVIEW_CREATED'`, `event_key = 'review-created:{contractId}'`) cho gia sư trong cùng transaction.
- **Công khai & tổng hợp (`A08`)**:
  - Chỉ tính các bản ghi có `reviews.status = 'PUBLISHED'` của gia sư đang đủ điều kiện công khai (`tutor_profiles.review_status = 'APPROVED'`, `user_accounts.status = 'ACTIVE'`, `email_verified_at IS NOT NULL`).
  - Không lộ email/SĐT của người đánh giá (chỉ hiển thị `display_name`, chữ cái đầu, tên khóa học, số sao, nhận xét, thời gian UTC+7).
  - An toàn khi chưa có đánh giá (`totalReviews = 0` → `averageRating = 0.0`, `percentFor(*) = 0`, không chia cho 0).
- **Kiểm duyệt quản trị (`ReviewService.moderate`)**:
  - Kiểm quyền `ADMIN` qua `AccountGuard`; khóa bản ghi `Review` bằng `PESSIMISTIC_WRITE`.
  - Tạm ẩn (`HIDDEN`) bắt buộc lý do 10–500 ký tự; gửi lặp cùng trạng thái là idempotent (không ghi trùng `audit_logs` hay `notifications`).
  - Chặn chuyển hướng mở (`ReviewController.safeReturnTo`) chỉ cho phép đường dẫn nội bộ `/tutor/profile*`, `/catalog/detail*`, `/admin/audit-logs*`.

## Hợp đồng bàn giao `A08` cho Đạt (`DAT-02` tìm kiếm & sắp xếp `rating`)

`com.educonnect.review.service.ReviewService` cung cấp sẵn các hàm chỉ đọc cho luồng khám phá/sắp xếp:
- `ReviewSectionDTO forTutor(Long tutorId, int page)` — tổng hợp + trang đánh giá công khai của gia sư.
- `ReviewSectionDTO forOffering(Long offeringId, int page)` — tổng hợp + trang đánh giá công khai của khóa học.
- `Map<Long, RatingAggregateDTO> tutorRatings(Collection<Long> tutorIds)` — truy vấn theo lô `averageRating` (`BigDecimal`, scale 1 `HALF_UP`) và `totalReviews` cho danh sách gia sư trên `/tutor/search`.

## Kiểm thử

- `ReviewServiceTest`: kiểm thử đơn vị tính toán `RatingAggregateDTO` (kể cả 0 đánh giá), gửi đánh giá thành công + ghi `AuditLog`/`Notification`, từ chối sai input/sai chủ hợp đồng/hợp đồng chưa `COMPLETED`/đánh giá trùng, kiểm duyệt idempotent và chặn open redirect.
- `AuthFlowTest.reviewEndpointsEnforceRoleIsolationAndCsrf`: kiểm thử MockMvc + Spring Security + CSRF cho `POST /reviews/submit` và `POST /admin/reviews/{id}/moderate`.
- `TutorProfileMySqlTest`: kiểm thử tích hợp opt-in trên `educonnect_test_shared`.
