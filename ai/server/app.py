"""
Dịch vụ FastAPI suy luận AI hỗ trợ duyệt tin đăng & hồ sơ hai chiều EduConnect (BS01).
- Chạy trên VPS InstaBox (CPU) hoặc máy cục bộ.
- Ưu tiên nạp trọng số fine-tune `vinai/phobert-base` + Temperature Scaling + Ngưỡng kép từ `model_bundle/`.
- Nếu chưa đẩy `model_bundle/` lên, tự động khởi tạo mô hình dự phòng hiệu chuẩn `TF-IDF + LogisticRegression`
  kết hợp tầng luật `rules.py`, đồng thời hỗ trợ nạp nóng (`POST /admin/reload-model`) ngay khi đẩy model từ Colab.
"""
from __future__ import annotations

import json
import math
import os
import secrets
import threading
import time
from pathlib import Path
from typing import Dict, List, Optional

from fastapi import Depends, FastAPI, Header, HTTPException, status
from pydantic import BaseModel, Field

from rules import RuleMatch, evaluate_rules, normalize_text

BASE_DIR = Path(__file__).resolve().parent
DEFAULT_MODEL_DIR = Path(os.getenv("EDUCONNECT_MODEL_DIR", str(BASE_DIR / "model_bundle")))
DATASET_DIR = Path(os.getenv("EDUCONNECT_DATASET_DIR", str(BASE_DIR.parent / "dataset")))
API_KEY = os.getenv("EDUCONNECT_AI_API_KEY", "").strip()
# Mặc định dùng FP32 trên CPU (~20ms/mẫu) để bảo toàn 100% xác suất đã hiệu chuẩn Temperature Scaling trên GPU;
# chỉ bật int8 khi đặt rõ EDUCONNECT_QUANTIZE_INT8=1.
QUANTIZE_INT8 = os.getenv("EDUCONNECT_QUANTIZE_INT8", "0").strip() == "1"

ID_TO_LABEL = {0: "CLEAN", 1: "OFFENSIVE", 2: "POLICY_VIOLATION"}
STARTED_AT = time.time()


class ModerateTextRequest(BaseModel):
    target_type: str = Field(default="JOB_POST", max_length=32)
    target_id: Optional[int] = None
    content_version: Optional[int] = 0
    title: str = Field(default="", max_length=500)
    body: str = Field(default="", max_length=5000)
    extra_text: str = Field(default="", max_length=3000)


class ModerateTextResponse(BaseModel):
    target_type: str
    target_id: Optional[int]
    content_version: Optional[int]
    triage_group: str
    predicted_label: str
    probabilities: Dict[str, float]
    clean_prob: float
    offensive_prob: float
    policy_prob: float
    matched_rule: Optional[str] = None
    reason: str
    suggested_reject_note: Optional[str] = None
    model_version: str
    mode: str
    latency_ms: int


def verify_api_key(authorization: Optional[str] = Header(default=None)) -> None:
    if not API_KEY:
        return
    if not authorization or not authorization.startswith("Bearer "):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Missing Bearer token")
    provided = authorization[len("Bearer "):].strip()
    if not secrets.compare_digest(provided, API_KEY):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Invalid Bearer token")


def softmax_scaled(logits: List[float], temperature: float) -> List[float]:
    t = max(0.05, float(temperature))
    scaled = [x / t for x in logits]
    m = max(scaled)
    exps = [math.exp(x - m) for x in scaled]
    total = sum(exps)
    return [e / total for e in exps]


def build_combined_text(target_type: str, title: str, body: str, extra_text: str) -> str:
    norm_title = normalize_text(title)
    body_merged = " ".join(p for p in [normalize_text(body), normalize_text(extra_text)] if p)
    joined = " . ".join(p for p in [norm_title, body_merged] if p)
    prefix = {
        "JOB_POST": "[TIN_TIM_GIA_SU]",
        "OFFERING": "[KHOA_HOC]",
        "TUTOR_PROFILE": "[HO_SO_GIA_SU]",
    }.get(target_type.upper(), "[NOI_DUNG]")
    return f"{prefix} {joined}".strip()


