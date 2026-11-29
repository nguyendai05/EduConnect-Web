package com.educonnect.contract.service;

import com.educonnect.admin.domain.AuditLog;
import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.contract.CheckoutProperties;
import com.educonnect.contract.domain.Contract;
import com.educonnect.contract.domain.ContractSession;
import com.educonnect.contract.domain.ContractSessionStatus;
import com.educonnect.contract.domain.ContractStatus;
import com.educonnect.contract.repository.ContractSessionJpaRepository;
import com.educonnect.lesson.domain.EnrollmentStatus;
import com.educonnect.lesson.repository.EnrollmentJpaRepository;
import com.educonnect.notification.domain.Notification;
import com.educonnect.notification.repository.NotificationJpaRepository;
import com.educonnect.order.domain.Order;
import com.educonnect.order.domain.OrderStatus;
import com.educonnect.payment.domain.Payment;
import com.educonnect.payment.domain.PaymentAttempt;
import com.educonnect.payment.domain.PaymentAttemptStatus;
import com.educonnect.payment.domain.PaymentStatus;
import com.educonnect.payment.domain.Refund;
import com.educonnect.payment.domain.RefundDestination;
import com.educonnect.payment.domain.RefundStatus;
import com.educonnect.payment.domain.RefundStatusHistory;
import com.educonnect.payment.repository.PaymentAttemptJpaRepository;
import com.educonnect.payment.repository.PaymentJpaRepository;
import com.educonnect.payment.repository.RefundJpaRepository;
import com.educonnect.payment.repository.RefundStatusHistoryJpaRepository;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.wallet.domain.EntrySide;
import com.educonnect.wallet.domain.JournalKind;
import com.educonnect.wallet.domain.LedgerAccountKind;
import com.educonnect.wallet.domain.MoneyJournal;
import com.educonnect.wallet.service.LedgerService;
import com.educonnect.wallet.service.LedgerService.Line;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Hủy hợp đồng chưa thanh toán, gửi yêu cầu hủy hợp đồng đã thanh toán (học viên) và hoàn tiền phần chưa giải ngân (quản trị). */
@Service
@Profile("db-dev")
@Transactional
public class ContractLifecycleService {
    private ContractSessionJpaRepository sessions;
    private EnrollmentJpaRepository enrollments;
    private PaymentJpaRepository payments;
    private PaymentAttemptJpaRepository attempts;
    private RefundJpaRepository refunds;
    private RefundStatusHistoryJpaRepository refundHistory;
    private CheckoutProperties properties;
    private LedgerService ledger;
    private StatusRecorder status;
    private EntityManager entityManager;
    private Clock clock;
    private ObjectProvider<NotificationJpaRepository> notifications;
    private ObjectProvider<AuditLogJpaRepository> audits;

    public ContractLifecycleService(ContractSessionJpaRepository sessions, EnrollmentJpaRepository enrollments,
                                    PaymentJpaRepository payments, PaymentAttemptJpaRepository attempts,
                                    RefundJpaRepository refunds, RefundStatusHistoryJpaRepository refundHistory,
                                    CheckoutProperties properties, LedgerService ledger,
                                    StatusRecorder status, EntityManager entityManager, Clock clock,
                                    ObjectProvider<NotificationJpaRepository> notifications,
                                    ObjectProvider<AuditLogJpaRepository> audits) {
        this.sessions = sessions;
        this.enrollments = enrollments;
        this.payments = payments;
        this.attempts = attempts;
        this.refunds = refunds;
        this.refundHistory = refundHistory;
        this.properties = properties;
        this.ledger = ledger;
        this.status = status;
        this.entityManager = entityManager;
        this.clock = clock;
        this.notifications = notifications;
        this.audits = audits;
    }

