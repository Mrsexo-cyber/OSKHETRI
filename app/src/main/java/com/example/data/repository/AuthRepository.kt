package com.example.data.repository

import com.example.core.comms.EmailOtpTransport
import com.example.core.comms.SmtpEmailService
import com.example.core.security.IdGenerator
import com.example.core.security.OtpDispatchResult
import com.example.core.security.OtpSecurityManager
import com.example.core.security.PasswordHasher
import com.example.core.security.TokenGenerator
import com.example.core.security.TotpAuthenticator
import com.example.core.security.Validators
import com.example.data.local.AuditEventEntity
import com.example.data.local.AuthDao
import com.example.data.local.BranchApprovalStatus
import com.example.data.local.OskhetriDatabase
import com.example.data.local.OskhetriPart5Dao
import com.example.data.local.OtpPurpose
import com.example.data.local.RbacShopDao
import com.example.data.local.RoleCode
import com.example.data.local.SessionEntity
import com.example.data.local.ShopEntity
import com.example.data.local.ShopMembershipEntity
import com.example.data.local.ShopMembershipView
import com.example.data.local.SubscriptionPlan
import com.example.data.local.SubscriptionRecordEntity
import com.example.data.local.SubscriptionStatus
import com.example.data.local.TenantOperationsDao
import com.example.data.local.UserEntity
import java.net.URLEncoder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull

sealed interface AuthResult {
  data class Authenticated(
    val user: UserEntity,
    val session: SessionEntity,
    val rawSessionToken: String,
    val verificationNotice: String? = null,
    val otpDelivered: Boolean = false,
  ) : AuthResult

  data class TwoFactorRequired(
    val email: String,
  ) : AuthResult

  data class Error(val message: String) : AuthResult
}

data class TwoFactorSetupChallenge(
  val secret: String,
  val recoveryCodes: List<String>,
  val otpAuthUri: String,
)

