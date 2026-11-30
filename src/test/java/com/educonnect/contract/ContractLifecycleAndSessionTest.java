package com.educonnect.contract;

import com.educonnect.admin.repository.AuditLogJpaRepository;
import com.educonnect.contract.domain.Contract;
import com.educonnect.contract.domain.ContractSession;
import com.educonnect.contract.domain.ContractSessionStatus;
import com.educonnect.contract.domain.ContractStatus;
import com.educonnect.contract.repository.ContractSessionJpaRepository;
import com.educonnect.contract.service.ContractLifecycleService;
import com.educonnect.contract.service.ContractSessionService;
import com.educonnect.contract.service.StatusRecorder;
import com.educonnect.lesson.domain.Enrollment;
import com.educonnect.lesson.domain.EnrollmentStatus;
import com.educonnect.lesson.repository.EnrollmentJpaRepository;
import com.educonnect.notification.repository.NotificationJpaRepository;
import com.educonnect.order.domain.Order;
import com.educonnect.order.domain.OrderItem;
import com.educonnect.order.domain.OrderStatus;
import com.educonnect.payment.domain.Payment;
import com.educonnect.payment.domain.PaymentAttempt;
import com.educonnect.payment.domain.PaymentAttemptStatus;
import com.educonnect.payment.domain.PaymentStatus;
import com.educonnect.payment.domain.Refund;
import com.educonnect.payment.domain.RefundStatus;
import com.educonnect.payment.repository.PaymentAttemptJpaRepository;
import com.educonnect.payment.repository.PaymentJpaRepository;
import com.educonnect.payment.repository.RefundJpaRepository;
import com.educonnect.payment.repository.RefundStatusHistoryJpaRepository;
import com.educonnect.security.AccountPrincipal;
import com.educonnect.user.UserAccount;
import com.educonnect.wallet.domain.EntrySide;
import com.educonnect.wallet.domain.JournalKind;
import com.educonnect.wallet.domain.LedgerAccountKind;
import com.educonnect.wallet.domain.MoneyJournal;
import com.educonnect.wallet.domain.Release;
import com.educonnect.wallet.repository.ReleaseJpaRepository;
import com.educonnect.wallet.service.LedgerService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Kiểm thử toàn diện cho TC02 (điểm danh buổi học, xác nhận giải ngân, tự xác nhận quá hạn, hoàn thành hợp đồng)
 * và TC03 (hủy đơn chưa thanh toán, học viên yêu cầu hủy đơn đã thanh toán, quản trị viên hoàn tiền phần chưa học).
 */
@ExtendWith(MockitoExtension.class)
class ContractLifecycleAndSessionTest {

    @Mock ContractSessionJpaRepository sessionRepo;
    @Mock ReleaseJpaRepository releaseRepo;
    @Mock EnrollmentJpaRepository enrollmentRepo;
    @Mock PaymentJpaRepository paymentRepo;
    @Mock PaymentAttemptJpaRepository attemptRepo;
    @Mock RefundJpaRepository refundRepo;
    @Mock RefundStatusHistoryJpaRepository refundHistoryRepo;
    @Mock LedgerService ledger;
    @Mock StatusRecorder statusRecorder;
    @Mock PlatformTransactionManager txManager;
    @Mock EntityManager em;
    @Mock NotificationJpaRepository notificationRepo;
    @Mock AuditLogJpaRepository auditRepo;
    @Mock ObjectProvider<NotificationJpaRepository> notificationProvider;
    @Mock ObjectProvider<AuditLogJpaRepository> auditProvider;

    private final Instant fixedNow = Instant.parse("2026-11-29T12:00:00Z");
    private final Clock clock = Clock.fixed(fixedNow, ZoneOffset.UTC);
    private CheckoutProperties properties;
    private ContractSessionService sessionService;
    private ContractLifecycleService lifecycleService;

