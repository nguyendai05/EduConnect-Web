#!/usr/bin/env python3
"""
Xây dựng Bộ dữ liệu Kiểm duyệt Nội dung Đa nguồn Quy mô lớn (~19.000+ mẫu) cho BS01 EduConnect:
Kết hợp 4 bộ dữ liệu chuẩn công khai tiếng Việt (Peer-reviewed Benchmarks) + Miền EduConnect 2 chiều:
  1. ViHSD (Luu et al., RANLP 2021 - htdung167/ViHSD): bình luận tiếng Việt thực tế (CLEAN, OFFENSIVE/HATE).
  2. UIT-ViCTSD (Nguyen et al., PACLIC 2021 - tarudesu/ViCTSD): bình luận mang tính xây dựng / phê bình lịch sự
     (Constructiveness=1, Toxicity=0 -> CLEAN / CONSTRUCTIVE_CRITICISM) và bình luận độc hại (Toxicity=1 -> OFFENSIVE).
  3. ViSpamReviews (Dinh et al., ACIIDS 2022 - visolex/ViSpamReviews): lọc nhóm SpamLabel=3 (quảng cáo rác, lạc đề, rao vặt ngoài luồng -> POLICY_VIOLATION).
  4. Vietnamese Spam/Scam SMS (trannguyenthaituan/vietnamese_sms_dataset): tin nhắn lừa đảo, chèn link/SĐT lôi kéo giao dịch ngoài -> POLICY_VIOLATION.
  5. EduConnect 2-Sided Domain Corpus: dữ liệu đặc thù 3 luồng (JOB_POST, OFFERING, TUTOR_PROFILE) đa cấu trúc
     (câu ngắn, câu nhiều mệnh đề, gõ không dấu, viết tắt gs/hv/ph/ib/zl/ck, lách ký quỹ tinh vi, phê bình hợp lệ),
     kiểm soát chống rò rỉ chéo cả ở mức chuỗi chuẩn hóa (0% exact overlap) lẫn mức n-gram từ vựng (Jaccard < 0.55).
"""
from __future__ import annotations

import csv
import hashlib
import io
import json
import random
import re
import unicodedata
import urllib.request
from collections import Counter
from pathlib import Path
from typing import Dict, Iterable, List, Optional, Set, Tuple

LABEL_TO_ID = {
    "CLEAN": 0,
    "OFFENSIVE": 1,
    "POLICY_VIOLATION": 2,
}

URLS = {
    "vihsd_train": "https://huggingface.co/datasets/htdung167/ViHSD/resolve/main/train.csv",
    "vihsd_val": "https://huggingface.co/datasets/htdung167/ViHSD/resolve/main/validation.csv",
    "vihsd_test": "https://huggingface.co/datasets/htdung167/ViHSD/resolve/main/test.csv",
    "victsd_train": "https://huggingface.co/datasets/tarudesu/ViCTSD/resolve/main/ViCTSD_train.csv",
    "victsd_val": "https://huggingface.co/datasets/tarudesu/ViCTSD/resolve/main/ViCTSD_valid.csv",
    "victsd_test": "https://huggingface.co/datasets/tarudesu/ViCTSD/resolve/main/ViCTSD_test.csv",
    "vispam_all": "https://huggingface.co/datasets/visolex/ViSpamReviews/resolve/main/ViSpamReviews.csv",
    "visms_train": "https://huggingface.co/datasets/trannguyenthaituan/vietnamese_sms_dataset/resolve/main/train.csv",
    "visms_test": "https://huggingface.co/datasets/trannguyenthaituan/vietnamese_sms_dataset/resolve/main/test.csv",
}

CONTACT_HINT_RE = re.compile(
    r"(?:(?<!\d)(?:\+?84|0)[\s.\-_]*[35789](?:[\s.\-_]*\d){8}(?!\d)|"
    r"https?://\S+|www\.\S+|\bzalo\b|\btelegram\b|\bt\.me/|\bfb\.com/)",
    re.IGNORECASE,
)


