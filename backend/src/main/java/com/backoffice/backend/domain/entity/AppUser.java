package com.backoffice.backend.domain.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    /** The tenant this user logs in to. Deliberately not @TenantId: users are looked up by email before the tenant is known. */
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "platform_admin", nullable = false)
    private boolean platformAdmin = false;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String name;

    @Column(name = "business_name")
    private String businessName;

    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UserRole role = UserRole.ADMIN;

    @Column(name = "zoom_personal_link", length = 500)
    private String zoomPersonalLink;

    @Column(name = "meeting_cadence_value", nullable = false)
    private int meetingCadenceValue = 1;

    @Enumerated(EnumType.STRING)
    @Column(name = "meeting_cadence_unit", nullable = false)
    private BillingIntervalUnit meetingCadenceUnit = BillingIntervalUnit.month;

    @Column(name = "notify_payment_reminders", nullable = false)
    private boolean notifyPaymentReminders = true;

    @Column(name = "notify_follow_up", nullable = false)
    private boolean notifyFollowUp = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