    /** Học viên hủy hợp đồng chưa thanh toán: đơn và hợp đồng CANCELLED, nhả chỗ giữ, đóng thanh toán và lần thử đang chờ. */
    public void cancel(AccountPrincipal user, Long contractId, String reason) {
        String text = validateReason(reason, "hủy");
        Contract contract = lock(contractId);
        if (!contract.getLearnerId().equals(user.getId())) throw notFound();
        Order order = lockOrder(contract);
        if (contract.getStatus() != ContractStatus.AWAITING_PAYMENT || order.getStatus() != OrderStatus.AWAITING_PAYMENT) {
            throw new IllegalArgumentException("Hợp đồng đã thanh toán, hãy dùng mục Yêu cầu hủy & hoàn tiền để quản trị xét duyệt");
        }
        Instant now = clock.instant();
        status.order(order, OrderStatus.CANCELLED, user.getId(), "LEARNER", text, now);
        status.contract(contract, ContractStatus.CANCELLED, user.getId(), text, now);
        enrollments.findByContractId(contractId).ifPresent(e -> e.setStatus(EnrollmentStatus.CANCELLED));
        payments.findByOrderId(order.getId()).ifPresent(payment -> {
            if (payment.getStatus() != PaymentStatus.PENDING) return;
            payment.setStatus(PaymentStatus.CANCELLED);
            for (PaymentAttempt a : attempts.findByPaymentIdAndStatus(payment.getId(), PaymentAttemptStatus.PENDING)) {
                a.setStatus(PaymentAttemptStatus.CANCELLED);
            }
        });
        notifyUser(contract.getTutorId(), "contract-cancel:" + contractId, "CONTRACT_CANCELLED",
                "Hợp đồng chờ thanh toán đã bị hủy",
                "Học viên đã hủy hợp đồng " + contract.getPublicCode() + " (chưa thanh toán). Lý do: " + text,
                order.getId(), null, now);
        recordAudit(user.getId(), order.getId(), contract.getTutorId(), "CONTRACT_CANCEL_UNPAID",
                Map.of("contractId", contractId, "contractCode", contract.getPublicCode(), "reason", text), now);
    }

    /**
     * Học viên gửi yêu cầu hủy hợp đồng đang thực hiện (đã thanh toán): tạo yêu cầu hoàn phần ký quỹ chưa giải ngân (REQUESTED),
     * chuyển đơn và hợp đồng sang CANCELLATION_PENDING để Quản trị viên đối soát và thực hiện hoàn tiền.
     */
    public void requestCancellation(AccountPrincipal user, Long contractId, String reason) {
        String text = validateReason(reason, "yêu cầu hủy");
        Contract contract = lock(contractId);
        if (!contract.getLearnerId().equals(user.getId())) throw notFound();
        Order order = lockOrder(contract);
        if (contract.getStatus() == ContractStatus.CANCELLATION_PENDING || order.getStatus() == OrderStatus.CANCELLATION_PENDING) {
            throw new IllegalArgumentException("Hợp đồng này đã có yêu cầu hủy đang chờ quản trị xử lý");
        }
        if (contract.getStatus() != ContractStatus.ACTIVE
                || (order.getStatus() != OrderStatus.PAID && order.getStatus() != OrderStatus.IN_PROGRESS)) {
            throw new IllegalArgumentException("Chỉ gửi được yêu cầu hủy cho hợp đồng đang thực hiện");
        }
        Payment payment = payments.findByOrderId(order.getId())
                .filter(p -> p.getStatus() == PaymentStatus.FUNDED || p.getStatus() == PaymentStatus.REFUND_PENDING)
                .orElse(null);
        BigDecimal basis = computeRefundBasis(contractId);
        if (basis.signum() <= 0 || payment == null) {
            throw new IllegalArgumentException("Không còn buổi học chưa giải ngân nào để yêu cầu hoàn tiền");
        }
        Instant now = clock.instant();
        BigDecimal rate = properties.refundRate();

        Refund refund = refunds.findByContractIdAndStatus(contractId, RefundStatus.REQUESTED)
                .or(() -> refunds.findByContractIdAndStatus(contractId, RefundStatus.PROCESSING))
                .orElseGet(() -> {
                    Refund r = Refund.create();
                    r.setPaymentId(payment.getId());
                    r.setContractId(contractId);
                    r.setRequestKey("REQ-REFUND-" + contractId + "-" + UUID.randomUUID());
                    r.setBasisAmountSnapshot(basis);
                    r.setRefundRateSnapshot(rate);
                    r.setAmount(basis.multiply(rate).setScale(0, RoundingMode.HALF_UP));
                    r.setPolicyVersion(properties.feePolicyVersion());
                    r.setDestination(RefundDestination.WALLET);
                    r.setStatus(RefundStatus.REQUESTED);
                    r.setRequestedBy(user.getId());
                    r.setReason(text);
                    r.setRequestedAt(now);
                    return refunds.save(r);
                });

        RefundStatusHistory history = RefundStatusHistory.create();
        history.setRefundId(refund.getId());
        history.setFromStatus(null);
        history.setToStatus(RefundStatus.REQUESTED.name());
        history.setActorUserId(user.getId());
        history.setReason(text);
        history.setChangedAt(now);
        refundHistory.save(history);

        payment.setStatus(PaymentStatus.REFUND_PENDING);
        status.order(order, OrderStatus.CANCELLATION_PENDING, user.getId(), "LEARNER", text, now);
        status.contract(contract, ContractStatus.CANCELLATION_PENDING, user.getId(), text, now);

        notifyUser(contract.getTutorId(), "cancel-req:tutor:" + contractId + ":" + refund.getId(), "CANCELLATION_REQUESTED",
                "Học viên gửi yêu cầu hủy hợp đồng " + contract.getPublicCode(),
                "Học viên đã gửi yêu cầu hủy và hoàn tiền phần chưa giải ngân cho hợp đồng " + contract.getPublicCode() + ". Lý do: " + text,
                order.getId(), refund.getId(), now);
        recordAudit(user.getId(), order.getId(), contract.getTutorId(), "CONTRACT_CANCEL_REQUESTED",
                Map.of("contractId", contractId, "refundId", refund.getId(), "basisAmount", basis, "reason", text), now);
    }