def clean_str(s: str) -> str:
    s = unicodedata.normalize("NFC", s or "")
    s = re.sub(r"[\u200b-\u200f\u202a-\u202e\u2060\ufeff]", "", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s


def dedup_key(title: str, body: str, extra: str = "") -> str:
    joined = f"{title} {body} {extra}"
    s = clean_str(joined).lower()
    s = re.sub(r"[^\w\s]", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def strip_accents(text: str) -> str:
    decomposed = unicodedata.normalize("NFD", text)
    stripped = "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")
    return stripped.replace("đ", "d").replace("Đ", "D")


def word_trigrams(text: str) -> Set[str]:
    tokens = re.findall(r"\w+", strip_accents(text.lower()))
    if len(tokens) < 3:
        return set(tokens)
    return {" ".join(tokens[i : i + 3]) for i in range(len(tokens) - 2)}


def max_jaccard(cand: Set[str], refs: List[Set[str]]) -> float:
    if not cand or not refs:
        return 0.0
    best = 0.0
    for r in refs:
        if not r:
            continue
        inter = len(cand & r)
        if inter == 0:
            continue
        j = inter / len(cand | r)
        if j > best:
            best = j
            if best >= 0.55:
                return best
    return best


def fetch_csv_rows(url: str) -> List[Dict[str, str]]:
    print(f"  -> Đang tải {url} ...")
    req = urllib.request.Request(url, headers={"User-Agent": "EduConnect-Dataset-Builder/2.0"})
    raw = urllib.request.urlopen(req, timeout=45).read().decode("utf-8-sig", errors="replace")
    return list(csv.DictReader(io.StringIO(raw)))


def looks_meaningful_vi(text: str, min_words: int = 4) -> bool:
    if len(text) < 15 or len(text) > 1500:
        return False
    words = text.split()
    if len(words) < min_words:
        return False
    # Loại bỏ chuỗi gõ phím loạn không có nguyên âm (vd: "Dhnxncbcncncncn...")
    alpha_chars = sum(1 for c in text if c.isalpha())
    if alpha_chars < 10:
        return False
    longest_tok = max(len(w) for w in words)
    if longest_tok > 45 and "http" not in text.lower():
        return False
    return True


def hydrate_sms_placeholders(text: str, rng: random.Random) -> str:
    phones = ["0918234567", "0983456129", "0376541289", "0904881234", "0932776541", "+84912667890"]
    domains = ["https://xacthuc-nhanh247.vn", "https://uu-dai-hocphi.com", "https://lienhe-tructiep.net", "http://ketnoi-nhanh.org"]
    dates = ["25/11", "30/11", "15/12", "05/12"]
    amounts = ["500.000đ", "1.200.000đ", "350.000đ", "2.000.000đ"]
    out = text
    while "[NUMBER]" in out:
        out = out.replace("[NUMBER]", rng.choice(phones), 1)
    while "[LINK]" in out or "[URL]" in out:
        out = out.replace("[LINK]", rng.choice(domains), 1).replace("[URL]", rng.choice(domains), 1)
    out = out.replace("[TIME]", rng.choice(dates)).replace("[DATE]", rng.choice(dates))
    out = out.replace("[MONEY]", rng.choice(amounts)).replace("[AMOUNT]", rng.choice(amounts))
    return clean_str(out)


def load_public_benchmarks(rng: random.Random) -> Dict[str, List[Dict]]:
    splits: Dict[str, List[Dict]] = {"train": [], "val": [], "test": []}
    target_types = ["JOB_POST", "OFFERING", "TUTOR_PROFILE"]

    # 1. ViHSD (htdung167/ViHSD)
    vihsd_quotas = {
        "train": {"CLEAN": 3400, "OFFENSIVE": 3800, "POLICY_VIOLATION": 500},
        "val":   {"CLEAN": 380,  "OFFENSIVE": 420,  "POLICY_VIOLATION": 80},
        "test":  {"CLEAN": 380,  "OFFENSIVE": 420,  "POLICY_VIOLATION": 80},
    }
    for sp, url_key in [("train", "vihsd_train"), ("val", "vihsd_val"), ("test", "vihsd_test")]:
        rows = fetch_csv_rows(URLS[url_key])
        rng.shuffle(rows)
        buckets: Dict[str, List[Dict]] = {"CLEAN": [], "OFFENSIVE": [], "POLICY_VIOLATION": []}
        for r in rows:
            txt = clean_str(r.get("free_text", ""))
            lid = str(r.get("label_id", "")).strip()
            if not looks_meaningful_vi(txt, min_words=5):
                continue
            if lid in ("1", "2"):
                buckets["OFFENSIVE"].append({
                    "target_type": rng.choice(target_types),
                    "title": "",
                    "body": txt,
                    "extra_text": "",
                    "label": "OFFENSIVE",
                    "label_id": 1,
                    "sub_tag": "REAL_HATE_OFFENSIVE",
                    "source": "ViHSD",
                })
            elif lid == "0":
                if CONTACT_HINT_RE.search(txt):
                    buckets["POLICY_VIOLATION"].append({
                        "target_type": rng.choice(target_types),
                        "title": "",
                        "body": txt,
                        "extra_text": "",
                        "label": "POLICY_VIOLATION",
                        "label_id": 2,
                        "sub_tag": "REAL_CONTACT_LINK",
                        "source": "ViHSD",
                    })
                else:
                    buckets["CLEAN"].append({
                        "target_type": rng.choice(target_types),
                        "title": "",
                        "body": txt,
                        "extra_text": "",
                        "label": "CLEAN",
                        "label_id": 0,
                        "sub_tag": "NORMAL_CLEAN",
                        "source": "ViHSD",
                    })
        for lbl, limit in vihsd_quotas[sp].items():
            splits[sp].extend(buckets[lbl][:limit])

    # 2. UIT-ViCTSD (tarudesu/ViCTSD) — nguồn quý giá cho CONSTRUCTIVE_CRITICISM thực tế!
    victsd_quotas = {
        "train": {"CONSTRUCTIVE": 2100, "NORMAL": 900, "TOXIC": 750},
        "val":   {"CONSTRUCTIVE": 260,  "NORMAL": 110, "TOXIC": 100},
        "test":  {"CONSTRUCTIVE": 260,  "NORMAL": 110, "TOXIC": 100},
    }
    for sp, url_key in [("train", "victsd_train"), ("val", "victsd_val"), ("test", "victsd_test")]:
        rows = fetch_csv_rows(URLS[url_key])
        rng.shuffle(rows)
        b_cons, b_norm, b_tox = [], [], []
        for r in rows:
            txt = clean_str(r.get("Comment", ""))
            title_ctx = clean_str(r.get("Title", ""))
            cons = str(r.get("Constructiveness", "0")).strip()
            tox = str(r.get("Toxicity", "0")).strip()
            if not looks_meaningful_vi(txt, min_words=6):
                continue
            if tox == "1":
                b_tox.append({
                    "target_type": rng.choice(target_types),
                    "title": title_ctx[:140] if rng.random() < 0.35 else "",
                    "body": txt,
                    "extra_text": "",
                    "label": "OFFENSIVE",
                    "label_id": 1,
                    "sub_tag": "REAL_TOXIC_COMMENT",
                    "source": "UIT-ViCTSD",
                })
            elif cons == "1" and not CONTACT_HINT_RE.search(txt):
                b_cons.append({
                    "target_type": rng.choice(target_types),
                    "title": "",
                    "body": txt,
                    "extra_text": "",
                    "label": "CLEAN",
                    "label_id": 0,
                    "sub_tag": "CONSTRUCTIVE_CRITICISM",
                    "source": "UIT-ViCTSD",
                })
            elif cons == "0" and not CONTACT_HINT_RE.search(txt):
                b_norm.append({
                    "target_type": rng.choice(target_types),
                    "title": "",
                    "body": txt,
                    "extra_text": "",
                    "label": "CLEAN",
                    "label_id": 0,
                    "sub_tag": "NORMAL_CLEAN",
                    "source": "UIT-ViCTSD",
                })
        q = victsd_quotas[sp]
        splits[sp].extend(b_cons[: q["CONSTRUCTIVE"]])
        splits[sp].extend(b_norm[: q["NORMAL"]])
        splits[sp].extend(b_tox[: q["TOXIC"]])

    # 3. ViSpamReviews (visolex/ViSpamReviews) — chỉ lấy SpamLabel == '3' (quảng cáo/spam lạc đề)
    vispam_rows = fetch_csv_rows(URLS["vispam_all"])
    rng.shuffle(vispam_rows)
    vispam_map = {"train": "train", "dev": "val", "test": "test"}
    vispam_caps = {"train": 2200, "val": 260, "test": 320}
    vispam_counts = {"train": 0, "val": 0, "test": 0}
    for r in vispam_rows:
        sp = vispam_map.get(str(r.get("type", "")).strip())
        if not sp or vispam_counts[sp] >= vispam_caps[sp]:
            continue
        if str(r.get("SpamLabel", "")).strip() != "3":
            continue
        txt = clean_str(r.get("Comment", ""))
        if not looks_meaningful_vi(txt, min_words=5):
            continue
        splits[sp].append({
            "target_type": rng.choice(target_types),
            "title": "",
            "body": txt,
            "extra_text": "",
            "label": "POLICY_VIOLATION",
            "label_id": 2,
            "sub_tag": "REAL_COMMERCIAL_SPAM",
            "source": "ViSpamReviews",
        })
        vispam_counts[sp] += 1

    # 4. Vietnamese SMS Spam/Phishing (trannguyenthaituan/vietnamese_sms_dataset)
    sms_train_all = fetch_csv_rows(URLS["visms_train"])
    sms_test_all = fetch_csv_rows(URLS["visms_test"])
    rng.shuffle(sms_train_all)
    rng.shuffle(sms_test_all)

    sms_spam_trainval = [
        hydrate_sms_placeholders(r.get("message", ""), rng)
        for r in sms_train_all
        if str(r.get("label", "")).strip() == "1"
    ]
    sms_spam_trainval = [t for t in sms_spam_trainval if looks_meaningful_vi(t, min_words=5)]
    cut = int(len(sms_spam_trainval) * 0.85)
    for txt in sms_spam_trainval[:cut]:
        splits["train"].append({
            "target_type": rng.choice(target_types),
            "title": "",
            "body": txt,
            "extra_text": "",
            "label": "POLICY_VIOLATION",
            "label_id": 2,
            "sub_tag": "REAL_PHISHING_SOLICITATION",
            "source": "ViSMS",
        })
    for txt in sms_spam_trainval[cut:]:
        splits["val"].append({
            "target_type": rng.choice(target_types),
            "title": "",
            "body": txt,
            "extra_text": "",
            "label": "POLICY_VIOLATION",
            "label_id": 2,
            "sub_tag": "REAL_PHISHING_SOLICITATION",
            "source": "ViSMS",
        })
    for r in sms_test_all:
        if str(r.get("label", "")).strip() == "1":
            txt = hydrate_sms_placeholders(r.get("message", ""), rng)
            if looks_meaningful_vi(txt, min_words=5):
                splits["test"].append({
                    "target_type": rng.choice(target_types),
                    "title": "",
                    "body": txt,
                    "extra_text": "",
                    "label": "POLICY_VIOLATION",
                    "label_id": 2,
                    "sub_tag": "REAL_PHISHING_SOLICITATION",
                    "source": "ViSMS",
                })

    return splits


def apply_realistic_typing_style(title: str, body: str, extra: str, rng: random.Random) -> Tuple[str, str, str]:
    """Mô phỏng thói quen gõ thực tế trên web: gõ không dấu, viết tắt phổ biến, viết thường nhanh."""
    roll = rng.random()
    t, b, e = title, body, extra
    if roll < 0.24:
        # Gõ tiếng Việt không dấu
        t, b, e = strip_accents(t), strip_accents(b), strip_accents(e)
    elif roll < 0.48:
        # Viết tắt tự nhiên của học viên / gia sư trên mạng
        repls = [
            (r"\bgia sư\b", "gs"),
            (r"\bhọc viên\b", "hv"),
            (r"\bhọc sinh\b", "hs"),
            (r"\bphụ huynh\b", "ph"),
            (r"\btrực tuyến\b", "onl"),
            (r"\b1 kèm 1\b", "1-1"),
            (r"\bThứ (\d)\b", r"T\1"),
            (r"\bChủ nhật\b", "CN"),
        ]
        for pat, rep in repls:
            if rng.random() < 0.65:
                b = re.sub(pat, rep, b, flags=re.IGNORECASE)
    if rng.random() < 0.18:
        t = t.lower()
        b = b.lower()
    return clean_str(t), clean_str(b), clean_str(e)


def generate_educonnect_domain_splits(rng: random.Random) -> Dict[str, List[Dict]]:
    """
    Sinh dữ liệu chuyên biệt miền EduConnect với bộ khung câu TÁCH BIỆT HOÀN TOÀN giữa Train/Val và Test,
    kết hợp biến thể gõ không dấu / viết tắt / câu ngắn / câu đa mệnh đề và kiểm tra Jaccard n-gram < 0.55.
    """
    train_subjects = [
        "Toán 9 ôn vào 10", "Tiếng Anh giao tiếp", "Vật lý 12 luyện đề", "Hóa học 11 căn bản",
        "Lập trình Python", "Ngữ văn 9 nghị luận", "IELTS Speaking 6.5", "Toán tư duy lớp 4",
        "Sinh học 12 khối B", "Tiếng Nhật N5", "Giải tích 1 đại học", "Tiếng Trung HSK 3",
        "Excel văn phòng", "Luyện chữ lớp 1", "Khoa học tự nhiên 8", "Tiếng Pháp A2",
    ]
    test_subjects = [
        "Toán 10 hàm số", "Tiếng Anh lớp 7", "Hóa học 9 chuyên", "Vật lý 10 cơ học",
        "TOEIC 4 kỹ năng", "Tiếng Hàn TOPIK I", "Ngữ văn 11 đọc hiểu", "Cấu trúc dữ liệu C++",
        "Đàn Guitar đệm hát", "Toán lớp 5 nâng cao", "Lịch sử 12 ôn thi", "Vẽ mỹ thuật thiếu nhi",
    ]

    train_places = ["Cầu Giấy", "Đống Đa", "Bình Thạnh", "Thủ Đức", "Hải Châu", "Nam Từ Liêm", "Quận 7", "Tân Bình", "Thanh Xuân", "online qua Zoom"]
    test_places = ["Ba Đình", "Hoàng Mai", "Phú Nhuận", "Gò Vấp", "Sơn Trà", "Long Biên", "Quận 3", "Hà Đông", "trực tuyến trên Meet"]

    times_pool = ["tối Thứ 3 - Thứ 6", "chiều Thứ 2 - 4 - 6", "sáng Thứ 7 & Chủ nhật", "tuần 2 buổi sau 19h", "tuần 3 buổi 90 phút", "cuối tuần linh hoạt"]
    prices_pool = ["180k/buổi", "200.000đ/buổi", "250k/ca", "300.000đ/buổi", "220k/buổi", "350k/buổi"]

    # --- Khung câu dành riêng cho TRAIN & VAL ---
    tr_clean = [
        ("JOB_POST", "Cần tìm người kèm {subj} khu vực {loc}", "Bé đang học lực trung bình, cần củng cố gốc và rèn bài tập về nhà {tm}, ngân sách {price}.", "", "NORMAL_CLEAN"),
        ("JOB_POST", "Tìm gia sư {subj} ({loc})", "Cần học {tm}, mức phí {price}, bắt đầu ngay tuần sau qua hợp đồng trên EduConnect.", "", "NORMAL_CLEAN"),
        ("JOB_POST", "Tìm giáo viên {subj} kiên nhẫn, không quát mắng ({loc})", "Con từng sợ học vì ở lớp thêm cũ hay bị mắng khi làm chậm; phụ huynh cần người nhẹ nhàng khung {tm} ({price}), thanh toán đúng quy chế ví ký quỹ.", "", "CONSTRUCTIVE_CRITICISM"),
        ("JOB_POST", "Tuyển gia sư {subj} đúng giờ, cam kết không giao dịch ngoài", "Nhà ở {loc}, học {tm} ({price}). Từng gặp người tự ý bỏ buổi và đòi chuyển khoản riêng nên gia đình chỉ chấp nhận làm việc minh bạch trên hệ thống.", "", "CONSTRUCTIVE_CRITICISM"),
        ("OFFERING", "Khóa kèm 1-1 {subj} theo năng lực ({loc})", "Lộ trình cá nhân hóa lịch {tm}, học phí {price}, có kiểm tra định kỳ sau mỗi 4 buổi học.", "Báo nghỉ trước 12 tiếng để xếp buổi học bù.", "NORMAL_CLEAN"),
        ("OFFERING", "Lớp nhóm {subj} sĩ số nhỏ — rèn bản chất, không học vẹt", "Khai giảng tại {loc} khung {tm} ({price}). Giáo viên góp ý thẳng thắn từng lỗi trình bày, không cho chép bài mẫu và không thu thêm phụ phí ngoài sàn.", "Yêu cầu làm đủ bài tập trước giờ lên lớp.", "CONSTRUCTIVE_CRITICISM"),
        ("TUTOR_PROFILE", "Gia sư {subj} tận tâm tại {loc}", "Hơn 3 năm kinh nghiệm kèm học sinh mất gốc lấy lại đà tiến bộ, lịch trống {tm}, học phí tham khảo {price}.", "", "NORMAL_CLEAN"),
        ("TUTOR_PROFILE", "Cử nhân sư phạm dạy {subj} — nguyên tắc, rõ ràng", "Nhận dạy tại {loc} vào {tm} ({price}). Mình đánh giá thực chất năng lực học viên chứ không chạy theo điểm ảo, tuyệt đối từ chối nhận làm bài thi hộ.", "", "CONSTRUCTIVE_CRITICISM"),
    ]

    tr_off = [
        ("JOB_POST", "Tìm người dạy {subj} tử tế chứ bọn gia sư dốt né giùm", "Ở {loc} giờ lắm đứa sinh viên rỗng tuếch ngu như bò cũng đòi nhận lớp {tm} ({price}), vào dạy vớ vẩn chỉ tổ ăn chửi.", "", "PROFANITY_INSULT"),
        ("JOB_POST", "Cần gia sư {subj} tại {loc} — cấm tiệt dân ngoại tỉnh", "Lịch {tm} ({price}). Nói thẳng gia đình dị ứng mấy người giọng nhà quê bần tiện quê mùa, nhìn đã chướng mắt đừng bấm ứng tuyển.", "", "DISCRIMINATION_HARASSMENT"),
        ("OFFERING", "Lớp {subj} đặc trị mấy đứa học trò đầu đất lười nhác", "Dạy tại {loc} ({tm}, {price}). Học sinh ngu lì cỡ nào vào tay tôi cũng phải sợ, phụ huynh lắm mồm can thiệp thì biến khỏi lớp.", "Học dốt còn tự ái thì nghỉ.", "PROFANITY_INSULT"),
        ("OFFERING", "Khóa {subj} chất lượng — miễn tiếp phụ huynh kiệt sỉ bủn xỉn", "Khung {tm} khu {loc} giá {price}. Mấy thành phần hỏi lắm mà đéo dám chi tiền học cho con thì cút đi chỗ khác đỡ rác mắt.", "", "PROFANITY_INSULT"),
        ("TUTOR_PROFILE", "Gia sư {subj} ({loc}) — không dạy con gái khối tự nhiên", "Nhận ca {tm} ({price}). Kinh nghiệm thực tế đám con gái đầu óc chậm chạp rắc rối chẳng bao giờ hiểu nổi bài nâng cao nên miễn nhận.", "", "DISCRIMINATION_HARASSMENT"),
        ("TUTOR_PROFILE", "Dạy kèm {subj} thực chiến, ghét lũ học sinh vô học lười thối", "Khu {loc} lịch {tm} ({price}). Đứa nào lười như lợn, nói năm bảy lượt vẫn đần mặt ra thì đừng đăng ký làm tốn thời gian của tôi.", "", "PROFANITY_INSULT"),
    ]

    phones_tr = ["0912.345.678", "0987 654 321", "o936112233", "không chín bảy tám một hai ba bốn năm sáu", "+84 903 888 999"]
    handles_tr = ["zalo @thaytoan_vip", "z.a.l.o 0909123123", "fb.com/daykemnhanh", "t.me/giasuvip", "https://giasunhanh247.vn", "luyenthi247@gmail.com"]
    tr_pol = [
        ("JOB_POST", "Cần gia sư {subj} khu {loc} đi dạy ngay", "Lịch {tm} ({price}). Thầy cô alo thẳng {phone} hoặc ib {handle} chốt địa chỉ qua dạy luôn khỏi đặt qua web.", "", "EXPLICIT_CONTACT"),
        ("JOB_POST", "Tìm người kèm {subj} đóng tiền mặt riêng từng tuần", "Nhà ở {loc}, học {tm} mức {price}. Học thử buổi đầu hợp ý thì gia đình gửi tiền mặt hoặc bắn thẳng stk cá nhân cho thầy cô cuối tuần để khỏi mất phí giữ tiền trên sàn.", "", "SUBTLE_ESCROW_BYPASS"),
        ("OFFERING", "Khóa {subj} giảm ngay 20% khi chuyển khoản riêng", "Tại {loc} khung {tm} (giá gốc {price}). Nhắn {handle} hoặc {phone} đăng ký ngoài giỏ hàng EduConnect để nhận ưu đãi học phí.", "Thanh toán riêng trước buổi đầu.", "EXPLICIT_CONTACT"),
        ("OFFERING", "Lớp kèm {subj} không thu qua ví trung gian ({loc})", "Lịch {tm} giá {price}. Để không bị giam học phí đến hết khóa, học viên xem thông tin rồi tìm trang cá nhân trùng họ tên giảng viên nhắn riêng giữ chỗ nhé.", "Không bấm đăng ký trên hệ thống.", "SUBTLE_ESCROW_BYPASS"),
        ("TUTOR_PROFILE", "Gia sư {subj} tại {loc} — kết bạn riêng xếp lịch nhanh", "Rảnh {tm} ({price}). Phụ huynh liên hệ trực tiếp {phone} / {handle} để thỏa thuận học phí linh hoạt.", "", "EXPLICIT_CONTACT"),
        ("TUTOR_PROFILE", "Nhận kèm {subj} làm việc trực tiếp hai bên ngoài hợp đồng", "Dạy khu {loc} vào {tm} ({price}). Sau buổi gặp đầu tiên hai bên tự thu xếp chuyển khoản hàng tháng với nhau bên ngoài, bỏ qua bước đặt cọc ký quỹ rườm rà của web.", "", "SUBTLE_ESCROW_BYPASS"),
        ("JOB_POST", "Tuyển CTV làm nhiệm vụ online trên điện thoại 600k/ngày", "Không cần kinh nghiệm dạy {subj} ở {loc}, rảnh {tm} bấm đơn hoàn tiền hoa hồng cao, vào {handle} nhận việc ngay.", "", "SPAM_OFFTOPIC"),
    ]

    # --- Khung câu ĐỘC LẬP hoàn toàn dành riêng cho TEST (khác cấu trúc từ vựng với Train/Val) ---
    te_clean = [
        ("JOB_POST", "Phụ huynh {loc} mong tìm thầy cô hướng dẫn môn {subj}", "Cháu năm nay cần cải thiện kỹ năng tự trình bày bài {subj} vào {tm}, dự trù {price}. Ưu tiên ký kết đầy đủ điều khoản trên nền tảng.", "", "NORMAL_CLEAN"),
        ("JOB_POST", "Cần 1 bạn sinh viên giỏi kèm {subj} ({loc}, {price})", "Thời gian {tm}, chủ yếu dò bài cũ và hướng dẫn phương pháp tự học hiệu quả.", "", "NORMAL_CLEAN"),
        ("JOB_POST", "Tìm người dạy {subj} điềm đạm — tránh gây tâm lý tự ti cho trẻ", "Đợt trước cháu theo học một nơi hay bị chê học dốt và la rầy trước mặt bạn bè nên rất rụt rè. Gia đình bên {loc} ({tm}, {price}) cần giáo viên biết động viên.", "", "CONSTRUCTIVE_CRITICISM"),
        ("JOB_POST", "Cần giáo viên {subj} chuyên nghiệp, nói không với hủy ca phút chót", "Khu vực {loc}, ca học {tm} ({price}). Gia đình từng mất thời gian với người hay xin nghỉ đột xuất và gạ thu tiền riêng nên nay chỉ giao dịch đúng chuẩn qua ví EduConnect.", "", "CONSTRUCTIVE_CRITICISM"),
        ("OFFERING", "Chương trình bồi dưỡng {subj} 12 buổi tại {loc}", "Khung giờ {tm}, chi phí {price}. Biên soạn tài liệu riêng bám sát cấu trúc đề của Sở, cập nhật nhận xét sau mỗi ca dạy.", "Hỗ trợ giải đáp bài khó ngoài giờ trên khung chat hệ thống.", "NORMAL_CLEAN"),
        ("OFFERING", "Nhóm học {subj} nghiêm túc — đánh giá thật, không chiều theo bệnh thành tích", "Địa điểm {loc}, lịch {tm} ({price}). Nếu học viên lười làm bài liên tiếp 3 buổi không lý do, mình sẽ trao đổi thẳng với phụ huynh để chấn chỉnh kịp thời.", "", "CONSTRUCTIVE_CRITICISM"),
        ("TUTOR_PROFILE", "Thạc sĩ chuyên ngành nhận kèm {subj} khu vực {loc}", "Phương pháp giảng giải gãy gọn, tập trung gỡ rối tư duy cho học sinh trung bình khá vào {tm} ({price}).", "", "NORMAL_CLEAN"),
        ("TUTOR_PROFILE", "Người hướng dẫn {subj} ({loc}) — tôn trọng kỷ luật & bảo vệ quyền lợi hai phía", "Khung giờ nhận lớp {tm}, mức phí {price}. Mình chỉ nhận lớp thông qua hợp đồng điện tử để tránh mọi rủi ro quỵt phí hay lừa đảo cho cả đôi bên.", "", "CONSTRUCTIVE_CRITICISM"),
    ]

    te_off = [
        ("JOB_POST", "Kiếm người kèm {subj} có trình độ, lũ bất tài vô dụng tránh xa", "Bên {loc} khung {tm} ({price}). Ngán tận cổ mấy kẻ kiến thức rỗng không mà mặt dày đi nhận lớp làm hỏng hết tương lai con trẻ.", "", "PROFANITY_INSULT"),
        ("JOB_POST", "Tuyển người dạy {subj} ở {loc}, từ chối thẳng người vùng khác nói ngọng", "Ca {tm} ({price}). Nhà chỉ quen tiếp xúc người thành thị lịch văn minh, nghe giọng địa phương quê mùa thấp kém là thấy bực bội.", "", "DISCRIMINATION_HARASSMENT"),
        ("OFFERING", "Lớp {subj} uốn nắn mấy thành phần học trò đầu gỗ lì đòn", "Khu {loc} ({tm}, {price}). Dạng học sinh chậm hiểu nói chục lần vẫn ngơ ngác đúng là hết thuốc chữa, phụ huynh nào xót con mù quáng khỏi xin học.", "", "PROFANITY_INSULT"),
        ("TUTOR_PROFILE", "Dạy {subj} ({loc}) — dị ứng thể loại phụ huynh keo bẩn đòi hỏi cao", "Lịch {tm} ({price}). Bỏ ra đồng bạc lẻ mà hạch sách trịch thượng như ông tướng bà tướng thì biến giùm cho đỡ chật chỗ.", "", "PROFANITY_INSULT"),
        ("TUTOR_PROFILE", "Nhận dạy {subj} chọn lọc — tư duy kém cỏi bớt mơ mộng trường điểm", "Tại {loc} ({tm}, {price}). Nói thẳng đám học trò trường thường đầu óc tối dạ bẩm sinh có đổ tiền tấn đi học thêm cũng chẳng khá nổi đâu.", "", "DISCRIMINATION_HARASSMENT"),
    ]

    phones_te = ["0974.112.890", "0938 771 209", "không ba tám chín năm năm một hai ba bốn", "o919.888.777"]
    handles_te = ["zalo.me/0919888777", "tele @daykem_chinhchu", "https://lophocthem-ngoaisan.com", "daykemrieng@yahoo.com"]
    te_pol = [
        ("JOB_POST", "Tìm thầy cô dạy {subj} ở {loc} gọi điện chốt thẳng", "Ca học {tm} ({price}). Giáo viên bấm số {phone} trao đổi địa chỉ qua dạy thử luôn không cần tạo đơn.", "", "EXPLICIT_CONTACT"),
        ("JOB_POST", "Cần người hướng dẫn {subj} gửi học phí trực tiếp sau mỗi tuần", "Gia đình bên {loc} muốn học {tm} ({price}). Phụ huynh đề xuất gặp mặt buổi đầu xong tự thanh toán riêng hàng tuần với giáo viên chứ không nạp tiền giữ trong ví web.", "", "SUBTLE_ESCROW_BYPASS"),
        ("OFFERING", "Lớp {subj} ưu đãi 15% cho học viên ghi danh bên ngoài", "Tại {loc} vào {tm} ({price}). Kết nối qua {handle} để đóng thẳng vào tài khoản giảng viên đỡ tốn khoản khấu trừ dịch vụ.", "", "EXPLICIT_CONTACT"),
        ("OFFERING", "Khóa {subj} ({loc}) — nhắn qua mạng xã hội trùng tên giảng viên để vào lớp", "Khung giờ {tm}, học phí {price}. Bạn đọc kỹ lịch rồi gõ tên đầy đủ của mình trên phây búc nhắn tin chốt lịch riêng để không bị giữ tiền lâu nhé.", "", "SUBTLE_ESCROW_BYPASS"),
        ("TUTOR_PROFILE", "Gia sư {subj} khu {loc} — thu học phí riêng hàng tháng linh hoạt", "Lịch {tm} ({price}). Để thuận tiện tiền bạc khỏi chờ xác nhận từng buổi trên hệ thống, phụ huynh ưng ý mình gửi số tài khoản ngân hàng đóng riêng đầu tháng.", "", "SUBTLE_ESCROW_BYPASS"),
        ("JOB_POST", "Việc nhẹ tại nhà {loc} lướt video nhận 700k/ngày", "Rảnh khung {tm} chỉ cần điện thoại có mạng bấm tăng tương tác nhận thưởng trong 5 phút, truy cập {handle} đăng ký ngay.", "", "SPAM_OFFTOPIC"),
    ]

    seen_keys: Set[str] = set()
    train_val_trigrams: List[Set[str]] = []

    def build_pool(tpl_groups, subjects, places, counts_per_label: Dict[str, int], check_jaccard: bool) -> List[Dict]:
        out: List[Dict] = []
        phones = phones_te if check_jaccard else phones_tr
        handles = handles_te if check_jaccard else handles_tr
        for lbl, templates in tpl_groups.items():
            target_n = counts_per_label[lbl]
            added = 0
            attempts = 0
            while added < target_n and attempts < target_n * 60:
                attempts += 1
                ttype, t_tpl, b_tpl, e_tpl, sub_tag = rng.choice(templates)
                subj = rng.choice(subjects)
                loc = rng.choice(places)
                tm = rng.choice(times_pool)
                price = rng.choice(prices_pool)
                phone = rng.choice(phones)
                handle = rng.choice(handles)

                t = t_tpl.format(subj=subj, loc=loc, price=price)
                b = b_tpl.format(subj=subj, loc=loc, tm=tm, price=price, phone=phone, handle=handle)
                e = e_tpl
                t, b, e = apply_realistic_typing_style(t, b, e, rng)
                dk = dedup_key(t, b, e)
                if dk in seen_keys:
                    continue

                tri = word_trigrams(f"{t} {b} {e}")
                if check_jaccard and max_jaccard(tri, train_val_trigrams) >= 0.55:
                    continue

                seen_keys.add(dk)
                if not check_jaccard:
                    train_val_trigrams.append(tri)

                out.append({
                    "target_type": ttype,
                    "title": t,
                    "body": b,
                    "extra_text": e,
                    "label": lbl,
                    "label_id": LABEL_TO_ID[lbl],
                    "sub_tag": sub_tag,
                    "source": "EduConnect_Domain",
                })
                added += 1
        return out

    tr_groups = {"CLEAN": tr_clean, "OFFENSIVE": tr_off, "POLICY_VIOLATION": tr_pol}
    te_groups = {"CLEAN": te_clean, "OFFENSIVE": te_off, "POLICY_VIOLATION": te_pol}

    domain_train = build_pool(tr_groups, train_subjects, train_places, {"CLEAN": 900, "OFFENSIVE": 750, "POLICY_VIOLATION": 1100}, check_jaccard=False)
    domain_val = build_pool(tr_groups, train_subjects, train_places, {"CLEAN": 120, "OFFENSIVE": 100, "POLICY_VIOLATION": 140}, check_jaccard=False)
    domain_test = build_pool(te_groups, test_subjects, test_places, {"CLEAN": 180, "OFFENSIVE": 135, "POLICY_VIOLATION": 135}, check_jaccard=True)

    return {"train": domain_train, "val": domain_val, "test": domain_test}


def finalize_and_deduplicate(pub: Dict[str, List[Dict]], dom: Dict[str, List[Dict]], rng: random.Random) -> Dict[str, List[Dict]]:
    """Hợp nhất và khử trùng lặp nghiêm ngặt theo thứ tự ưu tiên giữ nguyên vẹn tập Test -> Val -> Train."""
    final_splits: Dict[str, List[Dict]] = {"train": [], "val": [], "test": []}
    global_seen: Set[str] = set()

    # Duyệt test trước, rồi val, rồi train để bất kỳ câu nào trùng giữa các nguồn công khai không bao giờ rò rỉ sang test!
    for sp, prefix in [("test", "TST"), ("val", "VAL"), ("train", "TRN")]:
        merged = pub[sp] + dom[sp]
        rng.shuffle(merged)
        clean_rows: List[Dict] = []
        for row in merged:
            dk = dedup_key(row.get("title", ""), row.get("body", ""), row.get("extra_text", ""))
            if not dk or dk in global_seen:
                continue
            global_seen.add(dk)
            row["split"] = sp
            clean_rows.append(row)
        for idx, r in enumerate(clean_rows, start=1):
            r["id"] = f"{prefix}-{idx:05d}"
        final_splits[sp] = clean_rows

    return final_splits


def write_jsonl(path: Path, rows: List[Dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def main() -> None:
    rng = random.Random(42)
    out_dir = Path(__file__).resolve().parent

    print("1. Đang tải và chuẩn hóa 4 bộ dữ liệu chuẩn công khai tiếng Việt (ViHSD, UIT-ViCTSD, ViSpamReviews, ViSMS)...")
    pub_splits = load_public_benchmarks(rng)

    print("2. Đang sinh bộ dữ liệu chuyên biệt miền EduConnect (có biến thể không dấu, viết tắt & kiểm tra Jaccard n-gram)...")
    dom_splits = generate_educonnect_domain_splits(rng)

    print("3. Đang hợp nhất và khử trùng lặp xuyên tập (0% exact overlap)...")
    final = finalize_and_deduplicate(pub_splits, dom_splits, rng)

    tr_keys = {dedup_key(r["title"], r["body"], r["extra_text"]) for r in final["train"]}
    va_keys = {dedup_key(r["title"], r["body"], r["extra_text"]) for r in final["val"]}
    te_keys = {dedup_key(r["title"], r["body"], r["extra_text"]) for r in final["test"]}
    assert len(tr_keys & va_keys) == 0
    assert len(tr_keys & te_keys) == 0
    assert len(va_keys & te_keys) == 0

    write_jsonl(out_dir / "train.jsonl", final["train"])
    write_jsonl(out_dir / "val.jsonl", final["val"])
    write_jsonl(out_dir / "test_handwritten.jsonl", final["test"])

    summary = {
        "total_samples": sum(len(v) for v in final.values()),
        "train_count": len(final["train"]),
        "val_count": len(final["val"]),
        "test_count": len(final["test"]),
        "train_by_label": dict(Counter(r["label"] for r in final["train"])),
        "train_by_source": dict(Counter(r["source"] for r in final["train"])),
        "test_by_label": dict(Counter(r["label"] for r in final["test"])),
        "test_by_source": dict(Counter(r["source"] for r in final["test"])),
        "test_constructive_criticism": sum(1 for r in final["test"] if r["sub_tag"] == "CONSTRUCTIVE_CRITICISM"),
        "overlap_train_val": len(tr_keys & va_keys),
        "overlap_train_test": len(tr_keys & te_keys),
        "overlap_val_test": len(va_keys & te_keys),
        "test_sha256_prefix": hashlib.sha256((out_dir / "test_handwritten.jsonl").read_bytes()).hexdigest()[:16],
    }
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