    @BeforeEach
    void setUp() {
        properties = new CheckoutProperties(
                new BigDecimal("0.10"),
                "FEE-10PCT-V1",
                Duration.ofMinutes(30),
                new BigDecimal("1.00"),
                Duration.ofHours(48)
        );
        lenient().when(notificationProvider.getIfAvailable()).thenReturn(notificationRepo);
        lenient().when(auditProvider.getIfAvailable()).thenReturn(auditRepo);

        lenient().doAnswer(inv -> {
            Order o = inv.getArgument(0);
            OrderStatus to = inv.getArgument(1);
            o.setStatus(to);
            if (to == OrderStatus.CANCELLED) {
                o.setCancelledAt(inv.getArgument(5));
                o.setCancellationReason(inv.getArgument(4));
            }
            return null;
        }).when(statusRecorder).order(any(), any(), any(), any(), any(), any());

        lenient().doAnswer(inv -> {
            Contract c = inv.getArgument(0);
            ContractStatus to = inv.getArgument(1);
            c.setStatus(to);
            return null;
        }).when(statusRecorder).contract(any(), any(), any(), any(), any());

        sessionService = new ContractSessionService(
                sessionRepo, releaseRepo, enrollmentRepo, ledger, statusRecorder,
                properties, txManager, em, clock, notificationProvider, auditProvider
        );
        lifecycleService = new ContractLifecycleService(
                sessionRepo, enrollmentRepo, paymentRepo, attemptRepo, refundRepo, refundHistoryRepo,
                properties, ledger, statusRecorder, em, clock, notificationProvider, auditProvider
        );
    }

    private AccountPrincipal principal(Long id, String role) {
        return new AccountPrincipal(new UserAccount(
                id, "u" + id + "@educonnect.test", "{bcrypt}x", "User " + id,
                "ACTIVE", true, 0L, Set.of(role)
        ));
    }

    private Contract buildContract(Long contractId, Long orderId, Long learnerId, Long tutorId,
                                   ContractStatus cStatus, OrderStatus oStatus, BigDecimal unitPrice, short count) {
        Order order = Order.create();
        ReflectionTestUtils.setField(order, "id", orderId);
        order.setPublicCode("ORD-" + orderId);
        order.setLearnerId(learnerId);
        order.setStatus(oStatus);
        BigDecimal total = unitPrice.multiply(BigDecimal.valueOf(count));
        order.setTotalAmount(total);

        OrderItem item = OrderItem.create();
        ReflectionTestUtils.setField(item, "id", 5000L + contractId);
        item.setOrderId(orderId);
        item.setTutorId(tutorId);
        item.setUnitPriceSnapshot(unitPrice);
        item.setSessionCountSnapshot(count);
        item.setSeatCount(1);
        item.setLineTotal(total);
        item.setFeeRateSnapshot(new BigDecimal("0.100000"));
        item.setFeePolicyVersion("FEE-10PCT-V1");
        ReflectionTestUtils.setField(item, "orderReference", order);

        Contract contract = Contract.create();
        ReflectionTestUtils.setField(contract, "id", contractId);
        contract.setPublicCode("CTR-" + contractId);
        contract.setLearnerId(learnerId);
        contract.setTutorId(tutorId);
        contract.setStatus(cStatus);
        ReflectionTestUtils.setField(contract, "orderItemReference", item);
        return contract;
    }

    private ContractSession buildSession(Long id, Long contractId, int num, BigDecimal amount, ContractSessionStatus status) {
        ContractSession s = ContractSession.create();
        ReflectionTestUtils.setField(s, "id", id);
        s.setContractId(contractId);
        s.setSessionNumber(num);
        s.setAmount(amount);
        s.setStatus(status);
        return s;
    }

    // ==================== TC02 TESTS ====================

