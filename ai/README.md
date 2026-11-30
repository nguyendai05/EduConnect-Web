# Hệ thống AI Hỗ trợ Duyệt Tin Đăng & Hồ Sơ 2 Chiều EduConnect (`BS01`)

Thư mục này chứa trọn bộ dữ liệu đa nguồn thực tế (**19.099 mẫu**), Notebook nghiên cứu & huấn luyện **PhoBERT** trên Google Colab Pro+ (`GPU L4`), và dịch vụ suy luận **FastAPI** triển khai trên VPS InstaBox nối trực tiếp với ứng dụng Spring Boot EduConnect (`com.educonnect.moderation`).

## Cấu trúc thư mục

- [`dataset/labeling_guide.md`](./dataset/labeling_guide.md): Quy ước gán nhãn 3 lớp (`CLEAN`, `OFFENSIVE`, `POLICY_VIOLATION`), trích dẫn học thuật 4 bộ benchmark công khai tiếng Việt (`ViHSD`, `UIT-ViCTSD`, `ViSpamReviews` `SpamLabel=3`, `ViSMS`) + miền `EduConnect_Domain` và kiểm tra bản quyền (`vinai/phobert-base` MIT).
- [`dataset/generate_dataset.py`](./dataset/generate_dataset.py): Kịch bản tải, chuẩn hóa, tạo biến thể không dấu/viết tắt và kiểm chứng chống rò rỉ xuyên tập (`0.00%` exact overlap + `Jaccard 3-gram < 0.55`) cho `train.jsonl` (**15.056 mẫu**), `val.jsonl` (**1.854 mẫu**), và `test_handwritten.jsonl` (**2.189 mẫu độc lập**, gồm tập test thực tế công khai và **450 mẫu** lát cắt miền EduConnect).
- [`notebooks/EduConnect_PhoBERT_Moderation_Colab.ipynb`](./notebooks/EduConnect_PhoBERT_Moderation_Colab.ipynb): Notebook Google Colab Pro+ tối ưu cho **`GPU L4`** (~7–12 phút huấn luyện thực chất qua 5 epochs):
  1. Khám phá dữ liệu đa nguồn (EDA theo 5 nguồn học thuật, nhãn, độ dài từ ghép `pyvi`) & kiểm chứng `0.00%` rò rỉ.
  2. Đối sánh 4 cấp độ mô hình: Luật Regex cơ sở (`Macro-F1 = 0.4372`) $\rightarrow$ `TF-IDF + Logistic Regression` (`0.8111`) $\rightarrow$ `Frozen PhoBERT` $\rightarrow$ **Fine-tune toàn phần `vinai/phobert-base`** (`Macro-F1 = 0.8647` toàn cục / **`0.9083`** miền EduConnect).
  3. Hiệu chuẩn xác suất **Temperature Scaling** ($T = 1.5876$, giảm ECE từ `0.1022` xuống `0.0538`) & quét đường cong **Risk–Coverage** chọn ngưỡng kép ($\tau_{\text{approve}} = 0.82$, $\tau_{\text{violation}} = 0.70$).
  4. Đánh giá tách bạch trên cả **Toàn bộ tập Test đa nguồn (2.189 mẫu)**, **Lát cắt miền EduConnect độc lập (450 mẫu)**, và **Bộ lời phê bình xây dựng thực tế (350 mẫu `CONSTRUCTIVE_CRITICISM`)**, kèm suy luận thực tế trên VPS CPU `FP32` (~39–60 ms/mẫu, bảo toàn 100% xác suất đã hiệu chuẩn).
  5. Đóng gói `model_bundle.tar.gz` và **đẩy tự động qua SSH/SCP lên VPS InstaBox** + kích hoạt nạp nóng `/admin/reload-model`.
- [`server/`](./server/): Dịch vụ FastAPI (`app.py`, `rules.py`, `deploy_vps.sh`, `educonnect-moderation.service`) chạy cổng `8090` trên VPS.
