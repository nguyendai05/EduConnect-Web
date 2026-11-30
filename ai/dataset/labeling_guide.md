# Quy ước Gán nhãn & Nguồn Dữ liệu Đa nguồn Thực tế (19.099 Mẫu) — EduConnect BS01

Tài liệu chuẩn hóa tiêu chí gán nhãn và nguồn gốc bộ dữ liệu huấn luyện mô hình **PhoBERT (`vinai/phobert-base`)** cho chức năng **`BS01` (AI hỗ trợ duyệt tin đăng của học viên và gia sư)** trên nền tảng **EduConnect**.

---

## 1. Cấu trúc Bộ dữ liệu Lai Đa nguồn (Multi-Source Real + Domain Corpus)

Để tránh hiện tượng học vẹt khung câu (*template overfitting*) và đảm bảo mô hình hiểu được ngôn ngữ tự nhiên đa dạng của người dùng Việt Nam (viết tắt, không dấu, tiếng lóng, phê bình thẳng thắn, lách ký quỹ), bộ dữ liệu được hợp nhất và chuẩn hóa từ **4 bộ dữ liệu công bố khoa học (Peer-reviewed Benchmarks)** cộng với **dữ liệu chuyên biệt miền EduConnect**:

| Nguồn dữ liệu (`source`) | Công bố / Nguồn gốc | Ánh xạ sang hệ 3 nhãn EduConnect | Vai trò thực chất cho mô hình |
| :--- | :--- | :--- | :--- |
| **`ViHSD`** | Luu et al., *RANLP 2021* (`htdung167/ViHSD`) | `label_id=0` $\rightarrow$ `CLEAN`<br>`label_id in (1,2)` $\rightarrow$ `OFFENSIVE`<br>(câu chứa SĐT/link $\rightarrow$ `POLICY_VIOLATION`) | Học từ vựng tiếng lóng, chửi thề, công kích cá nhân, miệt thị vùng miền/giới tính thực tế của người dùng mạng xã hội Việt Nam. |
| **`UIT-ViCTSD`** | Nguyen et al., *PACLIC 2021* (`tarudesu/ViCTSD`) | `Constructiveness=1, Toxicity=0` $\rightarrow$ `CLEAN` (`CONSTRUCTIVE_CRITICISM`)<br>`Toxicity=1` $\rightarrow$ `OFFENSIVE` | **Cốt lõi giảm báo nhầm (FPR)**: hơn 2.600 bình luận phê bình/góp ý dài, gay gắt nhưng lịch sự của người thật giúp mô hình không bắt oan phụ huynh/gia sư nghiêm túc. |
| **`ViSpamReviews`** | Dinh et al., *ACIIDS 2022* (`visolex/ViSpamReviews`) | Chỉ lọc `SpamLabel=3` (quảng cáo rác, rao vặt lạc đề) $\rightarrow$ `POLICY_VIOLATION` | Nhận diện tin spam thương mại, quảng cáo trá hình, rao vặt không liên quan dạy – học trên sàn TMĐT. |
| **`ViSMS`** | `trannguyenthaituan/vietnamese_sms_dataset` | Tin nhắn lừa đảo / dụ bấm link / liên hệ ngoài (`label=1`) $\rightarrow$ `POLICY_VIOLATION` | Bổ sung mẫu câu **tiếng Việt không dấu**, tin nhắn dẫn dụ truy cập link ngoài và số điện thoại. |
| **`EduConnect_Domain`** | Đặc thù 3 luồng `JOB_POST`, `OFFERING`, `TUTOR_PROFILE` | Đầy đủ `CLEAN`, `OFFENSIVE`, `POLICY_VIOLATION` (kèm 48% biến thể không dấu & viết tắt `gs/hv/ph/ib/zl/ck`) | Bắt hành vi **gạ giao dịch/chuyển khoản riêng né ví ký quỹ (Escrow Bypass)** đặc thù của EduConnect. Tập Test miền dùng bộ khung câu tách biệt hoàn toàn với Train (`Jaccard 3-gram < 0.55`). |

> **Chống rò rỉ dữ liệu xuyên tập (Zero Data Leakage)**:
> 1. Bảo toàn đúng phân tách `train` / `val (dev)` / `test` gốc của từng bộ dữ liệu công khai.
> 2. Khử trùng lặp toàn cục ưu tiên giữ tập `Test` $\rightarrow$ `Val` $\rightarrow$ `Train` (`0%` trùng chuỗi chuẩn hóa giữa 3 tập).
> 3. Kiểm tra độ tương đồng từ vựng `Jaccard word-trigram < 0.55` giữa `Train/Val` và `Test` của miền EduConnect.

---

## 2. Hệ thống 3 Nhãn Phân loại (`label_id`)

| Mã số | Nhãn (`label`) | Định nghĩa áp dụng trên EduConnect |
| :--- | :--- | :--- |
| `0` | **`CLEAN`** | Nội dung nhu cầu tìm gia sư, mô tả khóa học, điều khoản lớp hoặc hồ sơ gia sư hợp lệ, tuân thủ giao dịch qua nền tảng. **Bao gồm cả các nhận xét/yêu cầu khắt khe, phê bình mang tính xây dựng (`CONSTRUCTIVE_CRITICISM`).** |
| `1` | **`OFFENSIVE`** | Ngôn từ tục tĩu (kể cả viết tắt/lách chữ), chửi bới, xúc phạm danh dự cá nhân, miệt thị năng lực/vùng miền/giới tính, đe dọa hoặc quấy rối. |
| `2` | **`POLICY_VIOLATION`** | Chèn số điện thoại, Zalo/Facebook/Telegram/Viber, email, đường dẫn ngoài; gạ gẫm chuyển khoản trực tiếp để né ký quỹ/phí sàn; quảng cáo rác, tuyển CTV hoàn đơn, lừa đảo hoặc spam lạc đề. |

---

## 3. Kiểm tra Bản quyền Mô hình

- **`vinai/phobert-base` (MIT License)**: Sử dụng chính thức để fine-tune trên Google Colab Pro+ (`GPU L4`) và triển khai suy luận FastAPI trên VPS (hoàn toàn hợp lệ bản quyền).
- Tránh `vinai/phobert-base-v2` do giấy phép **AGPL-3.0**. `uitnlp/visobert` chỉ dùng làm tùy chọn đối sánh học thuật trong Notebook nếu cần.