    @Test
    void attendMarksNextHeldSessionAttendedAndMovesPaidOrderToInProgress() {
        Contract contract = buildContract(601L, 901L, 301L, 201L, ContractStatus.ACTIVE, OrderStatus.PAID, new BigDecimal("200000"), (short) 2);
        ContractSession s1 = buildSession(1L, 601L, 1, new BigDecimal("200000"), ContractSessionStatus.HELD);

        when(sessionRepo.findById(1L)).thenReturn(Optional.of(s1));
        when(em.find(Contract.class, 601L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(sessionRepo.findFirstByContractIdAndStatusOrderBySessionNumber(601L, ContractSessionStatus.HELD))
                .thenReturn(Optional.of(s1));

        sessionService.attend(principal(201L, "TUTOR"), 1L);

        assertEquals(ContractSessionStatus.ATTENDED, s1.getStatus());
        assertEquals(fixedNow, s1.getAttendedAt());
        assertEquals(OrderStatus.IN_PROGRESS, contract.getOrderItemReference().getOrderReference().getStatus());
        verify(notificationRepo).save(argThat(n -> "SESSION_ATTENDED".equals(n.getNotificationType()) && n.getRecipientUserId().equals(301L)));
    }

    @Test
    void attendRejectsOutOfOrderSession() {
        Contract contract = buildContract(601L, 901L, 301L, 201L, ContractStatus.ACTIVE, OrderStatus.PAID, new BigDecimal("200000"), (short) 2);
        ContractSession s1 = buildSession(1L, 601L, 1, new BigDecimal("200000"), ContractSessionStatus.HELD);
        ContractSession s2 = buildSession(2L, 601L, 2, new BigDecimal("200000"), ContractSessionStatus.HELD);

        when(sessionRepo.findById(2L)).thenReturn(Optional.of(s2));
        when(em.find(Contract.class, 601L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(sessionRepo.findFirstByContractIdAndStatusOrderBySessionNumber(601L, ContractSessionStatus.HELD))
                .thenReturn(Optional.of(s1));

        assertThrows(IllegalArgumentException.class, () -> sessionService.attend(principal(201L, "TUTOR"), 2L));
        assertEquals(ContractSessionStatus.HELD, s2.getStatus());
    }

    @Test
    void confirmLastSessionReleasesNetAndFeeAndCompletesContractAndOrder() {
        Contract contract = buildContract(602L, 902L, 301L, 201L, ContractStatus.ACTIVE, OrderStatus.IN_PROGRESS, new BigDecimal("250000"), (short) 1);
        ContractSession s1 = buildSession(10L, 602L, 1, new BigDecimal("250000"), ContractSessionStatus.ATTENDED);
        s1.setAttendedAt(fixedNow.minusSeconds(3600));
        Enrollment enrollment = Enrollment.create();
        enrollment.setStatus(EnrollmentStatus.CONFIRMED);

        when(sessionRepo.findById(10L)).thenReturn(Optional.of(s1));
        when(em.find(Contract.class, 602L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(ledger.escrowAccount(602L)).thenReturn(7001L);
        when(ledger.balance(7001L)).thenReturn(new BigDecimal("250000"));
        when(ledger.walletAccount(201L)).thenReturn(201L);
        when(ledger.systemAccount(LedgerAccountKind.PLATFORM_REVENUE)).thenReturn(1L);
        when(ledger.newJournal(anyString(), eq(JournalKind.RELEASE), anyString())).thenReturn(MoneyJournal.create());
        when(releaseRepo.save(any())).thenAnswer(inv -> {
            Release r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 88L);
            return r;
        });
        when(sessionRepo.countByContractIdAndStatusNot(602L, ContractSessionStatus.RELEASED)).thenReturn(0L);
        when(enrollmentRepo.findByContractId(602L)).thenReturn(Optional.of(enrollment));

        sessionService.confirm(principal(301L, "LEARNER"), 10L);

        assertEquals(ContractSessionStatus.RELEASED, s1.getStatus());
        assertEquals(88L, s1.getReleaseId());
        assertEquals(ContractStatus.COMPLETED, contract.getStatus());
        assertEquals(OrderStatus.COMPLETED, contract.getOrderItemReference().getOrderReference().getStatus());
        assertEquals(EnrollmentStatus.COMPLETED, enrollment.getStatus());

        ArgumentCaptor<Release> relCap = ArgumentCaptor.forClass(Release.class);
        verify(releaseRepo).save(relCap.capture());
        assertEquals(new BigDecimal("250000"), relCap.getValue().getGrossAmount());
        assertEquals(new BigDecimal("25000"), relCap.getValue().getFeeAmount());
        assertEquals(new BigDecimal("225000"), relCap.getValue().getTutorNetAmount());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerService.Line>> linesCap = ArgumentCaptor.forClass(List.class);
        verify(ledger).post(any(), linesCap.capture());
        List<LedgerService.Line> posted = linesCap.getValue();
        assertEquals(3, posted.size());
        assertTrue(posted.contains(new LedgerService.Line(7001L, EntrySide.DEBIT, new BigDecimal("250000"))));
        assertTrue(posted.contains(new LedgerService.Line(201L, EntrySide.CREDIT, new BigDecimal("225000"))));
        assertTrue(posted.contains(new LedgerService.Line(1L, EntrySide.CREDIT, new BigDecimal("25000"))));
    }

    @Test
    void autoConfirmReleasesOverdueAttendedSessions() {
        Contract contract = buildContract(603L, 903L, 301L, 201L, ContractStatus.ACTIVE, OrderStatus.IN_PROGRESS, new BigDecimal("200000"), (short) 2);
        ContractSession due = buildSession(20L, 603L, 1, new BigDecimal("200000"), ContractSessionStatus.ATTENDED);
        due.setAttendedAt(fixedNow.minus(Duration.ofHours(50)));

        when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(sessionRepo.findByStatusAndAttendedAtBefore(eq(ContractSessionStatus.ATTENDED), any()))
                .thenReturn(List.of(due));
        when(sessionRepo.findById(20L)).thenReturn(Optional.of(due));
        when(em.find(Contract.class, 603L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(ledger.escrowAccount(603L)).thenReturn(7003L);
        when(ledger.balance(7003L)).thenReturn(new BigDecimal("400000"));
        when(ledger.walletAccount(201L)).thenReturn(201L);
        when(ledger.systemAccount(LedgerAccountKind.PLATFORM_REVENUE)).thenReturn(1L);
        when(ledger.newJournal(anyString(), eq(JournalKind.RELEASE), anyString())).thenReturn(MoneyJournal.create());
        when(releaseRepo.save(any())).thenAnswer(inv -> {
            Release r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 99L);
            return r;
        });
        when(sessionRepo.countByContractIdAndStatusNot(603L, ContractSessionStatus.RELEASED)).thenReturn(1L);

        sessionService.autoConfirm();

        assertEquals(ContractSessionStatus.RELEASED, due.getStatus());
        assertEquals(ContractStatus.ACTIVE, contract.getStatus()); // còn 1 buổi HELD chưa học nên chưa đóng hợp đồng
    }

    // ==================== TC03 TESTS ====================

    @Test
    void learnerCancelUnpaidContractReleasesSeatAndCancelsPendingPayment() {
        Contract contract = buildContract(604L, 904L, 301L, 201L, ContractStatus.AWAITING_PAYMENT, OrderStatus.AWAITING_PAYMENT, new BigDecimal("180000"), (short) 5);
        Enrollment seat = Enrollment.create();
        seat.setStatus(EnrollmentStatus.RESERVED);
        Payment payment = Payment.create();
        ReflectionTestUtils.setField(payment, "id", 1004L);
        payment.setStatus(PaymentStatus.PENDING);
        PaymentAttempt attempt = PaymentAttempt.create();
        attempt.setStatus(PaymentAttemptStatus.PENDING);

        when(em.find(Contract.class, 604L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(enrollmentRepo.findByContractId(604L)).thenReturn(Optional.of(seat));
        when(paymentRepo.findByOrderId(904L)).thenReturn(Optional.of(payment));
        when(attemptRepo.findByPaymentIdAndStatus(1004L, PaymentAttemptStatus.PENDING)).thenReturn(List.of(attempt));

        lifecycleService.cancel(principal(301L, "LEARNER"), 604L, "Đổi lịch cá nhân nên chưa thể theo học");

        assertEquals(ContractStatus.CANCELLED, contract.getStatus());
        assertEquals(OrderStatus.CANCELLED, contract.getOrderItemReference().getOrderReference().getStatus());
        assertEquals(EnrollmentStatus.CANCELLED, seat.getStatus());
        assertEquals(PaymentStatus.CANCELLED, payment.getStatus());
        assertEquals(PaymentAttemptStatus.CANCELLED, attempt.getStatus());
    }

    @Test
    void learnerRequestCancellationAndAdminRefundSettlesRemainingSessionsWithoutTouchingReleasedOnes() {
        Contract contract = buildContract(605L, 905L, 301L, 201L, ContractStatus.ACTIVE, OrderStatus.IN_PROGRESS, new BigDecimal("200000"), (short) 3);
        ContractSession s1Released = buildSession(31L, 605L, 1, new BigDecimal("200000"), ContractSessionStatus.RELEASED);
        ContractSession s2Attended = buildSession(32L, 605L, 2, new BigDecimal("200000"), ContractSessionStatus.ATTENDED);
        ContractSession s3Held = buildSession(33L, 605L, 3, new BigDecimal("200000"), ContractSessionStatus.HELD);

        Payment payment = Payment.create();
        ReflectionTestUtils.setField(payment, "id", 1005L);
        payment.setAmount(new BigDecimal("600000"));
        payment.setStatus(PaymentStatus.FUNDED);

        when(em.find(Contract.class, 605L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(contract);
        when(paymentRepo.findByOrderId(905L)).thenReturn(Optional.of(payment));
        when(sessionRepo.findByContractIdAndStatusIn(605L, List.of(ContractSessionStatus.HELD, ContractSessionStatus.ATTENDED)))
                .thenReturn(List.of(s2Attended, s3Held));
        when(refundRepo.findByContractIdAndStatus(605L, RefundStatus.REQUESTED)).thenReturn(Optional.empty());
        when(refundRepo.findByContractIdAndStatus(605L, RefundStatus.PROCESSING)).thenReturn(Optional.empty());
        when(refundRepo.save(any())).thenAnswer(inv -> {
            Refund r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 501L);
            return r;
        });

        // Bước 1: Học viên gửi yêu cầu hủy & hoàn tiền 2 buổi còn lại (400.000đ)
        lifecycleService.requestCancellation(principal(301L, "LEARNER"), 605L, "Gia đình chuyển công tác đột xuất sang tỉnh khác");

        assertEquals(ContractStatus.CANCELLATION_PENDING, contract.getStatus());
        assertEquals(OrderStatus.CANCELLATION_PENDING, contract.getOrderItemReference().getOrderReference().getStatus());
        assertEquals(PaymentStatus.REFUND_PENDING, payment.getStatus());

        ArgumentCaptor<Refund> reqCap = ArgumentCaptor.forClass(Refund.class);
        verify(refundRepo).save(reqCap.capture());
        Refund pendingRefund = reqCap.getValue();
        assertEquals(RefundStatus.REQUESTED, pendingRefund.getStatus());
        assertEquals(new BigDecimal("400000"), pendingRefund.getAmount());

        // Bước 2: Quản trị viên phê duyệt hoàn tiền từ trạng thái CANCELLATION_PENDING
        when(refundRepo.findByContractIdAndStatus(605L, RefundStatus.REQUESTED)).thenReturn(Optional.of(pendingRefund));
        when(refundRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        when(sessionRepo.findByContractIdOrderBySessionNumber(605L)).thenReturn(List.of(s1Released, s2Attended, s3Held));
        when(sessionRepo.findByContractIdAndStatusIn(605L, List.of(ContractSessionStatus.RELEASED)))
                .thenReturn(List.of(s1Released));
        when(ledger.escrowAccount(605L)).thenReturn(7005L);
        when(ledger.balance(7005L)).thenReturn(new BigDecimal("400000"));
        when(ledger.walletAccount(301L)).thenReturn(301L);
        when(ledger.newJournal(anyString(), eq(JournalKind.REFUND), anyString())).thenReturn(MoneyJournal.create());

        lifecycleService.refund(principal(100L, "ADMIN"), 605L, "Xác nhận yêu cầu hủy, hoàn tiền 2 buổi chưa học");

        assertEquals(RefundStatus.SUCCEEDED, pendingRefund.getStatus());
        assertEquals(ContractSessionStatus.RELEASED, s1Released.getStatus()); // buổi đã dạy giữ nguyên
        assertEquals(ContractSessionStatus.REFUNDED, s2Attended.getStatus());
        assertEquals(ContractSessionStatus.REFUNDED, s3Held.getStatus());
        assertEquals(PaymentStatus.PARTIALLY_REFUNDED, payment.getStatus());
        assertEquals(ContractStatus.CANCELLED, contract.getStatus());
        assertEquals(OrderStatus.CANCELLED, contract.getOrderItemReference().getOrderReference().getStatus());
        // Không gọi lặp CANCELLATION_PENDING -> CANCELLATION_PENDING khi đơn đã ở CANCELLATION_PENDING
        verify(statusRecorder, never()).order(any(), eq(OrderStatus.CANCELLATION_PENDING), eq(100L), eq("ADMIN"), any(), any());
        verify(statusRecorder).order(any(), eq(OrderStatus.CANCELLED), eq(100L), eq("ADMIN"), any(), any());
    }

    @Test
    void refundRejectsNonAdminCaller() {
        assertThrows(ResponseStatusException.class,
                () -> lifecycleService.refund(principal(301L, "LEARNER"), 605L, "Cố gọi trái phép"));
    }
}