    /**
     * Quản trị hoàn tiền cho học viên (từ hợp đồng ACTIVE hoặc yêu cầu hủy CANCELLATION_PENDING):
     * hoàn phần ký quỹ của các buổi chưa giải ngân vào ví học viên (theo tỷ lệ hoàn đang áp dụng, phần không hoàn vào doanh thu nền tảng),
     * rồi hủy hợp đồng và nhả chỗ giữ.
     */
    public void refund(AccountPrincipal admin, Long contractId, String reason) {
        if (admin == null || admin.getAuthorities().stream().noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ quản trị viên mới có quyền thực hiện hoàn tiền");
        }
        String text = validateReason(reason, "hoàn tiền");
        Contract contract = lock(contractId);
        Order order = lockOrder(contract);
        if (contract.getStatus() != ContractStatus.ACTIVE && contract.getStatus() != ContractStatus.CANCELLATION_PENDING) {
            throw new IllegalArgumentException("Chỉ hoàn tiền cho hợp đồng đang thực hiện hoặc đang chờ hủy");
        }

        Long escrow = ledger.escrowAccount(contractId);
        ledger.lock(escrow);
        BigDecimal escrowBalance = ledger.balance(escrow);

        List<ContractSession> open = sessions.findByContractIdAndStatusIn(contractId,
                List.of(ContractSessionStatus.HELD, ContractSessionStatus.ATTENDED));
        List<ContractSession> allSessions = sessions.findByContractIdOrderBySessionNumber(contractId);
        BigDecimal basis = !open.isEmpty()
                ? open.stream().map(ContractSession::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add)
                : (allSessions.isEmpty() ? escrowBalance : BigDecimal.ZERO);

        Payment payment = payments.findByOrderId(order.getId())
                .filter(p -> p.getStatus() == PaymentStatus.FUNDED || p.getStatus() == PaymentStatus.REFUND_PENDING)
                .orElse(null);
        if (basis.signum() <= 0 || payment == null) {
            throw new IllegalArgumentException("Không còn phần tiền nào để hoàn");
        }
        if (escrowBalance.compareTo(basis) < 0) {
            throw new IllegalStateException("Ký quỹ không đủ để hoàn tiền");
        }
        Instant now = clock.instant();
        BigDecimal rate = properties.refundRate();
        BigDecimal refundAmount = basis.multiply(rate).setScale(0, RoundingMode.HALF_UP);

        Refund existingPending = refunds.findByContractIdAndStatus(contractId, RefundStatus.REQUESTED)
                .or(() -> refunds.findByContractIdAndStatus(contractId, RefundStatus.PROCESSING))
                .orElse(null);
        Refund refund;
        String prevRefundStatus = null;
        if (existingPending != null) {
            prevRefundStatus = existingPending.getStatus().name();
            existingPending.setBasisAmountSnapshot(basis);
            existingPending.setRefundRateSnapshot(rate);
            existingPending.setAmount(refundAmount);
            existingPending.setDestination(RefundDestination.WALLET);
            existingPending.setStatus(RefundStatus.SUCCEEDED);
            existingPending.setReason(text);
            existingPending.setProcessedAt(now);
            refund = refunds.saveAndFlush(existingPending);
        } else {
            refund = Refund.create();
            refund.setPaymentId(payment.getId());
            refund.setContractId(contractId);
            refund.setRequestKey("REFUND-" + contractId + "-" + UUID.randomUUID());
            refund.setBasisAmountSnapshot(basis);
            refund.setRefundRateSnapshot(rate);
            refund.setAmount(refundAmount);
            refund.setPolicyVersion(properties.feePolicyVersion());
            refund.setDestination(RefundDestination.WALLET);
            refund.setStatus(RefundStatus.SUCCEEDED);
            refund.setRequestedBy(admin.getId());
            refund.setReason(text);
            refund.setRequestedAt(now);
            refund.setProcessedAt(now);
            refund = refunds.saveAndFlush(refund);
        }

        RefundStatusHistory history = RefundStatusHistory.create();
        history.setRefundId(refund.getId());
        history.setFromStatus(prevRefundStatus);
        history.setToStatus(RefundStatus.SUCCEEDED.name());
        history.setActorUserId(admin.getId());
        history.setReason(text);
        history.setChangedAt(now);
        refundHistory.save(history);

        MoneyJournal journal = ledger.newJournal("REFUND-" + refund.getId(), JournalKind.REFUND,
                "Hoàn tiền hợp đồng " + contract.getPublicCode());
        journal.setRefundId(refund.getId());
        journal.setContractId(contractId);
        List<Line> lines = new ArrayList<>();
        lines.add(new Line(escrow, EntrySide.DEBIT, basis));
        lines.add(new Line(ledger.walletAccount(contract.getLearnerId()), EntrySide.CREDIT, refund.getAmount()));
        BigDecimal kept = basis.subtract(refund.getAmount());
        if (kept.signum() > 0) lines.add(new Line(ledger.systemAccount(LedgerAccountKind.PLATFORM_REVENUE), EntrySide.CREDIT, kept));
        ledger.post(journal, lines);

        open.forEach(s -> s.setStatus(ContractSessionStatus.REFUNDED));
        boolean anyReleased = !sessions.findByContractIdAndStatusIn(contractId, List.of(ContractSessionStatus.RELEASED)).isEmpty()
                || escrowBalance.compareTo(payment.getAmount()) < 0;
        payment.setStatus(kept.signum() > 0 || anyReleased ? PaymentStatus.PARTIALLY_REFUNDED : PaymentStatus.REFUNDED);

        if (order.getStatus() != OrderStatus.CANCELLATION_PENDING) {
            status.order(order, OrderStatus.CANCELLATION_PENDING, admin.getId(), "ADMIN", text, now);
        }
        status.order(order, OrderStatus.CANCELLED, admin.getId(), "ADMIN", text, now);
        status.contract(contract, ContractStatus.CANCELLED, admin.getId(), text, now);
        enrollments.findByContractId(contractId).ifPresent(e -> e.setStatus(EnrollmentStatus.CANCELLED));

        notifyUser(contract.getLearnerId(), "refund-done:learner:" + refund.getId(), "CONTRACT_REFUNDED",
                "Đã hoàn tiền hợp đồng " + contract.getPublicCode(),
                "Quản trị viên đã hoàn phần học phí chưa giải ngân vào ví EduConnect của bạn và đóng hợp đồng. Ghi chú: " + text,
                order.getId(), refund.getId(), now);
        notifyUser(contract.getTutorId(), "refund-done:tutor:" + refund.getId(), "CONTRACT_REFUNDED",
                "Hợp đồng " + contract.getPublicCode() + " đã hủy và hoàn phần chưa học",
                "Quản trị viên đã hoàn phần buổi chưa giải ngân về ví học viên (các buổi đã giải ngân trước đó được giữ nguyên). Lý do: " + text,
                order.getId(), refund.getId(), now);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("contractId", contractId);
        meta.put("contractCode", contract.getPublicCode());
        meta.put("refundId", refund.getId());
        meta.put("basisAmount", basis);
        meta.put("refundAmount", refund.getAmount());
        meta.put("reason", text);
        recordAudit(admin.getId(), order.getId(), contract.getLearnerId(), "CONTRACT_REFUND", meta, now);
    }

