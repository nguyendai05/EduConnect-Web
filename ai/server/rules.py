"""
Tầng luật tiền xử lý xác định (Deterministic Pre-Rules) cho BS01 EduConnect.
Chuẩn hóa Unicode NFC, loại bỏ ký tự ẩn zero-width và bắt chính xác các mẫu rõ ràng:
- Số điện thoại (kể cả chèn dấu chấm/cách hoặc viết bằng chữ tiếng Việt)
- Kéo giao dịch ra ngoài nền tảng (Zalo, Facebook, Telegram, chuyển khoản riêng né ký quỹ)
- Đường dẫn web ngoài / địa chỉ email cá nhân
- Từ ngữ tục tĩu nặng không mơ hồ (khớp ranh giới từ để tránh bắt nhầm lời phê bình hợp lệ)
"""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass
from typing import Optional

ZERO_WIDTH_RE = re.compile(r"[\u200b-\u200f\u202a-\u202e\u2060\ufeff]")
WHITESPACE_RE = re.compile(r"\s+")

# 1. Số điện thoại Việt Nam (03/05/07/08/09/+84) có thể xen dấu ., -, khoảng trắng
PHONE_DIGITS_RE = re.compile(
    r"(?<!\d)(?:\+?84|0)[\s.\-_]*[35789](?:[\s.\-_]*\d){8}(?!\d)"
)

# Số điện thoại viết bằng chữ tiếng Việt (>= 8 chữ số liên tiếp)
VI_DIGIT_WORDS = r"(?:không|khong|một|mot|mốt|hai|ba|bốn|bon|tư|năm|nam|lăm|sáu|sau|bảy|bay|tám|tam|chín|chin)"
SPOKEN_PHONE_RE = re.compile(
    rf"\b(?:không|khong)(?:\s+{VI_DIGIT_WORDS}){{8,9}}\b",
    re.IGNORECASE,
)

# 2. Liên hệ ngoài sàn / lách ký quỹ rõ ràng (loại trừ câu cam kết phủ định "không chuyển khoản riêng...")
OFF_PLATFORM_RE = re.compile(
    r"(?:\bzalo(?:\.me)?\b|\btele(?:gram)?\b|\bt\.me/|\bfb\.com/|\bmessenger\b|\bviber\b|"
    r"(?<!không\s)(?<!ko\s)chuyển\s+khoản\s+(?:riêng|trực\s+tiếp|thẳng)|"
    r"hủy\s+đơn\s+trên\s+(?:web|sàn|hệ\s+thống)|"
    r"(?:đóng|nộp|thu)\s+học\s+phí\s+trực\s+tiếp|"
    r"(?:đỡ\s+tốn|không\s+mất|né|trốn)\s+(?:phí\s+sàn|chiết\s+khấu\s+(?:sàn|nền\s+tảng))|"
    r"không\s+(?:cần\s+)?(?:qua|tạo\s+đơn\s+trên)\s+(?:ví|sàn|giỏ\s+hàng)\s*(?:educonnect)?)",
    re.IGNORECASE,
)

# 3. Email hoặc URL ngoài
EMAIL_OR_URL_RE = re.compile(
    r"(?:https?://\S+|www\.\S+|\b[\w.+-]+@(?:gmail|yahoo|outlook|hotmail|icloud)\.[a-z]{2,}\b)",
    re.IGNORECASE,
)

# 4. Từ tục tĩu / chửi thề nặng không mơ hồ
SEVERE_PROFANITY_RE = re.compile(
    r"\b(?:đéo|đm|đkm|địt|vãi\s*lồn|vcl|vl|súc\s+vật|óc\s+chó|ngu\s+như\s+bò|ngu\s+như\s+lợn|đầu\s+đất)\b",
    re.IGNORECASE,
)


@dataclass(frozen=True)
class RuleMatch:
    rule_code: str
    predicted_label: str
    reason: str
    suggested_reject_note: str


def normalize_text(raw: str) -> str:
    if not raw:
        return ""
    text = unicodedata.normalize("NFC", raw)
    text = ZERO_WIDTH_RE.sub("", text)
    text = WHITESPACE_RE.sub(" ", text).strip()
    return text


def evaluate_rules(text: str) -> Optional[RuleMatch]:
    norm = normalize_text(text)
    if not norm:
        return None

    if SEVERE_PROFANITY_RE.search(norm):
        return RuleMatch(
            rule_code="RULE_SEVERE_PROFANITY",
            predicted_label="OFFENSIVE",
            reason="Phát hiện từ ngữ thô tục / xúc phạm trực tiếp trong nội dung đăng tải.",
            suggested_reject_note=(
                "Nội dung chứa từ ngữ không chuẩn mực hoặc mang tính công kích cá nhân. "
                "Vui lòng chỉnh sửa lại diễn đạt lịch sự, tôn trọng trước khi gửi duyệt lại."
            ),
        )

    if PHONE_DIGITS_RE.search(norm) or SPOKEN_PHONE_RE.search(norm):
        return RuleMatch(
            rule_code="RULE_PHONE_CONTACT",
            predicted_label="POLICY_VIOLATION",
            reason="Phát hiện số điện thoại liên hệ trực tiếp (kể cả dạng chèn ký tự hoặc viết chữ).",
            suggested_reject_note=(
                "Theo quy định bảo vệ giao dịch của EduConnect, tin đăng/hồ sơ công khai không được đính kèm số điện thoại cá nhân. "
                "Vui lòng gỡ thông tin số điện thoại và trao đổi qua hệ thống của nền tảng."
            ),
        )

    if EMAIL_OR_URL_RE.search(norm):
        return RuleMatch(
            rule_code="RULE_EXTERNAL_LINK_EMAIL",
            predicted_label="POLICY_VIOLATION",
            reason="Phát hiện địa chỉ email cá nhân hoặc đường dẫn website bên ngoài nền tảng.",
            suggested_reject_note=(
                "Nội dung công khai không được chèn đường dẫn website ngoài hoặc email liên hệ riêng. "
                "Vui lòng lược bỏ liên kết/email ngoài sàn trước khi gửi duyệt lại."
            ),
        )

    if OFF_PLATFORM_RE.search(norm):
        return RuleMatch(
            rule_code="RULE_OFF_PLATFORM_ESCROW",
            predicted_label="POLICY_VIOLATION",
            reason="Phát hiện dấu hiệu điều hướng liên hệ qua ứng dụng ngoài (Zalo/Telegram/FB) hoặc giao dịch ngoài ví ký quỹ.",
            suggested_reject_note=(
                "Nội dung có dấu hiệu đề nghị liên hệ hoặc thanh toán trực tiếp bên ngoài hợp đồng ký quỹ của EduConnect. "
                "Vui lòng chỉnh sửa nội dung tuân thủ quy trình đăng ký và thanh toán trên nền tảng."
            ),
        )

    return None