def word_segment_vi(text: str) -> str:
    try:
        from pyvi import ViTokenizer
        return ViTokenizer.tokenize(text)
    except Exception:
        return text


class ModerationEngine:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.mode: str = "rules-only"
        self.model_version: str = "rules-bootstrap-v1"
        self.temperature: float = 1.0
        self.tau_approve: float = 0.85
        self.tau_violation: float = 0.70
        self._hf_tokenizer = None
        self._hf_model = None
        self._hf_use_word_seg: bool = True
        self._sklearn_pipeline = None
        self.reload()

    def reload(self) -> Dict[str, object]:
        with self._lock:
            if (DEFAULT_MODEL_DIR / "config.json").is_file():
                try:
                    self._load_phobert_bundle(DEFAULT_MODEL_DIR)
                    return self.status_dict()
                except Exception as exc:
                    print(f"[WARN] Failed loading PhoBERT bundle from {DEFAULT_MODEL_DIR}: {exc}")

            if (DATASET_DIR / "train.jsonl").is_file():
                try:
                    self._load_tfidf_fallback(DATASET_DIR)
                    return self.status_dict()
                except Exception as exc:
                    print(f"[WARN] Failed fitting TF-IDF fallback: {exc}")

            self._hf_tokenizer = None
            self._hf_model = None
            self._sklearn_pipeline = None
            self.mode = "rules-only"
            self.model_version = "rules-bootstrap-v1"
            return self.status_dict()

    def _load_phobert_bundle(self, bundle_dir: Path) -> None:
        import torch
        from transformers import AutoModelForSequenceClassification, AutoTokenizer

        meta_path = bundle_dir / "calibration.json"
        meta = {}
        if meta_path.is_file():
            meta = json.loads(meta_path.read_text(encoding="utf-8"))

        tokenizer = AutoTokenizer.from_pretrained(str(bundle_dir), use_fast=False)
        model = AutoModelForSequenceClassification.from_pretrained(str(bundle_dir))
        model.eval()
        model.to("cpu")

        if QUANTIZE_INT8:
            try:
                model = torch.ao.quantization.quantize_dynamic(
                    model, {torch.nn.Linear}, dtype=torch.qint8
                )
            except Exception as q_exc:
                print(f"[INFO] Dynamic int8 quantization skipped: {q_exc}")

        self._hf_tokenizer = tokenizer
        self._hf_model = model
        self._sklearn_pipeline = None
        self._hf_use_word_seg = bool(meta.get("use_word_segmentation", True))
        self.temperature = float(meta.get("temperature", 1.0))
        self.tau_approve = float(meta.get("tau_approve", 0.85))
        self.tau_violation = float(meta.get("tau_violation", 0.70))
        self.model_version = str(meta.get("model_version", "phobert-base-educonnect-v1"))
        self.mode = "phobert-finetuned"

    def _load_tfidf_fallback(self, data_dir: Path) -> None:
        import joblib
        from sklearn.feature_extraction.text import TfidfVectorizer
        from sklearn.linear_model import LogisticRegression
        from sklearn.pipeline import FeatureUnion, Pipeline

        split_paths = [data_dir / s for s in ["train.jsonl", "val.jsonl"] if (data_dir / s).is_file()]
        sig = tuple((p.name, p.stat().st_size, int(p.stat().st_mtime)) for p in split_paths)
        cache_path = BASE_DIR / "tfidf_fallback.joblib"

        pipe = None
        if cache_path.is_file():
            try:
                cached = joblib.load(cache_path)
                if isinstance(cached, dict) and cached.get("sig") == sig and cached.get("pipeline") is not None:
                    pipe = cached["pipeline"]
            except Exception as exc:
                print(f"[INFO] Ignoring stale TF-IDF cache: {exc}")

        if pipe is None:
            texts: List[str] = []
            labels: List[int] = []
            for p in split_paths:
                for line in p.read_text(encoding="utf-8").splitlines():
                    if not line.strip():
                        continue
                    row = json.loads(line)
                    combined = build_combined_text(
                        row.get("target_type", "JOB_POST"),
                        row.get("title", ""),
                        row.get("body", ""),
                        row.get("extra_text", ""),
                    )
                    texts.append(combined)
                    labels.append(int(row["label_id"]))

            pipe = Pipeline([
                ("features", FeatureUnion([
                    ("word", TfidfVectorizer(ngram_range=(1, 2), max_features=20000, sublinear_tf=True)),
                    ("char", TfidfVectorizer(analyzer="char_wb", ngram_range=(3, 5), max_features=20000, sublinear_tf=True)),
                ])),
                ("clf", LogisticRegression(C=2.0, max_iter=600, class_weight="balanced")),
            ])
            pipe.fit(texts, labels)
            try:
                joblib.dump({"sig": sig, "pipeline": pipe}, cache_path)
            except Exception as exc:
                print(f"[INFO] Could not persist TF-IDF cache: {exc}")

        self._sklearn_pipeline = pipe
        self._hf_model = None
        self._hf_tokenizer = None
        self.temperature = 1.0
        self.tau_approve = 0.85
        self.tau_violation = 0.70
        self.model_version = "tfidf-logreg-bootstrap-v2-19k"
        self.mode = "tfidf-calibrated-fallback"

    def predict_probs(self, target_type: str, title: str, body: str, extra_text: str) -> List[float]:
        combined = build_combined_text(target_type, title, body, extra_text)
        if self._hf_model is not None and self._hf_tokenizer is not None:
            import torch

            seg = word_segment_vi(combined) if self._hf_use_word_seg else combined
            encoded = self._hf_tokenizer(
                seg,
                truncation=True,
                max_length=256,
                padding=False,
                return_tensors="pt",
            )
            with torch.inference_mode():
                out = self._hf_model(**encoded)
                logits = out.logits[0].detach().cpu().tolist()
            return softmax_scaled(logits, self.temperature)

        if self._sklearn_pipeline is not None:
            probs = self._sklearn_pipeline.predict_proba([combined])[0].tolist()
            return [float(probs[0]), float(probs[1]), float(probs[2])]

        return [0.50, 0.25, 0.25]

    def moderate(self, req: ModerateTextRequest) -> ModerateTextResponse:
        t0 = time.perf_counter()
        raw_joined = " ".join(x for x in [req.title, req.body, req.extra_text] if x)
        rule_hit: Optional[RuleMatch] = evaluate_rules(raw_joined)
        probs = self.predict_probs(req.target_type, req.title, req.body, req.extra_text)
        p_clean, p_off, p_pol = probs[0], probs[1], probs[2]

        if rule_hit is not None:
            # Kết hợp luật xác định với xác suất mô hình: luôn đẩy vào nhóm VIOLATION_SUSPECTED
            if rule_hit.predicted_label == "OFFENSIVE":
                p_off = max(p_off, 0.92)
                p_clean = min(p_clean, 0.04)
                p_pol = max(0.0, 1.0 - p_clean - p_off)
            else:
                p_pol = max(p_pol, 0.93)
                p_clean = min(p_clean, 0.04)
                p_off = max(0.0, 1.0 - p_clean - p_pol)
            triage = "VIOLATION_SUSPECTED"
            pred_label = rule_hit.predicted_label
            reason = rule_hit.reason
            reject_note = rule_hit.suggested_reject_note
            matched_rule = rule_hit.rule_code
        else:
            matched_rule = None
            violation_risk = p_off + p_pol
            max_idx = max(range(3), key=lambda i: probs[i])
            pred_label = ID_TO_LABEL[max_idx]

            if p_clean >= self.tau_approve:
                triage = "SAFE_TO_APPROVE"
                pred_label = "CLEAN"
                reason = (
                    f"Nội dung hợp lệ với độ tin cậy cao ({p_clean * 100:.1f}%), không phát hiện thông tin liên hệ ngoài sàn hay ngôn từ công kích."
                )
                reject_note = None
            elif violation_risk >= self.tau_violation:
                triage = "VIOLATION_SUSPECTED"
                if p_off >= p_pol:
                    pred_label = "OFFENSIVE"
                    reason = f"Mô hình phát hiện dấu hiệu ngôn từ công kích / thiếu chuẩn mực (xác suất rủi ro {violation_risk * 100:.1f}%)."
                    reject_note = (
                        "Nội dung có dấu hiệu sử dụng từ ngữ công kích hoặc thiếu chuẩn mực sư phạm. "
                        "Vui lòng điều chỉnh lại cách diễn đạt lịch sự, khách quan trước khi gửi duyệt lại."
                    )
                else:
                    pred_label = "POLICY_VIOLATION"
                    reason = f"Mô hình phát hiện dấu hiệu điều hướng giao dịch ngoài nền tảng hoặc vi phạm chính sách ({violation_risk * 100:.1f}%)."
                    reject_note = (
                        "Nội dung có dấu hiệu đề xuất giao dịch/thanh toán bên ngoài hệ thống hợp đồng của EduConnect hoặc không đúng chủ đề học tập. "
                        "Vui lòng chỉnh sửa lại nội dung tuân thủ quy định nền tảng."
                    )
            else:
                triage = "NEEDS_REVIEW"
                reason = (
                    f"Độ tự tin của mô hình ở vùng trung gian (CLEAN {p_clean * 100:.1f}%, rủi ro {violation_risk * 100:.1f}%). "
                    "Khuyến nghị quản trị viên đọc kỹ ngữ cảnh trước khi quyết định."
                )
                reject_note = None

        elapsed_ms = max(1, int((time.perf_counter() - t0) * 1000))
        return ModerateTextResponse(
            target_type=req.target_type,
            target_id=req.target_id,
            content_version=req.content_version,
            triage_group=triage,
            predicted_label=pred_label,
            probabilities={
                "CLEAN": round(p_clean, 5),
                "OFFENSIVE": round(p_off, 5),
                "POLICY_VIOLATION": round(p_pol, 5),
            },
            clean_prob=round(p_clean, 5),
            offensive_prob=round(p_off, 5),
            policy_prob=round(p_pol, 5),
            matched_rule=matched_rule,
            reason=reason,
            suggested_reject_note=reject_note,
            model_version=self.model_version,
            mode=self.mode,
            latency_ms=elapsed_ms,
        )

    def status_dict(self) -> Dict[str, object]:
        return {
            "status": "ok",
            "mode": self.mode,
            "model_version": self.model_version,
            "temperature": round(self.temperature, 4),
            "thresholds": {
                "tau_approve": self.tau_approve,
                "tau_violation": self.tau_violation,
            },
            "model_bundle_present": (DEFAULT_MODEL_DIR / "config.json").is_file(),
            "uptime_sec": int(time.time() - STARTED_AT),
        }


engine = ModerationEngine()
app = FastAPI(
    title="EduConnect BS01 Moderation Inference API",
    version="1.0.0",
    description="Dịch vụ AI (PhoBERT + Rules) hỗ trợ sàng lọc tin tìm gia sư, khóa học và hồ sơ gia sư.",
)


@app.get("/health")
def health() -> Dict[str, object]:
    return engine.status_dict()


@app.post("/moderate/text", response_model=ModerateTextResponse, dependencies=[Depends(verify_api_key)])
def moderate_text(req: ModerateTextRequest) -> ModerateTextResponse:
    return engine.moderate(req)


@app.post("/admin/reload-model", dependencies=[Depends(verify_api_key)])
def reload_model() -> Dict[str, object]:
    return engine.reload()
