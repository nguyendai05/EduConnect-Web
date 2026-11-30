# Handoff BS01 — AI Hỗ trợ Duyệt Tin Đăng & Hồ Sơ Hai Chiều (PhoBERT)

- **Chủ sở hữu triển khai**: Nguyễn Xuân Đại (`com.educonnect.moderation`, `V11__ai_moderation.sql`, `ai/`).
- **Phạm vi bao phủ hai chiều**:
  1. `JOB_POST`: `/admin/job-review-queue`, `/admin/job-review-detail` (`JobPost.title` + `description`).
  2. `OFFERING`: `/admin/manage?tab=offerings`, `/admin/offering-review-detail` (`Offering.title` + `description` + `terms_text`).
  3. `TUTOR_PROFILE`: `/admin/tutor-review-queue`, `/admin/tutor-review-detail` (`TutorProfile.headline` + `UserAccount.bio`).
- **Mô hình & Dữ liệu thực nghiệm**:
  - Kiến trúc lai 3 tầng: `rules.py` (chuẩn hóa NFC, bắt SĐT số/chữ, URL, email, Zalo/Telegram, lách phí sàn có kiểm tra phủ định) + `vinai/phobert-base` fine-tuned (`phobert-base-educonnect-v2-19k` trên **19.099 mẫu**: `15.056` Train / `1.854` Val / `2.189` Test từ `ViHSD`, `UIT-ViCTSD`, `ViSpamReviews` `SpamLabel=3`, `ViSMS` và `EduConnect_Domain`) + Human-in-the-loop.
  - Hiệu chuẩn xác suất Temperature Scaling `T = 1.5876` (ECE giảm từ `0.1022` xuống `0.0538`), ngưỡng kép `tau_approve = 0.82`, `tau_violation = 0.70`; đạt `Macro-F1 = 0.8647` toàn tập Test và **`0.9083`** trên lát cắt miền EduConnect (`450` mẫu).
  - Triển khai thực tế qua dịch vụ FastAPI `educonnect-moderation.service` trên VPS InstaBox (`FP32` CPU, độ trễ `~39–60 ms/mẫu`), giao tiếp HTTPS + Bearer Token (`secrets.compare_digest`).
- **Nguyên tắc an toàn**:
  - Đối chiếu phiên bản nghiêm ngặt `ai_moderation_results.content_version == entity.version`; khi người dùng chỉnh sửa nội dung làm tăng `version`, kết quả cũ tự động hạ về `UNANALYZED` và bị loại khỏi danh sách duyệt nhanh.
  - Duyệt hàng loạt (`POST /admin/moderation/bulk-approve`) bắt buộc có sự xác nhận của quản trị viên (Human-in-the-loop), chỉ áp dụng cho nhóm `SAFE_TO_APPROVE` đang chờ duyệt, và ủy quyền cho đúng `JobReviewService.review`, `OfferingReviewService.decide`, `TutorReviewService.decide` trong từng giao dịch độc lập.
  - Ngắt mạch tạm thời 30 giây (`AiModerationClient`) khi dịch vụ AI ngoại tuyến để không làm chậm trang quản trị.