class AuthRepository(
  private val authDao: AuthDao,
  private val rbacDao: RbacShopDao,
  private val tenantDao: TenantOperationsDao,
  private val part5Dao: OskhetriPart5Dao,
  private val emailOtpTransport: EmailOtpTransport = SmtpEmailService(),
  private val clock: () -> Long = { System.currentTimeMillis() },
) {
  private val otpManager = OtpSecurityManager(
    part5Dao = part5Dao,
    transport = emailOtpTransport,
    clock = clock,
  )

  fun isSmtpConfigured(): Boolean = otpManager.isSmtpConfigured()

  fun describeEmailTransport(): String = otpManager.describeTransport()

  suspend fun ensureSeeded() {
    OskhetriDatabase.seedRbacMetadata(rbacDao)
  }

  suspend fun restoreSession(rawToken: String?): Pair<UserEntity, SessionEntity>? {
    if (rawToken.isNullOrBlank()) return null
    ensureSeeded()
    val tokenHash = TokenGenerator.sha256(rawToken)
    val session = authDao.findSessionByTokenHash(tokenHash) ?: return null
    val now = clock()
    if (session.isRevoked || session.expiresAt < now) return null
    val user = authDao.findUserById(session.userId) ?: return null
    val refreshed = session.copy(lastActiveAt = now)
    authDao.updateSession(refreshed)
    return user to refreshed
  }

  suspend fun signup(
    fullName: String,
    email: String,
    phone: String,
    password: String,
    shopName: String,
    city: String,
    state: String,
    deviceLabel: String = "Android Handheld",
  ): AuthResult {
    ensureSeeded()
    val cleanName = fullName.trim()
    val cleanEmail = email.trim().lowercase()
    val cleanPhone = phone.filter { it.isDigit() }.takeLast(10)
    val cleanShopName = shopName.trim()

    if (cleanName.length < 2) return AuthResult.Error("Enter your full name.")
    Validators.validateEmail(cleanEmail)?.let { return AuthResult.Error(it) }
    Validators.validateIndianPhone(cleanPhone)?.let { return AuthResult.Error(it) }
    Validators.validatePassword(password)?.let { return AuthResult.Error(it) }
    if (cleanShopName.length < 2) return AuthResult.Error("Enter your Kirana store name.")

    if (authDao.findUserByEmail(cleanEmail) != null) {
      return AuthResult.Error("Unable to create account with this email. Sign in or reset your password.")
    }

    val now = clock()
    val userId = IdGenerator.newUuid()
    val shopId = IdGenerator.newUuid()
    val hashed = PasswordHasher.hashPassword(password)

    val user = UserEntity(
      id = userId,
      fullName = cleanName,
      email = cleanEmail,
      phone = cleanPhone,
      passwordHash = hashed.hashHex,
      passwordSalt = hashed.saltHex,
      emailVerified = false,
      emailVerificationToken = null,
      createdAt = now,
      updatedAt = now,
    )
    authDao.insertUser(user)

    val shop = ShopEntity(
      id = shopId,
      ownerUserId = userId,
      shopCode = IdGenerator.newShopCode(cleanShopName),
      name = cleanShopName,
      city = city.trim().ifEmpty { "Bengaluru" },
      state = state.trim().ifEmpty { "Karnataka" },
      branchStatus = BranchApprovalStatus.APPROVED.name,
      isPrimaryBranch = true,
      createdAt = now,
      updatedAt = now,
    )
    rbacDao.insertShop(shop)

    val ownerRole = rbacDao.findRoleByCode(RoleCode.OWNER.name)
      ?: return AuthResult.Error("RBAC roles missing; please retry.")

    rbacDao.insertMembership(
      ShopMembershipEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        userId = userId,
        roleId = ownerRole.id,
        isActive = true,
        createdAt = now,
      ),
    )

    rbacDao.insertSubscription(
      SubscriptionRecordEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        plan = SubscriptionPlan.TRIAL_30D.name,
        status = SubscriptionStatus.TRIALING.name,
        billingCycle = "ANNUAL",
        amountPaise = 0L,
        trialStartedAt = now,
        trialEndsAt = now + 30L * 24 * 60 * 60 * 1000,
        lastReminderDay = 0,
        autoRenew = false,
        currentPeriodEnd = now + 30L * 24 * 60 * 60 * 1000,
        updatedAt = now,
      ),
    )

    val rawToken = TokenGenerator.newSessionToken()
    val session = SessionEntity(
      id = IdGenerator.newUuid(),
      userId = userId,
      activeShopId = shopId,
      tokenHash = TokenGenerator.sha256(rawToken),
      deviceLabel = deviceLabel,
      ipOrNode = "local-device",
      expiresAt = now + 30L * 24 * 60 * 60 * 1000,
      createdAt = now,
      lastActiveAt = now,
    )
    authDao.insertSession(session)

    val otpDispatch = otpManager.issueAndDispatchOtp(
      email = cleanEmail,
      userId = userId,
      recipientName = cleanName,
      purpose = OtpPurpose.REGISTRATION,
      deviceOrIp = deviceLabel,
      accountExists = true,
    ).getOrNull()

    recordAudit(
      shopId = shopId,
      actorUserId = userId,
      action = "USER_SIGNUP",
      entityType = "user",
      entityId = userId,
      summary = "Created owner account and shop $cleanShopName (email verification OTP: ${if (otpDispatch?.delivered == true) "dispatched" else "unconfigured/pending"})",
    )

    return AuthResult.Authenticated(
      user = user,
      session = session,
      rawSessionToken = rawToken,
      verificationNotice = otpDispatch?.publicMessage
        ?: "Verify your email using the 6-digit OTP sent via configured SMTP email service.",
      otpDelivered = otpDispatch?.delivered == true,
    )
  }

  suspend fun resolveFirstActiveShopId(userId: String): String? {
    return rbacDao.observeMembershipsForUser(userId).firstOrNull()?.firstOrNull()?.shopId
  }

  suspend fun login(
    email: String,
    password: String,
    twoFactorCode: String? = null,
    deviceLabel: String = "Android Handheld",
  ): AuthResult = loginWithResolvedShop(email, password, twoFactorCode, deviceLabel)

  suspend fun loginWithResolvedShop(
    email: String,
    password: String,
    twoFactorCode: String? = null,
    deviceLabel: String = "Android Handheld",
  ): AuthResult {
    ensureSeeded()
    val cleanEmail = email.trim().lowercase()
    val user = authDao.findUserByEmail(cleanEmail)
      ?: return AuthResult.Error("Invalid email or password.")

    val valid = PasswordHasher.verifyPassword(password, user.passwordHash, user.passwordSalt)
    if (!valid) {
      recordAudit(null, user.id, "LOGIN_FAILED", "user", user.id, "Invalid password attempt on $deviceLabel")
      return AuthResult.Error("Invalid email or password.")
    }

    if (user.twoFactorEnabled) {
      val secret = user.totpSecret.orEmpty()
      val code = twoFactorCode?.trim().orEmpty()
      if (code.isEmpty()) {
        return AuthResult.TwoFactorRequired(email = user.email)
      }
      val recoveryCodes = user.recoveryCodesCsv.orEmpty().split(",").filter { it.isNotBlank() }
      val matchesTotp = secret.isNotEmpty() && TotpAuthenticator.verifyCode(secret, code, timeMillis = clock())
      val matchesRecovery = code in recoveryCodes
      if (!matchesTotp && !matchesRecovery) {
        recordAudit(null, user.id, "2FA_FAILED", "user", user.id, "Invalid 2FA verification code")
        return AuthResult.Error("Invalid 2FA authenticator or recovery code.")
      }
      if (matchesRecovery) {
        val remaining = recoveryCodes.filterNot { it == code }.joinToString(",")
        authDao.updateUser(user.copy(recoveryCodesCsv = remaining, updatedAt = clock()))
      }
    }

    val firstShopId = resolveFirstActiveShopId(user.id)
    val now = clock()
    val rawToken = TokenGenerator.newSessionToken()
    val session = SessionEntity(
      id = IdGenerator.newUuid(),
      userId = user.id,
      activeShopId = firstShopId,
      tokenHash = TokenGenerator.sha256(rawToken),
      deviceLabel = deviceLabel,
      ipOrNode = "local-device",
      expiresAt = now + 30L * 24 * 60 * 60 * 1000,
      createdAt = now,
      lastActiveAt = now,
    )
    authDao.insertSession(session)
    recordAudit(firstShopId, user.id, "LOGIN_SUCCESS", "session", session.id, "Signed in on $deviceLabel")
    return AuthResult.Authenticated(user = user, session = session, rawSessionToken = rawToken)
  }

  suspend fun logout(session: SessionEntity) {
    val now = clock()
    authDao.revokeSession(session.id, now)
    recordAudit(session.activeShopId, session.userId, "LOGOUT", "session", session.id, "User signed out")
  }

  /**
   * Issues a 6-digit password reset OTP via SMTP without exposing account existence or OTP value.
   */
  suspend fun requestPasswordReset(
    email: String,
    deviceLabel: String = "Android Handheld",
  ): Result<OtpDispatchResult> {
    val cleanEmail = email.trim().lowercase()
    Validators.validateEmail(cleanEmail)?.let {
      return Result.failure(IllegalArgumentException(it))
    }
    val user = authDao.findUserByEmail(cleanEmail)
    val dispatch = otpManager.issueAndDispatchOtp(
      email = cleanEmail,
      userId = user?.id,
      recipientName = user?.fullName ?: "OSKHETRI Partner",
      purpose = OtpPurpose.PASSWORD_RESET,
      deviceOrIp = deviceLabel,
      accountExists = user != null,
    )
    if (user != null) {
      dispatch.onSuccess { res ->
        recordAudit(
          shopId = null,
          actorUserId = user.id,
          action = "PASSWORD_RESET_OTP_REQUESTED",
          entityType = "user",
          entityId = user.id,
          summary = "Password reset OTP request (${if (res.delivered) "sent via SMTP" else "not delivered"})",
        )
      }
    }
    return dispatch
  }

  /**
   * Verifies single-use hashed PASSWORD_RESET OTP, updates password, and revokes ALL sessions.
   */
  suspend fun resetPassword(
    email: String,
    otpCode: String,
    newPassword: String,
  ): Result<Unit> {
    val cleanEmail = email.trim().lowercase()
    Validators.validateEmail(cleanEmail)?.let {
      return Result.failure(IllegalArgumentException(it))
    }
    Validators.validatePassword(newPassword)?.let {
      return Result.failure(IllegalArgumentException(it))
    }
    val user = authDao.findUserByEmail(cleanEmail)
      ?: return Result.failure(IllegalArgumentException("Invalid or expired password reset OTP."))

    val verification = otpManager.verifyOtp(
      email = cleanEmail,
      enteredCode = otpCode,
      purpose = OtpPurpose.PASSWORD_RESET,
    )
    if (verification.isFailure) {
      recordAudit(null, user.id, "PASSWORD_RESET_OTP_FAILED", "user", user.id, "Failed password reset OTP attempt")
      return Result.failure(verification.exceptionOrNull() ?: IllegalArgumentException("Invalid reset OTP."))
    }

    val now = clock()
    val hashed = PasswordHasher.hashPassword(newPassword)
    authDao.updateUser(
      user.copy(
        passwordHash = hashed.hashHex,
        passwordSalt = hashed.saltHex,
        resetToken = null,
        resetTokenExpiresAt = null,
        updatedAt = now,
      ),
    )
    authDao.revokeAllUserSessions(user.id, now)
    part5Dao.invalidateActiveOtps(cleanEmail, OtpPurpose.PASSWORD_RESET.name)
    recordAudit(null, user.id, "PASSWORD_RESET_COMPLETED", "user", user.id, "Password reset completed and all sessions revoked")
    return Result.success(Unit)
  }

  suspend fun verifyEmail(userId: String, code: String): Result<UserEntity> {
    val user = authDao.findUserById(userId)
      ?: return Result.failure(IllegalStateException("User not found."))
    if (user.emailVerified) return Result.success(user)

    val latestEmailOtp = part5Dao.findLatestActiveOtp(user.email, OtpPurpose.EMAIL_VERIFICATION.name)
    val purposeToVerify = if (latestEmailOtp != null) {
      OtpPurpose.EMAIL_VERIFICATION
    } else {
      OtpPurpose.REGISTRATION
    }

    val verifiedToken = otpManager.verifyOtp(
      email = user.email,
      enteredCode = code,
      purpose = purposeToVerify,
    )
    if (verifiedToken.isFailure) {
      recordAudit(null, userId, "EMAIL_VERIFICATION_FAILED", "user", userId, "Incorrect or expired email OTP attempt")
      return Result.failure(verifiedToken.exceptionOrNull() ?: IllegalArgumentException("Invalid OTP."))
    }

    val updated = user.copy(
      emailVerified = true,
      emailVerificationToken = null,
      updatedAt = clock(),
    )
    authDao.updateUser(updated)
    part5Dao.invalidateActiveOtps(user.email, OtpPurpose.REGISTRATION.name)
    part5Dao.invalidateActiveOtps(user.email, OtpPurpose.EMAIL_VERIFICATION.name)
    recordAudit(null, userId, "EMAIL_VERIFIED", "user", userId, "Email address verified via single-use OTP")
    return Result.success(updated)
  }

  suspend fun resendEmailVerification(
    userId: String,
    deviceLabel: String = "Android Handheld",
  ): Result<OtpDispatchResult> {
    val user = authDao.findUserById(userId)
      ?: return Result.failure(IllegalStateException("User not found."))
    if (user.emailVerified) {
      return Result.success(
        OtpDispatchResult(
          purpose = OtpPurpose.EMAIL_VERIFICATION,
          delivered = false,
          smtpConfigured = otpManager.isSmtpConfigured(),
          transportSummary = otpManager.describeTransport(),
          publicMessage = "Email address is already verified.",
          cooldownSecondsRemaining = 0,
        ),
      )
    }
    // Invalidate any lingering REGISTRATION OTPs too when issuing a fresh EMAIL_VERIFICATION OTP
    part5Dao.invalidateActiveOtps(user.email, OtpPurpose.REGISTRATION.name)
    val dispatch = otpManager.issueAndDispatchOtp(
      email = user.email,
      userId = userId,
      recipientName = user.fullName,
      purpose = OtpPurpose.EMAIL_VERIFICATION,
      deviceOrIp = deviceLabel,
      accountExists = true,
    )
    dispatch.onSuccess { res ->
      recordAudit(
        shopId = null,
        actorUserId = userId,
        action = "EMAIL_VERIFICATION_OTP_SENT",
        entityType = "user",
        entityId = userId,
        summary = "Email verification OTP ${if (res.delivered) "sent via SMTP" else "delivery failed"}",
      )
    }
    return dispatch
  }

  suspend fun changePassword(
    userId: String,
    currentPassword: String,
    newPassword: String,
    currentSessionId: String,
    revokeOtherSessions: Boolean,
  ): Result<Unit> {
    val user = authDao.findUserById(userId)
      ?: return Result.failure(IllegalStateException("User not found."))
    if (!PasswordHasher.verifyPassword(currentPassword, user.passwordHash, user.passwordSalt)) {
      return Result.failure(IllegalArgumentException("Current password is incorrect."))
    }
    Validators.validatePassword(newPassword)?.let {
      return Result.failure(IllegalArgumentException(it))
    }
    val now = clock()
    val hashed = PasswordHasher.hashPassword(newPassword)
    authDao.updateUser(
      user.copy(
        passwordHash = hashed.hashHex,
        passwordSalt = hashed.saltHex,
        updatedAt = now,
      ),
    )
    if (revokeOtherSessions) {
      authDao.revokeOtherSessions(userId, currentSessionId, now)
    }
    recordAudit(null, userId, "PASSWORD_CHANGED", "user", userId, "Account password updated")
    return Result.success(Unit)
  }

  fun beginTwoFactorSetup(userEmail: String = "owner@oskhetri.in"): TwoFactorSetupChallenge {
    val secret = TotpAuthenticator.generateSecret()
    val recovery = TotpAuthenticator.generateRecoveryCodes()
    val encIssuer = URLEncoder.encode("OSKHETRI", "UTF-8")
    val encAcct = URLEncoder.encode(userEmail.trim().ifEmpty { "owner@oskhetri.in" }, "UTF-8")
    val uri = "otpauth://totp/$encIssuer:$encAcct?secret=$secret&issuer=$encIssuer&digits=6&period=30"
    return TwoFactorSetupChallenge(
      secret = secret,
      recoveryCodes = recovery,
      otpAuthUri = uri,
    )
  }

  suspend fun confirmTwoFactorEnable(
    userId: String,
    challenge: TwoFactorSetupChallenge,
    enteredCode: String,
  ): Result<UserEntity> {
    val user = authDao.findUserById(userId)
      ?: return Result.failure(IllegalStateException("User not found."))
    if (!TotpAuthenticator.verifyCode(challenge.secret, enteredCode, timeMillis = clock())) {
      return Result.failure(IllegalArgumentException("Invalid 6-digit TOTP verification code."))
    }
    val updated = user.copy(
      twoFactorEnabled = true,
      totpSecret = challenge.secret,
      recoveryCodesCsv = challenge.recoveryCodes.joinToString(","),
      updatedAt = clock(),
    )
    authDao.updateUser(updated)
    recordAudit(null, userId, "2FA_ENABLED", "user", userId, "TOTP two-factor authentication enabled")
    return Result.success(updated)
  }

  suspend fun disableTwoFactor(userId: String, password: String): Result<UserEntity> {
    val user = authDao.findUserById(userId)
      ?: return Result.failure(IllegalStateException("User not found."))
    if (!PasswordHasher.verifyPassword(password, user.passwordHash, user.passwordSalt)) {
      return Result.failure(IllegalArgumentException("Incorrect password."))
    }
    val updated = user.copy(
      twoFactorEnabled = false,
      totpSecret = null,
      recoveryCodesCsv = null,
      updatedAt = clock(),
    )
    authDao.updateUser(updated)
    recordAudit(null, userId, "2FA_DISABLED", "user", userId, "TOTP two-factor authentication disabled")
    return Result.success(updated)
  }

  suspend fun revokeSession(
    actorUserId: String,
    sessionId: String,
    currentSessionId: String,
  ): Result<Boolean> {
    val target = authDao.findSessionById(sessionId)
      ?: return Result.failure(IllegalArgumentException("Session not found."))
    if (target.userId != actorUserId) {
      return Result.failure(SecurityException("Cannot revoke another user's session."))
    }
    val now = clock()
    authDao.revokeSession(sessionId, now)
    recordAudit(target.activeShopId, actorUserId, "SESSION_REVOKED", "session", sessionId, "Revoked session ${target.deviceLabel}")
    return Result.success(sessionId == currentSessionId)
  }

  suspend fun revokeOtherSessions(actorUserId: String, keepSessionId: String): Result<Unit> {
    val now = clock()
    authDao.revokeOtherSessions(actorUserId, keepSessionId, now)
    recordAudit(null, actorUserId, "SESSIONS_REVOKED_OTHERS", "session", keepSessionId, "Revoked all other active sessions")
    return Result.success(Unit)
  }

  suspend fun switchActiveShop(sessionId: String, userId: String, shopId: String): Result<Unit> {
    val membership = rbacDao.findActiveMembership(shopId = shopId, userId = userId)
      ?: return Result.failure(SecurityException("Tenant access denied for store $shopId."))
    if (!membership.isActive) {
      return Result.failure(SecurityException("Store membership is inactive."))
    }
    authDao.updateActiveShop(sessionId, shopId, clock())
    recordAudit(shopId, userId, "SHOP_SWITCHED", "shop", shopId, "Switched active store workspace")
    return Result.success(Unit)
  }

  suspend fun createAdditionalShop(
    userId: String,
    sessionId: String,
    name: String,
    city: String,
    state: String,
    gstin: String,
    upiId: String,
    altUpiId: String = "",
    upiMerchantName: String = "",
    requiresApproval: Boolean = false,
  ): Result<ShopEntity> {
    ensureSeeded()
    val cleanName = name.trim()
    if (cleanName.length < 2) {
      return Result.failure(IllegalArgumentException("Store name must be at least 2 characters."))
    }
    val now = clock()
    val shopId = IdGenerator.newUuid()
    val branchStatus = if (requiresApproval) {
      BranchApprovalStatus.PENDING_APPROVAL.name
    } else {
      BranchApprovalStatus.APPROVED.name
    }
    val shop = ShopEntity(
      id = shopId,
      ownerUserId = userId,
      shopCode = IdGenerator.newShopCode(cleanName),
      name = cleanName,
      city = city.trim().ifEmpty { "Pune" },
      state = state.trim().ifEmpty { "Maharashtra" },
      gstin = gstin.trim().uppercase(),
      upiId = upiId.trim(),
      altUpiId = altUpiId.trim(),
      upiMerchantName = upiMerchantName.trim().ifEmpty { cleanName },
      branchStatus = branchStatus,
      isPrimaryBranch = false,
      createdAt = now,
      updatedAt = now,
    )
    rbacDao.insertShop(shop)
    val ownerRole = rbacDao.findRoleByCode(RoleCode.OWNER.name)
      ?: return Result.failure(IllegalStateException("Owner role missing."))
    rbacDao.insertMembership(
      ShopMembershipEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        userId = userId,
        roleId = ownerRole.id,
        isActive = true,
        createdAt = now,
      ),
    )
    rbacDao.insertSubscription(
      SubscriptionRecordEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        plan = SubscriptionPlan.TRIAL_30D.name,
        status = SubscriptionStatus.TRIALING.name,
        billingCycle = "ANNUAL",
        amountPaise = 0L,
        trialStartedAt = now,
        trialEndsAt = now + 30L * 24 * 60 * 60 * 1000,
        lastReminderDay = 0,
        autoRenew = false,
        currentPeriodEnd = now + 30L * 24 * 60 * 60 * 1000,
        updatedAt = now,
      ),
    )
    authDao.updateActiveShop(sessionId, shopId, now)
    recordAudit(shopId, userId, "SHOP_CREATED", "shop", shopId, "Created branch store $cleanName (${branchStatus})")
    return Result.success(shop)
  }

  fun observeUser(userId: String): Flow<UserEntity?> = authDao.observeUser(userId)

  fun observeSessions(userId: String): Flow<List<SessionEntity>> = authDao.observeUserSessions(userId)

  fun observeUserMemberships(userId: String): Flow<List<ShopMembershipView>> =
    rbacDao.observeMembershipsForUser(userId)

  private suspend fun recordAudit(
    shopId: String?,
    actorUserId: String?,
    action: String,
    entityType: String,
    entityId: String?,
    summary: String,
  ) {
    tenantDao.insertAuditEvent(
      AuditEventEntity(
        id = IdGenerator.newUuid(),
        shopId = shopId,
        actorUserId = actorUserId,
        action = action,
        entityType = entityType,
        entityId = entityId,
        summary = summary,
        createdAt = clock(),
      ),
    )
  }
}