    private BigDecimal computeRefundBasis(Long contractId) {
        List<ContractSession> open = sessions.findByContractIdAndStatusIn(contractId,
                List.of(ContractSessionStatus.HELD, ContractSessionStatus.ATTENDED));
        if (!open.isEmpty()) {
            return open.stream().map(ContractSession::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        if (sessions.findByContractIdOrderBySessionNumber(contractId).isEmpty()) {
            return ledger.balance(ledger.escrowAccount(contractId));
        }
        return BigDecimal.ZERO;
    }

    private static String validateReason(String reason, String actionLabel) {
        if (reason == null || reason.trim().length() < 5 || reason.trim().length() > 400) {
            throw new IllegalArgumentException("Vui lòng nhập lý do " + actionLabel + " (5 đến 400 ký tự)");
        }
        return reason.trim();
    }

    private void notifyUser(Long recipientId, String eventKey, String type, String title, String body,
                            Long orderId, Long refundId, Instant now) {
        NotificationJpaRepository repo = notifications != null ? notifications.getIfAvailable() : null;
        if (repo == null || recipientId == null) return;
        Notification n = Notification.create();
        n.setRecipientUserId(recipientId);
        n.setEventKey(eventKey);
        n.setNotificationType(type);
        n.setTitle(title);
        n.setBody(body.length() <= 1000 ? body : body.substring(0, 999) + "…");
        n.setOrderId(orderId);
        n.setRefundId(refundId);
        n.setCreatedAt(now);
        repo.save(n);
    }

    private void recordAudit(Long actorId, Long orderId, Long targetUserId, String actionCode,
                             Map<String, Object> metadata, Instant now) {
        AuditLogJpaRepository repo = audits != null ? audits.getIfAvailable() : null;
        if (repo == null) return;
        AuditLog log = AuditLog.create();
        log.setActorUserId(actorId);
        log.setOrderId(orderId);
        log.setTargetUserId(targetUserId);
        log.setActionCode(actionCode);
        log.setMetadata(metadata);
        log.setCreatedAt(now);
        repo.save(log);
    }

    private Contract lock(Long contractId) {
        Contract contract = entityManager.find(Contract.class, contractId, LockModeType.PESSIMISTIC_WRITE);
        if (contract == null) throw notFound();
        return contract;
    }

    private Order lockOrder(Contract contract) {
        Order order = contract.getOrderItemReference().getOrderReference();
        entityManager.refresh(order, LockModeType.PESSIMISTIC_WRITE);
        return order;
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy hợp đồng");
    }
}
