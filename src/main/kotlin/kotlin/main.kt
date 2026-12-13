// ============================================================
// === START OF Main.kt — BATCH 1 OF 3 (REPLACE BATCH 1)    ===
// ============================================================

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.zip.Deflater
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

// --- CLOUD, AGORA, PAYNOW, AI SCRIBE, BREVO, COMPLIANCE & NEON CONFIGURATION (READ FROM RENDER ENV VARS) ---
val PUBLIC_BASE_URL: String = (System.getenv("PUBLIC_BASE_URL") ?: "https://fellowship-backend-1-j56v.onrender.com").trimEnd('/')
val SUPPORT_EMAIL: String = System.getenv("SUPPORT_EMAIL")?.trim().orEmpty().ifBlank { "support@fellowship.co.zw" }
val AGORA_APP_ID: String = System.getenv("AGORA_APP_ID") ?: "4754cb0871bb457086d719ddb5aa163c"
val AGORA_APP_CERTIFICATE: String = System.getenv("AGORA_APP_CERTIFICATE") ?: "PASTE_YOUR_32_CHAR_PRIMARY_CERTIFICATE_HERE"
const val FALLBACK_TEMP_TOKEN = "007eJxTYNhbH2AuFPL0vZagsl61elP8hZfLGVuFTKp/a22X+2jycK8Cg4m5qUlykoGFuWFSkompuYGFWYq5oWVKSpJpYqKhmXHyIVHW7IZARgah/mQWRgYIBPF5GYJdnUP8g+IdfQI8HBUYGAC95x74"

val PAYNOW_INTEGRATION_ID: String = System.getenv("PAYNOW_INTEGRATION_ID")?.trim().orEmpty()
val PAYNOW_INTEGRATION_KEY: String = System.getenv("PAYNOW_INTEGRATION_KEY")?.trim().orEmpty()
val PAYNOW_TEST_EMAIL: String = System.getenv("PAYNOW_TEST_EMAIL")?.trim().orEmpty()

val DB_JDBC_URL: String = System.getenv("DB_JDBC_URL")?.trim().orEmpty()
val DB_USER: String = System.getenv("DB_USER")?.trim().orEmpty()
val DB_PASSWORD: String = System.getenv("DB_PASSWORD")?.trim().orEmpty()

// Mother Command House admin lock (set ADMIN_USERNAME & ADMIN_PASSWORD in Render Environment Group)
val ADMIN_USERNAME: String = System.getenv("ADMIN_USERNAME")?.trim().orEmpty().ifBlank { "mother" }
val ADMIN_PASSWORD: String = System.getenv("ADMIN_PASSWORD")?.trim().orEmpty()

// AI Meeting Scribe (3-tier active Flash failover chain: 3.6-flash -> 3.8-flash -> 3.5-flash-lite)
val GEMINI_API_KEY: String = System.getenv("GEMINI_API_KEY")?.trim().orEmpty()
val GEMINI_MODEL: String = System.getenv("GEMINI_MODEL")?.trim().orEmpty().ifBlank { "gemini-3.6-flash" }
val GEMINI_FALLBACK_MODEL: String = System.getenv("GEMINI_FALLBACK_MODEL")?.trim().orEmpty().ifBlank { "gemini-3.8-flash" }
val GEMINI_LITE_FALLBACK_MODEL: String = System.getenv("GEMINI_LITE_FALLBACK_MODEL")?.trim().orEmpty().ifBlank { "gemini-3.5-flash-lite" }

// Brevo Transactional Email API (Signup Verification & Password Recovery OTPs via HTTPS — bypasses Render SMTP blocks)
val BREVO_API_KEY: String = System.getenv("BREVO_API_KEY")?.trim().orEmpty()
val BREVO_SENDER_NAME: String = System.getenv("BREVO_SENDER_NAME")?.trim().orEmpty().ifBlank { "Fellowship Support" }

// Production cutover switches (set STARTING_LIQUIDITY_USD=0.0 and STARTING_POOL_MB=0.0 on Render when going live)
val STARTING_LIQUIDITY_USD: Double = System.getenv("STARTING_LIQUIDITY_USD")?.toDoubleOrNull() ?: 10_000_000_000.00
val STARTING_POOL_MB: Double = System.getenv("STARTING_POOL_MB")?.toDoubleOrNull() ?: 1024.0
val EXECUTIVE_STARTING_LIQUIDITY_USD: Double = System.getenv("EXECUTIVE_STARTING_LIQUIDITY_USD")?.toDoubleOrNull() ?: 1_000_000_000_000.00
val DEFAULT_TARIFF_PER_GB_USD: Double = System.getenv("DEFAULT_TARIFF_PER_GB_USD")?.toDoubleOrNull() ?: 1_000_000.00

val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private val STRICT_EMAIL_REGEX = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,24}$")

fun isValidEmailAddress(email: String): Boolean {
    val clean = email.trim()
    if (clean.length !in 5..254) return false
    if (clean.contains("..") || clean.startsWith(".") || clean.endsWith(".")) return false
    val atIdx = clean.indexOf('@')
    if (atIdx <= 0 || atIdx != clean.lastIndexOf('@')) return false
    val domain = clean.substring(atIdx + 1)
    if (domain.startsWith("-") || domain.endsWith("-") || domain.startsWith(".")) return false
    return STRICT_EMAIL_REGEX.matches(clean)
}

fun isAutoTokenMintingEnabled(): Boolean {
    return AGORA_APP_CERTIFICATE.length == 32 &&
            AGORA_APP_CERTIFICATE.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
}

fun isPaynowConfigured(): Boolean {
    return PAYNOW_INTEGRATION_ID.isNotBlank() && PAYNOW_INTEGRATION_KEY.isNotBlank()
}

fun isAiScribeConfigured(): Boolean = GEMINI_API_KEY.isNotBlank()

fun isBrevoConfigured(): Boolean = BREVO_API_KEY.isNotBlank()

fun nowCat(pattern: String): String {
    return SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Africa/Harare")
    }.format(Date())
}

fun sanitizePipeField(raw: String, maxLen: Int): String {
    return raw.replace("\r", " ")
        .replace("\n", " ")
        .replace("|", "/")
        .trim()
        .take(maxLen)
}

fun normalizeRoomMode(raw: String): String {
    return if (raw.trim().equals("BROADCAST", ignoreCase = true)) "BROADCAST" else "INTERACTIVE"
}

fun normalizeBillingMode(raw: String): String {
    return if (raw.trim().equals("SPONSORED", ignoreCase = true)) "SPONSORED" else "STANDARD"
}

// Prevents duplicate Host entries (e.g. "FELLOWSHIP HQ (Host)" + "FELLOWSHIP HQ") in archived dossiers
fun mergeDeduplicatedAttendees(existing: List<String>, extras: List<String>): List<String> {
    val result = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    for (raw in existing + extras) {
        val clean = sanitizePipeField(raw, 40)
        val key = clean.removeSuffix(" (Host)").trim().lowercase(Locale.US)
        if (clean.isNotBlank() && key.isNotBlank() && seen.add(key)) {
            result.add(clean)
        }
    }
    return result
}

// --- BREVO HTTPS TRANSACTIONAL EMAIL GATEWAY (SIGNUP VERIFICATION & PASSWORD RECOVERY OTPS) ---
object BrevoEmailGateway {
    private const val ENDPOINT = "https://api.brevo.com/v3/smtp/email"

    private suspend fun dispatchEmail(
        toEmail: String,
        toName: String,
        subject: String,
        htmlBody: String,
        textBody: String,
        logTag: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (BREVO_API_KEY.isBlank()) {
            return@withContext false to "BREVO_API_KEY not configured on server."
        }

        val payloadBytes = buildJsonObject {
            putJsonObject("sender") {
                put("name", BREVO_SENDER_NAME)
                put("email", SUPPORT_EMAIL)
            }
            putJsonArray("to") {
                addJsonObject {
                    put("email", toEmail)
                    put("name", toName)
                }
            }
            put("subject", subject)
            put("htmlContent", htmlBody)
            put("textContent", textBody)
        }.toString().toByteArray(Charsets.UTF_8)

        try {
            val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 25_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("api-key", BREVO_API_KEY)
            }
            conn.outputStream.use { it.write(payloadBytes) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()

            if (code in 200..299) {
                println("BREVO $logTag SENT: to=$toEmail http=$code")
                true to "OTP dispatched."
            } else {
                System.err.println("BREVO $logTag FAILED: http=$code body=${resp.take(300)}")
                false to "Email gateway rejected request (HTTP $code)."
            }
        } catch (e: Exception) {
            System.err.println("BREVO $logTag ERROR: ${e.message}")
            false to "Email gateway connection error."
        }
    }

    suspend fun sendRegistrationVerificationOtp(
        toEmail: String,
        companyName: String,
        otpCode: String
    ): Pair<Boolean, String> {
        val htmlBody = """
            <div style="background:#04060A;color:#FFFFFF;font-family:Arial,sans-serif;padding:28px;border-radius:16px;max-width:480px;margin:0 auto;border:1px solid #00E676;">
              <h2 style="color:#00F0FF;letter-spacing:3px;margin:0 0 8px 0;">FELLOWSHIP VERIFICATION</h2>
              <p style="color:#8B9EB7;font-size:12px;margin:0 0 20px 0;">NEW ORGANIZATION REGISTRATION FOR <b>$companyName</b></p>
              <p style="color:#C5D1E0;font-size:14px;line-height:1.5;">Enter this 6-digit verification code in the Fellowship app to confirm your real email address and activate your organization account. It expires in <b>15 minutes</b>.</p>
              <div style="background:#0A0F1A;border:2px solid #00E676;border-radius:12px;padding:18px;text-align:center;margin:20px 0;">
                <span style="font-size:32px;font-weight:900;letter-spacing:10px;color:#00E676;">$otpCode</span>
              </div>
              <p style="color:#8B9EB7;font-size:11px;margin:0;">Verifying your email ensures you can always recover your account and receive important notices. If you did not request this, ignore this email.</p>
            </div>
        """.trimIndent()

        return dispatchEmail(
            toEmail = toEmail,
            toName = companyName,
            subject = "Verify Fellowship Account: $otpCode",
            htmlBody = htmlBody,
            textBody = "Fellowship verification code for $companyName: $otpCode (valid for 15 minutes).",
            logTag = "SIGNUP OTP"
        )
    }

    suspend fun sendPasswordResetOtp(
        toEmail: String,
        companyName: String,
        otpCode: String
    ): Pair<Boolean, String> {
        val htmlBody = """
            <div style="background:#04060A;color:#FFFFFF;font-family:Arial,sans-serif;padding:28px;border-radius:16px;max-width:480px;margin:0 auto;border:1px solid #00F0FF;">
              <h2 style="color:#00F0FF;letter-spacing:3px;margin:0 0 8px 0;">FELLOWSHIP VAULT</h2>
              <p style="color:#8B9EB7;font-size:12px;margin:0 0 20px 0;">PASSWORD RECOVERY REQUEST FOR <b>$companyName</b></p>
              <p style="color:#C5D1E0;font-size:14px;line-height:1.5;">Use this 6-digit one-time code in the Fellowship app to reset your organization passphrase. It expires in <b>15 minutes</b>.</p>
              <div style="background:#0A0F1A;border:2px solid #00E676;border-radius:12px;padding:18px;text-align:center;margin:20px 0;">
                <span style="font-size:32px;font-weight:900;letter-spacing:10px;color:#00E676;">$otpCode</span>
              </div>
              <p style="color:#8B9EB7;font-size:11px;margin:0;">If you did not request this reset, you can safely ignore this email.</p>
            </div>
        """.trimIndent()

        return dispatchEmail(
            toEmail = toEmail,
            toName = companyName,
            subject = "Fellowship Reset Code: $otpCode",
            htmlBody = htmlBody,
            textBody = "Fellowship Vault password reset code for $companyName: $otpCode (valid for 15 minutes).",
            logTag = "RESET OTP"
        )
    }
}

// --- PHASE 1 PUSH 2: SALTED PASSWORD HASHER (PBKDF2-HMAC-SHA256, 120K ITERATIONS) ---
object PasswordHasher {
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PREFIX = "pbkdf2_sha256"
    private const val ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val KEY_LENGTH_BITS = 256
    private val secureRandom = SecureRandom()

    fun isHashed(stored: String): Boolean = stored.startsWith("$PREFIX$")

    fun hash(rawPassword: String): String {
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val spec = PBEKeySpec(rawPassword.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        val derived = SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        spec.clearPassword()
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val hashB64 = Base64.getEncoder().encodeToString(derived)
        return "$PREFIX$$ITERATIONS$$saltB64$$hashB64"
    }

    fun verify(rawPassword: String, stored: String): Boolean {
        if (!isHashed(stored)) {
            // Backward-compatible constant-time check for pre-migration accounts
            return MessageDigest.isEqual(
                rawPassword.toByteArray(Charsets.UTF_8),
                stored.toByteArray(Charsets.UTF_8)
            )
        }
        val parts = stored.split("$")
        if (parts.size != 4) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val salt = runCatching { Base64.getDecoder().decode(parts[2]) }.getOrNull() ?: return false
        val expected = runCatching { Base64.getDecoder().decode(parts[3]) }.getOrNull() ?: return false

        val spec = PBEKeySpec(rawPassword.toCharArray(), salt, iterations, expected.size * 8)
        val actual = SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        spec.clearPassword()
        return MessageDigest.isEqual(actual, expected)
    }
}

// --- PHASE 1 PUSH 2: SLIDING-WINDOW RATE LIMITER (BRUTE-FORCE & CODE-GUESS PROTECTION) ---
object SlidingWindowRateLimiter {
    private val buckets = ConcurrentHashMap<String, MutableList<Long>>()

    /**
     * Returns 0L if allowed, or retryAfterSeconds (> 0) if the caller exceeded the limit.
     */
    fun checkAndRecord(key: String, maxRequests: Int, windowMs: Long): Long {
        val now = System.currentTimeMillis()
        if (buckets.size > 5000) {
            buckets.entries.removeIf { (_, list) ->
                synchronized(list) {
                    list.removeIf { now - it > 3_600_000L }
                    list.isEmpty()
                }
            }
        }
        val timestamps = buckets.computeIfAbsent(key) { mutableListOf() }
        synchronized(timestamps) {
            val cutoff = now - windowMs
            timestamps.removeIf { it < cutoff }
            if (timestamps.size >= maxRequests) {
                val oldest = timestamps.firstOrNull() ?: now
                val waitMs = (oldest + windowMs - now).coerceAtLeast(1_000L)
                return ((waitMs + 999L) / 1000L)
            }
            timestamps.add(now)
            return 0L
        }
    }
}

fun ApplicationCall.clientIpAddress(): String {
    val forwarded = request.headers["X-Forwarded-For"]
        ?.split(",")
        ?.firstOrNull()
        ?.trim()
    if (!forwarded.isNullOrBlank()) return forwarded
    val realIp = request.headers["X-Real-IP"]?.trim()
    if (!realIp.isNullOrBlank()) return realIp
    return request.local.remoteHost
}

// --- NEON POSTGRESQL PERSISTENCE ENGINE (DUAL-MODE STANDARD/SPONSORED + ATOMIC SETTLEMENT + SCHEDULES + ARCHIVES) ---
object NeonDatabase {
    @Volatile
    private var dataSource: HikariDataSource? = null

    val isConnected: Boolean
        get() = dataSource != null

    fun init() {
        if (DB_JDBC_URL.isBlank() || DB_USER.isBlank()) {
            println("NEON DB: DB_JDBC_URL/DB_USER not set — running on local JSON fallback.")
            return
        }
        try {
            val config = HikariConfig().apply {
                driverClassName = "org.postgresql.Driver"
                jdbcUrl = DB_JDBC_URL
                username = DB_USER
                password = DB_PASSWORD
                maximumPoolSize = 5
                minimumIdle = 1
                connectionTimeout = 20_000
                idleTimeout = 300_000
                maxLifetime = 600_000
                keepaliveTime = 60_000
            }
            val ds = HikariDataSource(config)
            ds.connection.use { conn ->
                conn.createStatement().use { st ->
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS mainframe_config (
                            config_key TEXT PRIMARY KEY,
                            value_double DOUBLE PRECISION NOT NULL
                        )
                        """.trimIndent()
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS host_accounts (
                            email TEXT PRIMARY KEY,
                            company_name TEXT NOT NULL,
                            password TEXT NOT NULL,
                            liquidity_usd DOUBLE PRECISION NOT NULL,
                            data_pool_mb DOUBLE PRECISION NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                        )
                        """.trimIndent()
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS purchase_logs (
                            id BIGSERIAL PRIMARY KEY,
                            host_email TEXT NOT NULL,
                            timestamp_str TEXT NOT NULL,
                            gb_added DOUBLE PRECISION NOT NULL,
                            cost_deducted_usd DOUBLE PRECISION NOT NULL,
                            remaining_liquidity_usd DOUBLE PRECISION NOT NULL,
                            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                        )
                        """.trimIndent()
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS paynow_transactions (
                            reference TEXT PRIMARY KEY,
                            host_email TEXT NOT NULL,
                            amount_usd DOUBLE PRECISION NOT NULL,
                            method TEXT NOT NULL,
                            paynow_reference TEXT NOT NULL DEFAULT '',
                            poll_url TEXT NOT NULL DEFAULT '',
                            status TEXT NOT NULL DEFAULT 'PENDING',
                            credited BOOLEAN NOT NULL DEFAULT FALSE,
                            created_at TEXT NOT NULL DEFAULT ''
                        )
                        """.trimIndent()
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS scheduled_sessions (
                            id TEXT PRIMARY KEY,
                            host_email TEXT NOT NULL,
                            title TEXT NOT NULL,
                            scheduled_for TEXT NOT NULL,
                            scheduled_at_epoch_ms BIGINT NOT NULL DEFAULT 0,
                            room_code TEXT NOT NULL,
                            room_mode TEXT NOT NULL DEFAULT 'INTERACTIVE',
                            billing_mode TEXT NOT NULL DEFAULT 'STANDARD',
                            status TEXT NOT NULL DEFAULT 'UPCOMING',
                            created_at TEXT NOT NULL DEFAULT ''
                        )
                        """.trimIndent()
                    )
                    st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS session_archives (
                            id TEXT PRIMARY KEY,
                            host_email TEXT NOT NULL,
                            title TEXT NOT NULL,
                            room_code TEXT NOT NULL,
                            room_mode TEXT NOT NULL DEFAULT 'INTERACTIVE',
                            billing_mode TEXT NOT NULL DEFAULT 'STANDARD',
                            started_at TEXT NOT NULL,
                            ended_at TEXT NOT NULL,
                            duration_seconds BIGINT NOT NULL DEFAULT 0,
                            peak_guests INT NOT NULL DEFAULT 0,
                            consumed_mb DOUBLE PRECISION NOT NULL DEFAULT 0.0,
                            estimated_cost_usd DOUBLE PRECISION NOT NULL DEFAULT 0.0,
                            termination_reason TEXT NOT NULL DEFAULT '',
                            chat_transcript_json TEXT NOT NULL DEFAULT '[]',
                            attendees_json TEXT NOT NULL DEFAULT '[]',
                            executive_summary TEXT NOT NULL DEFAULT '',
                            dialogue_transcript TEXT NOT NULL DEFAULT '',
                            transcript_status TEXT NOT NULL DEFAULT 'NONE',
                            created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                        )
                        """.trimIndent()
                    )

                    // Safe schema migrations for existing Neon tables (preserves all existing rows)
                    st.execute("ALTER TABLE scheduled_sessions ADD COLUMN IF NOT EXISTS scheduled_at_epoch_ms BIGINT NOT NULL DEFAULT 0")
                    st.execute("ALTER TABLE scheduled_sessions ADD COLUMN IF NOT EXISTS billing_mode TEXT NOT NULL DEFAULT 'SPONSORED'")
                    st.execute("ALTER TABLE session_archives ADD COLUMN IF NOT EXISTS billing_mode TEXT NOT NULL DEFAULT 'SPONSORED'")
                    st.execute("ALTER TABLE session_archives ADD COLUMN IF NOT EXISTS attendees_json TEXT NOT NULL DEFAULT '[]'")
                    st.execute("ALTER TABLE session_archives ADD COLUMN IF NOT EXISTS executive_summary TEXT NOT NULL DEFAULT ''")
                    st.execute("ALTER TABLE session_archives ADD COLUMN IF NOT EXISTS dialogue_transcript TEXT NOT NULL DEFAULT ''")
                    st.execute("ALTER TABLE session_archives ADD COLUMN IF NOT EXISTS transcript_status TEXT NOT NULL DEFAULT 'NONE'")
                }
            }
            dataSource = ds
            println("NEON DB: Connected and schema verified (dual-mode Standard/Sponsored, verified signups, security, moderation, schedules, archives & AI notes ready).")
        } catch (e: Exception) {
            System.err.println("NEON DB INIT FAILED — falling back to local JSON: ${e.message}")
            e.printStackTrace()
            dataSource = null
        }
    }

    fun loadAllIntoMemory() {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                // 1. Load global tariff
                conn.prepareStatement(
                    "SELECT value_double FROM mainframe_config WHERE config_key = 'global_tariff_per_gb_usd'"
                ).use { ps ->
                    ps.executeQuery().use { rs ->
                        if (rs.next()) {
                            globalTariffPerGbUsd = rs.getDouble(1)
                        }
                    }
                }

                // 2. Load host accounts
                conn.prepareStatement(
                    "SELECT email, company_name, password, liquidity_usd, data_pool_mb FROM host_accounts"
                ).use { ps ->
                    ps.executeQuery().use { rs ->
                        while (rs.next()) {
                            val email = rs.getString("email")
                            hostAccounts[email] = HostAccount(
                                email = email,
                                companyName = rs.getString("company_name"),
                                password = rs.getString("password"),
                                liquidityUsd = rs.getDouble("liquidity_usd"),
                                dataPoolMb = rs.getDouble("data_pool_mb")
                            )
                        }
                    }
                }

                // 3. Load purchase logs, chronologically sorted schedules, and archived sessions per host
                for (acc in hostAccounts.values) {
                    conn.prepareStatement(
                        """
                        SELECT timestamp_str, gb_added, cost_deducted_usd, remaining_liquidity_usd
                        FROM purchase_logs
                        WHERE host_email = ?
                        ORDER BY id DESC
                        LIMIT 25
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, acc.email)
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                acc.purchaseHistory.add(
                                    ServerPurchaseLog(
                                        timestamp = rs.getString("timestamp_str"),
                                        gbAdded = rs.getDouble("gb_added"),
                                        costDeductedUsd = rs.getDouble("cost_deducted_usd"),
                                        remainingLiquidityUsd = rs.getDouble("remaining_liquidity_usd")
                                    )
                                )
                            }
                        }
                    }

                    conn.prepareStatement(
                        """
                        SELECT id, title, scheduled_for, scheduled_at_epoch_ms, room_code, room_mode, billing_mode, status, created_at
                        FROM scheduled_sessions
                        WHERE host_email = ? AND status = 'UPCOMING'
                        ORDER BY CASE WHEN scheduled_at_epoch_ms > 0 THEN scheduled_at_epoch_ms ELSE 9223372036854775807 END ASC,
                                 created_at DESC
                        LIMIT 25
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, acc.email)
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                acc.scheduledSessions.add(
                                    ScheduledSessionRecord(
                                        id = rs.getString("id"),
                                        title = rs.getString("title"),
                                        scheduledFor = rs.getString("scheduled_for"),
                                        scheduledAtEpochMs = rs.getLong("scheduled_at_epoch_ms"),
                                        roomCode = rs.getString("room_code"),
                                        roomMode = rs.getString("room_mode"),
                                        billingMode = normalizeBillingMode(rs.getString("billing_mode").orEmpty()),
                                        status = rs.getString("status"),
                                        createdAt = rs.getString("created_at")
                                    )
                                )
                            }
                        }
                    }

                    conn.prepareStatement(
                        """
                        SELECT id, title, room_code, room_mode, billing_mode, started_at, ended_at, duration_seconds,
                               peak_guests, consumed_mb, estimated_cost_usd, termination_reason,
                               chat_transcript_json, attendees_json, executive_summary, dialogue_transcript, transcript_status
                        FROM session_archives
                        WHERE host_email = ?
                        ORDER BY created_at DESC
                        LIMIT 50
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, acc.email)
                        ps.executeQuery().use { rs ->
                            while (rs.next()) {
                                val transcriptJson = rs.getString("chat_transcript_json").orEmpty()
                                val messages = runCatching {
                                    persistenceJson.decodeFromString(
                                        ListSerializer(RoomChatMessage.serializer()),
                                        transcriptJson
                                    )
                                }.getOrDefault(emptyList())

                                val attendeesJson = rs.getString("attendees_json").orEmpty()
                                val attendeesList = runCatching {
                                    persistenceJson.decodeFromString(
                                        ListSerializer(String.serializer()),
                                        attendeesJson
                                    )
                                }.getOrDefault(emptyList())

                                acc.archivedSessions.add(
                                    SessionArchiveRecord(
                                        id = rs.getString("id"),
                                        title = rs.getString("title"),
                                        roomCode = rs.getString("room_code"),
                                        roomMode = rs.getString("room_mode"),
                                        billingMode = normalizeBillingMode(rs.getString("billing_mode").orEmpty()),
                                        startedAt = rs.getString("started_at"),
                                        endedAt = rs.getString("ended_at"),
                                        durationSeconds = rs.getLong("duration_seconds"),
                                        peakGuests = rs.getInt("peak_guests"),
                                        consumedMb = rs.getDouble("consumed_mb"),
                                        estimatedCostUsd = rs.getDouble("estimated_cost_usd"),
                                        terminationReason = rs.getString("termination_reason"),
                                        chatTranscript = messages,
                                        attendees = mergeDeduplicatedAttendees(attendeesList, emptyList()),
                                        executiveSummary = rs.getString("executive_summary").orEmpty(),
                                        dialogueTranscript = rs.getString("dialogue_transcript").orEmpty(),
                                        transcriptStatus = rs.getString("transcript_status").orEmpty().ifBlank { "NONE" }
                                    )
                                )
                            }
                        }
                    }
                }

                // 4. Load recent Paynow transactions
                conn.prepareStatement(
                    """
                    SELECT reference, host_email, amount_usd, method, paynow_reference, poll_url, status, credited, created_at
                    FROM paynow_transactions
                    ORDER BY created_at DESC
                    LIMIT 200
                    """.trimIndent()
                ).use { ps ->
                    ps.executeQuery().use { rs ->
                        while (rs.next()) {
                            val tx = PaynowTransactionRecord(
                                reference = rs.getString("reference"),
                                hostEmail = rs.getString("host_email"),
                                amountUsd = rs.getDouble("amount_usd"),
                                method = rs.getString("method"),
                                paynowReference = rs.getString("paynow_reference"),
                                pollUrl = rs.getString("poll_url"),
                                status = rs.getString("status"),
                                credited = rs.getBoolean("credited"),
                                createdAt = rs.getString("created_at")
                            )
                            paymentTransactions[tx.reference] = tx
                        }
                    }
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB LOAD ERROR: ${e.message}")
        }
    }

    fun saveGlobalTariff(price: Double) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO mainframe_config (config_key, value_double)
                    VALUES ('global_tariff_per_gb_usd', ?)
                    ON CONFLICT (config_key) DO UPDATE SET value_double = EXCLUDED.value_double
                    """.trimIndent()
                ).use { ps ->
                    ps.setDouble(1, price)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB TARIFF SAVE ERROR: ${e.message}")
        }
    }

    fun upsertHostAccount(email: String, companyName: String, password: String, liquidityUsd: Double, dataPoolMb: Double) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO host_accounts (email, company_name, password, liquidity_usd, data_pool_mb)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (email) DO UPDATE SET
                        company_name = EXCLUDED.company_name,
                        password = EXCLUDED.password,
                        liquidity_usd = EXCLUDED.liquidity_usd,
                        data_pool_mb = EXCLUDED.data_pool_mb
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, email)
                    ps.setString(2, companyName)
                    ps.setString(3, password)
                    ps.setDouble(4, liquidityUsd)
                    ps.setDouble(5, dataPoolMb)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB ACCOUNT SAVE ERROR: ${e.message}")
        }
    }

    fun insertPurchaseLog(email: String, log: ServerPurchaseLog) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO purchase_logs (host_email, timestamp_str, gb_added, cost_deducted_usd, remaining_liquidity_usd)
                    VALUES (?, ?, ?, ?, ?)
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, email)
                    ps.setString(2, log.timestamp)
                    ps.setDouble(3, log.gbAdded)
                    ps.setDouble(4, log.costDeductedUsd)
                    ps.setDouble(5, log.remainingLiquidityUsd)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB PURCHASE LOG ERROR: ${e.message}")
        }
    }

    fun upsertScheduledSession(hostEmail: String, session: ScheduledSessionRecord) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO scheduled_sessions (
                        id, host_email, title, scheduled_for, scheduled_at_epoch_ms,
                        room_code, room_mode, billing_mode, status, created_at
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE SET
                        title = EXCLUDED.title,
                        scheduled_for = EXCLUDED.scheduled_for,
                        scheduled_at_epoch_ms = EXCLUDED.scheduled_at_epoch_ms,
                        room_mode = EXCLUDED.room_mode,
                        billing_mode = EXCLUDED.billing_mode,
                        status = EXCLUDED.status
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, session.id)
                    ps.setString(2, hostEmail)
                    ps.setString(3, session.title)
                    ps.setString(4, session.scheduledFor)
                    ps.setLong(5, session.scheduledAtEpochMs)
                    ps.setString(6, session.roomCode)
                    ps.setString(7, session.roomMode)
                    ps.setString(8, normalizeBillingMode(session.billingMode))
                    ps.setString(9, session.status)
                    ps.setString(10, session.createdAt)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB SCHEDULE UPSERT ERROR: ${e.message}")
        }
    }

    fun deleteScheduledSession(id: String) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement("DELETE FROM scheduled_sessions WHERE id = ?").use { ps ->
                    ps.setString(1, id)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB SCHEDULE DELETE ERROR: ${e.message}")
        }
    }

    fun insertSessionArchive(hostEmail: String, archive: SessionArchiveRecord) {
        val ds = dataSource ?: return
        try {
            val transcriptJson = persistenceJson.encodeToString(
                ListSerializer(RoomChatMessage.serializer()),
                archive.chatTranscript
            )
            val attendeesJson = persistenceJson.encodeToString(
                ListSerializer(String.serializer()),
                mergeDeduplicatedAttendees(archive.attendees, emptyList())
            )
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO session_archives (
                        id, host_email, title, room_code, room_mode, billing_mode, started_at, ended_at,
                        duration_seconds, peak_guests, consumed_mb, estimated_cost_usd,
                        termination_reason, chat_transcript_json, attendees_json,
                        executive_summary, dialogue_transcript, transcript_status
                    )
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO NOTHING
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, archive.id)
                    ps.setString(2, hostEmail)
                    ps.setString(3, archive.title)
                    ps.setString(4, archive.roomCode)
                    ps.setString(5, archive.roomMode)
                    ps.setString(6, normalizeBillingMode(archive.billingMode))
                    ps.setString(7, archive.startedAt)
                    ps.setString(8, archive.endedAt)
                    ps.setLong(9, archive.durationSeconds)
                    ps.setInt(10, archive.peakGuests)
                    ps.setDouble(11, archive.consumedMb)
                    ps.setDouble(12, archive.estimatedCostUsd)
                    ps.setString(13, archive.terminationReason)
                    ps.setString(14, transcriptJson)
                    ps.setString(15, attendeesJson)
                    ps.setString(16, archive.executiveSummary)
                    ps.setString(17, archive.dialogueTranscript)
                    ps.setString(18, archive.transcriptStatus)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB ARCHIVE INSERT ERROR: ${e.message}")
        }
    }

    fun updateSessionArchiveNotes(
        archiveId: String,
        hostEmail: String,
        attendees: List<String>,
        executiveSummary: String,
        dialogueTranscript: String,
        transcriptStatus: String
    ) {
        val ds = dataSource ?: return
        try {
            val attendeesJson = persistenceJson.encodeToString(
                ListSerializer(String.serializer()),
                mergeDeduplicatedAttendees(attendees, emptyList())
            )
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE session_archives
                    SET attendees_json = ?,
                        executive_summary = ?,
                        dialogue_transcript = ?,
                        transcript_status = ?
                    WHERE id = ? AND host_email = ?
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, attendeesJson)
                    ps.setString(2, executiveSummary)
                    ps.setString(3, dialogueTranscript)
                    ps.setString(4, transcriptStatus)
                    ps.setString(5, archiveId)
                    ps.setString(6, hostEmail)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB ARCHIVE NOTES UPDATE ERROR: ${e.message}")
        }
    }

    fun deleteSessionArchive(archiveId: String, hostEmail: String): Boolean {
        val ds = dataSource ?: return false
        return try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    "DELETE FROM session_archives WHERE id = ? AND host_email = ?"
                ).use { ps ->
                    ps.setString(1, archiveId)
                    ps.setString(2, hostEmail)
                    ps.executeUpdate() > 0
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB ARCHIVE DELETE ERROR: ${e.message}")
            false
        }
    }

    // GOOGLE PLAY MANDATORY COMPLIANCE: PERMANENTLY DELETE HOST ACCOUNT & ASSOCIATED DATA
    fun deleteHostAccountCompletely(email: String): Boolean {
        val ds = dataSource ?: return false
        return try {
            ds.connection.use { conn ->
                conn.autoCommit = false
                try {
                    conn.prepareStatement("DELETE FROM session_archives WHERE host_email = ?").use { ps ->
                        ps.setString(1, email)
                        ps.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM scheduled_sessions WHERE host_email = ?").use { ps ->
                        ps.setString(1, email)
                        ps.executeUpdate()
                    }
                    conn.prepareStatement("DELETE FROM purchase_logs WHERE host_email = ?").use { ps ->
                        ps.setString(1, email)
                        ps.executeUpdate()
                    }
                    // Retain minimal anonymized payment reference records for financial compliance while wiping email PII
                    conn.prepareStatement(
                        "UPDATE paynow_transactions SET host_email = 'REDACTED' WHERE host_email = ?"
                    ).use { ps ->
                        ps.setString(1, email)
                        ps.executeUpdate()
                    }
                    val deletedCount = conn.prepareStatement("DELETE FROM host_accounts WHERE email = ?").use { ps ->
                        ps.setString(1, email)
                        ps.executeUpdate()
                    }
                    conn.commit()
                    deletedCount > 0
                } catch (e: Exception) {
                    runCatching { conn.rollback() }
                    throw e
                } finally {
                    runCatching { conn.autoCommit = true }
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB ACCOUNT DELETE ERROR: ${e.message}")
            false
        }
    }

    fun upsertPaynowTransaction(tx: PaynowTransactionRecord) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    INSERT INTO paynow_transactions (reference, host_email, amount_usd, method, paynow_reference, poll_url, status, credited, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (reference) DO UPDATE SET
                        paynow_reference = EXCLUDED.paynow_reference,
                        poll_url = EXCLUDED.poll_url,
                        status = EXCLUDED.status,
                        credited = EXCLUDED.credited
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, tx.reference)
                    ps.setString(2, tx.hostEmail)
                    ps.setDouble(3, tx.amountUsd)
                    ps.setString(4, tx.method)
                    ps.setString(5, tx.paynowReference)
                    ps.setString(6, tx.pollUrl)
                    ps.setString(7, tx.status)
                    ps.setBoolean(8, tx.credited)
                    ps.setString(9, tx.createdAt)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB PAYNOW UPSERT ERROR: ${e.message}")
        }
    }

    fun updatePaynowStatusOnly(reference: String, paynowRef: String, status: String) {
        val ds = dataSource ?: return
        try {
            ds.connection.use { conn ->
                conn.prepareStatement(
                    """
                    UPDATE paynow_transactions
                    SET status = ?,
                        paynow_reference = CASE WHEN ? <> '' THEN ? ELSE paynow_reference END
                    WHERE reference = ? AND credited = FALSE
                    """.trimIndent()
                ).use { ps ->
                    ps.setString(1, status)
                    ps.setString(2, paynowRef)
                    ps.setString(3, paynowRef)
                    ps.setString(4, reference)
                    ps.executeUpdate()
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB PAYNOW STATUS ERROR: ${e.message}")
        }
    }

    fun tryCreditPaynowAtomically(reference: String, paynowRef: String): Triple<String, Double, Double>? {
        val ds = dataSource ?: return null
        try {
            ds.connection.use { conn ->
                conn.autoCommit = false
                try {
                    var hostEmail: String? = null
                    var amountUsd = 0.0
                    conn.prepareStatement(
                        """
                        UPDATE paynow_transactions
                        SET credited = TRUE,
                            status = 'PAID',
                            paynow_reference = CASE WHEN ? <> '' THEN ? ELSE paynow_reference END
                        WHERE reference = ? AND credited = FALSE
                        RETURNING host_email, amount_usd
                        """.trimIndent()
                    ).use { ps ->
                        ps.setString(1, paynowRef)
                        ps.setString(2, paynowRef)
                        ps.setString(3, reference)
                        ps.executeQuery().use { rs ->
                            if (rs.next()) {
                                hostEmail = rs.getString("host_email")
                                amountUsd = rs.getDouble("amount_usd")
                            }
                        }
                    }

                    val targetEmail = hostEmail
                    if (targetEmail == null) {
                        conn.rollback()
                        return null
                    }

                    var newLiquidity = 0.0
                    conn.prepareStatement(
                        """
                        UPDATE host_accounts
                        SET liquidity_usd = liquidity_usd + ?
                        WHERE email = ?
                        RETURNING liquidity_usd
                        """.trimIndent()
                    ).use { ps ->
                        ps.setDouble(1, amountUsd)
                        ps.setString(2, targetEmail)
                        ps.executeQuery().use { rs ->
                            if (rs.next()) {
                                newLiquidity = rs.getDouble("liquidity_usd")
                            }
                        }
                    }

                    conn.commit()
                    return Triple(targetEmail, amountUsd, newLiquidity)
                } catch (e: Exception) {
                    runCatching { conn.rollback() }
                    throw e
                } finally {
                    runCatching { conn.autoCommit = true }
                }
            }
        } catch (e: Exception) {
            System.err.println("NEON DB ATOMIC CREDIT ERROR: ${e.message}")
            return null
        }
    }
}

// --- AI MEETING SCRIBE (3-TIER FLASH FAILOVER + EXPONENTIAL BACKOFF + HEADER AUTH) ---
object GeminiMeetingScribe {
    private val RETRYABLE_HTTP_CODES = setOf(429, 500, 502, 503, 504)
    private const val MAX_ATTEMPTS_PER_MODEL = 3

    private fun buildFallbackNotes(
        title: String,
        attendees: List<String>,
        speakerTimeline: String,
        chatTranscript: List<RoomChatMessage>,
        reason: String
    ): Triple<String, String, String> {
        val attendeeStr = if (attendees.isEmpty()) "Host only" else attendees.joinToString(", ")
        val userMessages = chatTranscript.filter { it.role != "SYSTEM" }
        val summary = buildString {
            appendLine("• Session: $title")
            appendLine("• Attendees: $attendeeStr")
            appendLine("• Chat & Announcements Recorded: ${userMessages.size}")
            if (speakerTimeline.isNotBlank()) {
                appendLine("• Voice Activity: Active speaking turns captured.")
            }
            append("• Note: $reason")
        }
        val dialogue = buildString {
            if (userMessages.isNotEmpty()) {
                userMessages.forEach { msg ->
                    val prefix = if (msg.role == "ANNOUNCE") "[ANNOUNCEMENT] ${msg.sender}" else msg.sender
                    appendLine("$prefix: ${msg.text}")
                }
            }
            if (speakerTimeline.isNotBlank()) {
                if (isNotEmpty()) appendLine()
                appendLine("--- VOICE ACTIVITY LOG ---")
                append(speakerTimeline.take(3000))
            }
            if (isBlank()) {
                append("No spoken audio or chat dialogue was captured for this session.")
            }
        }
        return Triple(summary.trim(), dialogue.trim(), "FALLBACK")
    }

    private fun parseGeminiSuccess(rawResp: String): Triple<String, String, String>? {
        val root = persistenceJson.parseToJsonElement(rawResp).jsonObject
        val parts = root["candidates"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
        val fullText = parts
            ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
            ?.joinToString("\n")
            .orEmpty()
            .trim()

        if (fullText.isBlank()) return null

        val summaryPart: String
        val dialoguePart: String
        if (fullText.contains("===DIALOGUE===")) {
            val split = fullText.split("===DIALOGUE===", limit = 2)
            summaryPart = split[0].replace("===SUMMARY===", "").trim()
            dialoguePart = split[1].trim()
        } else {
            summaryPart = fullText.replace("===SUMMARY===", "").trim()
            dialoguePart = ""
        }

        return Triple(
            summaryPart.ifBlank { "Meeting completed." },
            dialoguePart.ifBlank { "No intelligible spoken dialogue detected." },
            "READY"
        )
    }

    suspend fun transcribeAndSummarize(
        title: String,
        companyName: String,
        attendees: List<String>,
        speakerTimeline: String,
        chatTranscript: List<RoomChatMessage>,
        audioBase64: String,
        mimeType: String
    ): Triple<String, String, String> = withContext(Dispatchers.IO) {
        if (GEMINI_API_KEY.isBlank()) {
            return@withContext buildFallbackNotes(
                title = title,
                attendees = attendees,
                speakerTimeline = speakerTimeline,
                chatTranscript = chatTranscript,
                reason = "Add GEMINI_API_KEY in Render Environment Group to enable automatic spoken dialogue transcription."
            )
        }
        if (audioBase64.isBlank()) {
            return@withContext buildFallbackNotes(
                title = title,
                attendees = attendees,
                speakerTimeline = speakerTimeline,
                chatTranscript = chatTranscript,
                reason = "No audio track was uploaded for this session."
            )
        }

        val chatContext = chatTranscript
            .filter { it.role != "SYSTEM" }
            .joinToString("\n") { "[${it.timestamp}] ${it.sender}: ${it.text}" }
            .ifBlank { "None" }

        val promptText = """
            You are an executive meeting secretary for the organization "$companyName".
            Meeting Title: "$title"
            Known Participants: ${if (attendees.isEmpty()) companyName else attendees.joinToString(", ")}
            Timestamped Speaker Activity Log (from live voice channel):
            ${speakerTimeline.ifBlank { "Not available — infer speakers as Host and Guest if distinct voices appear." }}
            In-Room Written Chat Messages:
            $chatContext

            Listen carefully to the attached meeting audio recording and produce TWO sections using these EXACT headers:

            ===SUMMARY===
            Write 3 to 6 concise, professional bullet points summarizing the main topics discussed, key decisions made, and any action items or next steps.

            ===DIALOGUE===
            Write a clean, speaker-labeled dialogue transcript of what was spoken (using the real participant names from the speaker log wherever possible, e.g.:
            Kupo: ...
            $companyName: ...
            ). Omit filler noise or silence. If no intelligible speech is present in the audio, state that clearly.
        """.trimIndent()

        val payloadBytes = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    putJsonArray("parts") {
                        addJsonObject { put("text", promptText) }
                        addJsonObject {
                            putJsonObject("inline_data") {
                                put("mime_type", mimeType.ifBlank { "audio/wav" })
                                put("data", audioBase64)
                            }
                        }
                    }
                }
            }
        }.toString().toByteArray(Charsets.UTF_8)

        val candidateModels = listOf(GEMINI_MODEL, GEMINI_FALLBACK_MODEL, GEMINI_LITE_FALLBACK_MODEL)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val attemptErrors = mutableListOf<String>()

        for (modelName in candidateModels) {
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent"

            for (attempt in 1..MAX_ATTEMPTS_PER_MODEL) {
                try {
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 30_000
                        readTimeout = 120_000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("x-goog-api-key", GEMINI_API_KEY)
                    }
                    conn.outputStream.use { it.write(payloadBytes) }

                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val rawResp = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    conn.disconnect()

                    if (code in 200..299) {
                        val parsed = runCatching { parseGeminiSuccess(rawResp) }.getOrNull()
                        if (parsed != null) {
                            println("GEMINI SCRIBE OK: model=$modelName attempt=$attempt")
                            return@withContext parsed
                        }
                        if (attempt < MAX_ATTEMPTS_PER_MODEL) {
                            delay(attempt * 2_000L)
                            continue
                        }
                        attemptErrors.add("$modelName=EMPTY")
                        break
                    }

                    System.err.println("GEMINI SCRIBE HTTP $code (model=$modelName, attempt=$attempt/$MAX_ATTEMPTS_PER_MODEL): ${rawResp.take(400)}")

                    when {
                        code in RETRYABLE_HTTP_CODES && attempt < MAX_ATTEMPTS_PER_MODEL -> {
                            delay(attempt * 2_500L)
                            continue
                        }
                        code in setOf(400, 401, 403) -> {
                            attemptErrors.add("$modelName=HTTP_$code")
                            return@withContext buildFallbackNotes(
                                title = title,
                                attendees = attendees,
                                speakerTimeline = speakerTimeline,
                                chatTranscript = chatTranscript,
                                reason = "AI transcription rejected (${attemptErrors.joinToString("; ")}) — check GEMINI_API_KEY in Render."
                            )
                        }
                        else -> {
                            attemptErrors.add("$modelName=HTTP_$code")
                            break
                        }
                    }
                } catch (e: Exception) {
                    System.err.println("GEMINI SCRIBE ERROR (model=$modelName, attempt=$attempt): ${e.message}")
                    if (attempt < MAX_ATTEMPTS_PER_MODEL) {
                        delay(attempt * 2_500L)
                    } else {
                        attemptErrors.add("$modelName=${e.javaClass.simpleName}")
                    }
                }
            }
        }

        buildFallbackNotes(
            title = title,
            attendees = attendees,
            speakerTimeline = speakerTimeline,
            chatTranscript = chatTranscript,
            reason = "AI transcription failed (${attemptErrors.joinToString("; ")}) — check Render GEMINI_API_KEY / GEMINI_MODEL."
        )
    }
}

// --- PURE-KOTLIN PAYNOW ZIMBABWE GATEWAY (SHA-512 ORDERED HASHING) ---
object PaynowGateway {
    private const val WEB_INIT_URL = "https://www.paynow.co.zw/interface/initiatetransaction"
    private const val EXPRESS_INIT_URL = "https://www.paynow.co.zw/interface/remotetransaction"

    private fun sha512UpperHex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-512").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02X".format(it) }
    }

    fun generateHash(fieldsInOrder: List<Pair<String, String>>, integrationKey: String): String {
        val sb = StringBuilder()
        for ((k, v) in fieldsInOrder) {
            if (!k.equals("hash", ignoreCase = true)) {
                sb.append(v)
            }
        }
        sb.append(integrationKey)
        return sha512UpperHex(sb.toString())
    }

    fun parseFormUrlEncodedOrdered(raw: String): List<Pair<String, String>> {
        if (raw.isBlank()) return emptyList()
        return raw.trim().split("&").mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) {
                null
            } else {
                val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                key to value
            }
        }
    }

    fun verifyHash(parsedFields: List<Pair<String, String>>, integrationKey: String): Boolean {
        val received = parsedFields.firstOrNull { it.first.equals("hash", ignoreCase = true) }?.second.orEmpty()
        if (received.isBlank()) return false
        val expected = generateHash(parsedFields, integrationKey)
        return received.equals(expected, ignoreCase = true)
    }

    fun isPaidStatus(status: String): Boolean {
        val norm = status.trim().lowercase(Locale.US)
        return norm == "paid" || norm == "awaiting delivery" || norm == "delivered"
    }

    suspend fun initiate(
        reference: String,
        amountUsd: Double,
        authEmail: String,
        method: String,
        phone: String,
        companyName: String
    ): Pair<Boolean, Map<String, String>> = withContext(Dispatchers.IO) {
        val amountFormatted = String.format(Locale.US, "%.2f", amountUsd)
        val cleanMethod = method.trim().lowercase(Locale.US)
        val isExpress = cleanMethod == "ecocash" || cleanMethod == "onemoney"
        val endpoint = if (isExpress) EXPRESS_INIT_URL else WEB_INIT_URL

        val fields = mutableListOf(
            "id" to PAYNOW_INTEGRATION_ID,
            "reference" to reference,
            "amount" to amountFormatted,
            "additionalinfo" to "Fellowship Liquidity Top-Up ($companyName)",
            "returnurl" to "$PUBLIC_BASE_URL/payment-return?ref=${URLEncoder.encode(reference, "UTF-8")}",
            "resulturl" to "$PUBLIC_BASE_URL/api/payments/paynow/callback",
            "authemail" to authEmail,
            "status" to "Message"
        )
        if (isExpress) {
            fields.add("phone" to phone.trim())
            fields.add("method" to cleanMethod)
        }

        val hash = generateHash(fields, PAYNOW_INTEGRATION_KEY)
        fields.add("hash" to hash)

        val encodedBody = fields.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 25_000
            readTimeout = 25_000
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        }
        conn.outputStream.use { it.write(encodedBody.toByteArray(Charsets.UTF_8)) }

        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()

        val parsed = parseFormUrlEncodedOrdered(responseText)
        val map = parsed.associate { it.first.lowercase(Locale.US) to it.second }
        val status = map["status"].orEmpty()

        if (!status.equals("Ok", ignoreCase = true)) {
            return@withContext false to mapOf(
                "error" to (map["error"]?.ifBlank { null } ?: "Paynow rejected transaction ($status)")
            )
        }
        if (!verifyHash(parsed, PAYNOW_INTEGRATION_KEY)) {
            return@withContext false to mapOf("error" to "Paynow response hash verification failed.")
        }
        true to map
    }

    suspend fun poll(pollUrl: String): Pair<Boolean, Map<String, String>> = withContext(Dispatchers.IO) {
        val conn = (URL(pollUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 25_000
            readTimeout = 25_000
        }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        conn.disconnect()

        val parsed = parseFormUrlEncodedOrdered(responseText)
        val map = parsed.associate { it.first.lowercase(Locale.US) to it.second }
        if (!verifyHash(parsed, PAYNOW_INTEGRATION_KEY)) {
            return@withContext false to mapOf("error" to "Paynow poll hash mismatch.")
        }
        true to map
    }
}

// --- PURE-KOTLIN AGORA ACCESSTOKEN2 (VERSION 007) GENERATOR ---
object AgoraTokenGenerator {
    private const val VERSION = "007"
    private const val SERVICE_TYPE_RTC = 1
    private const val PRIV_JOIN_CHANNEL = 1
    private const val PRIV_PUBLISH_AUDIO = 2
    private const val PRIV_PUBLISH_VIDEO = 3
    private const val PRIV_PUBLISH_DATA = 4
    private val secureRandom = SecureRandom()

    private fun packUint16(value: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()

    private fun packUint32(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()

    private fun packBytes(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(packUint16(bytes.size))
        out.write(bytes)
        return out.toByteArray()
    }

    private fun packString(str: String): ByteArray = packBytes(str.toByteArray(Charsets.UTF_8))

    private fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message)
    }

    private fun compressZlib(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            out.write(buffer, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    fun buildRtcToken(
        appId: String,
        appCertificate: String,
        channelName: String,
        uid: Int = 0,
        expireSeconds: Int = 86_400
    ): String {
        val issueTs = (System.currentTimeMillis() / 1000L).toInt()
        val salt = secureRandom.nextInt(99_999_999) + 1

        var signing = hmacSha256(packUint32(issueTs), appCertificate.toByteArray(Charsets.UTF_8))
        signing = hmacSha256(packUint32(salt), signing)

        val privileges = TreeMap<Int, Int>().apply {
            put(PRIV_JOIN_CHANNEL, expireSeconds)
            put(PRIV_PUBLISH_AUDIO, expireSeconds)
            put(PRIV_PUBLISH_VIDEO, expireSeconds)
            put(PRIV_PUBLISH_DATA, expireSeconds)
        }
        val serviceOut = ByteArrayOutputStream()
        serviceOut.write(packUint16(SERVICE_TYPE_RTC))
        serviceOut.write(packUint16(privileges.size))
        for ((privKey, privExpire) in privileges) {
            serviceOut.write(packUint16(privKey))
            serviceOut.write(packUint32(privExpire))
        }
        serviceOut.write(packString(channelName))
        serviceOut.write(packString(if (uid == 0) "" else uid.toString()))
        val packedRtcService = serviceOut.toByteArray()

        val infoOut = ByteArrayOutputStream()
        infoOut.write(packString(appId))
        infoOut.write(packUint32(issueTs))
        infoOut.write(packUint32(expireSeconds))
        infoOut.write(packUint32(salt))
        infoOut.write(packUint16(1))
        infoOut.write(packedRtcService)
        val signingInfo = infoOut.toByteArray()

        val signature = hmacSha256(signing, signingInfo)
        val contentOut = ByteArrayOutputStream()
        contentOut.write(packBytes(signature))
        contentOut.write(signingInfo)

        val compressed = compressZlib(contentOut.toByteArray())
        return VERSION + Base64.getEncoder().encodeToString(compressed)
    }
}

// ============================================================
// === END OF Main.kt — BATCH 1 OF 3 (KEEP BATCH 3 AS-IS)   ===
// ============================================================
// ============================================================
// === START OF Main.kt — BATCH 2 OF 3 (PASTE BELOW B1)     ===
// ============================================================

// --- MULTI-TENANT MOTHER MAINFRAME STATE (NEON POSTGRES + JSON FALLBACK) ---
val globalLock = Any()
val diskLock = Any()
val paymentLock = Any()
val persistenceJson = Json {
    prettyPrint = true
    ignoreUnknownKeys = true
    encodeDefaults = true
}
val stateBackupFile = File("fellowship_state.json")

@Volatile var globalTariffPerGbUsd: Double = DEFAULT_TARIFF_PER_GB_USD
@Volatile var lastUsageDiskSaveMs: Long = 0L

class HostAccount(
    val email: String,
    val companyName: String,
    @Volatile var password: String,
    @Volatile var liquidityUsd: Double = EXECUTIVE_STARTING_LIQUIDITY_USD,
    @Volatile var dataPoolMb: Double = STARTING_POOL_MB,
    @Volatile var activeRoomCode: String? = null,
    val purchaseHistory: CopyOnWriteArrayList<ServerPurchaseLog> = CopyOnWriteArrayList(),
    val scheduledSessions: CopyOnWriteArrayList<ScheduledSessionRecord> = CopyOnWriteArrayList(),
    val archivedSessions: CopyOnWriteArrayList<SessionArchiveRecord> = CopyOnWriteArrayList(),
    val dashboardSessions: CopyOnWriteArraySet<DefaultWebSocketServerSession> = CopyOnWriteArraySet()
)

@Serializable
data class RoomChatMessage(
    val timestamp: String,
    val role: String,   // "HOST", "GUEST", "ANNOUNCE", "SYSTEM"
    val sender: String,
    val text: String
)

@Serializable
data class ScheduledSessionRecord(
    val id: String,
    val title: String,
    val scheduledFor: String,
    val scheduledAtEpochMs: Long = 0L,
    val roomCode: String,
    val roomMode: String = "INTERACTIVE",
    val billingMode: String = "STANDARD", // "STANDARD" (Own Data / Zoom-style) or "SPONSORED" (Host Data Shield)
    val status: String = "UPCOMING",
    val createdAt: String = ""
)

@Serializable
data class SessionArchiveRecord(
    val id: String,
    val title: String,
    val roomCode: String,
    val roomMode: String = "INTERACTIVE",
    val billingMode: String = "STANDARD", // "STANDARD" or "SPONSORED"
    val startedAt: String,
    val endedAt: String,
    val durationSeconds: Long,
    val peakGuests: Int,
    val consumedMb: Double,
    val estimatedCostUsd: Double,
    val terminationReason: String,
    val chatTranscript: List<RoomChatMessage> = emptyList(),
    val attendees: List<String> = emptyList(),
    val executiveSummary: String = "",
    val dialogueTranscript: String = "",
    val transcriptStatus: String = "NONE" // "NONE", "PROCESSING", "READY", "FALLBACK"
)

@Serializable
data class PaynowTransactionRecord(
    val reference: String,
    val hostEmail: String,
    val amountUsd: Double,
    val method: String,
    var paynowReference: String = "",
    var pollUrl: String = "",
    var status: String = "PENDING",
    var credited: Boolean = false,
    val createdAt: String = ""
)

val hostAccounts = ConcurrentHashMap<String, HostAccount>()
val allConnectedDashboards = CopyOnWriteArraySet<DefaultWebSocketServerSession>()
val activeRooms = ConcurrentHashMap<String, SponsoredRoom>()
val paymentTransactions = ConcurrentHashMap<String, PaynowTransactionRecord>()

// --- PASSWORD RECOVERY & PRE-SIGNUP EMAIL VERIFICATION OTP STORES (SHA-256 HASHED, 15-MIN EXPIRY, MAX 5 ATTEMPTS) ---
data class PasswordResetOtp(
    val codeHash: ByteArray,
    val expiresAtMs: Long,
    @Volatile var attempts: Int = 0
)

data class PendingRegistrationOtp(
    val companyName: String,
    val email: String,
    val passwordHash: String,
    val codeHash: ByteArray,
    val expiresAtMs: Long,
    @Volatile var attempts: Int = 0
)

@Serializable
data class VerifyRegistrationRequest(
    val email: String,
    val code: String
)

val passwordResetOtps = ConcurrentHashMap<String, PasswordResetOtp>()
val pendingRegistrationOtps = ConcurrentHashMap<String, PendingRegistrationOtp>()
private val otpRandom = SecureRandom()

private fun sha256Bytes(input: String): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))

private fun generateHostSecret(): String {
    val bytes = ByteArray(18).also { otpRandom.nextBytes(it) }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

fun issueRegistrationOtp(companyName: String, email: String, passwordHash: String): String {
    val now = System.currentTimeMillis()
    if (pendingRegistrationOtps.size > 1000) {
        pendingRegistrationOtps.entries.removeIf { it.value.expiresAtMs < now }
    }
    val cleanEmail = email.trim().lowercase(Locale.US)
    val code = (otpRandom.nextInt(900_000) + 100_000).toString()
    pendingRegistrationOtps[cleanEmail] = PendingRegistrationOtp(
        companyName = companyName,
        email = cleanEmail,
        passwordHash = passwordHash,
        codeHash = sha256Bytes("reg:$cleanEmail:$code"),
        expiresAtMs = now + 900_000L, // 15 minutes
        attempts = 0
    )
    return code
}

fun verifyAndConsumeRegistrationOtp(email: String, rawCode: String): Triple<Boolean, String, PendingRegistrationOtp?> {
    val cleanEmail = email.trim().lowercase(Locale.US)
    val cleanCode = rawCode.trim()
    val entry = pendingRegistrationOtps[cleanEmail]
        ?: return Triple(false, "NO ACTIVE VERIFICATION CODE. REQUEST A NEW ONE.", null)

    if (System.currentTimeMillis() > entry.expiresAtMs) {
        pendingRegistrationOtps.remove(cleanEmail)
        return Triple(false, "VERIFICATION CODE EXPIRED. REQUEST A NEW ONE.", null)
    }

    val expected = sha256Bytes("reg:$cleanEmail:$cleanCode")
    val matches = MessageDigest.isEqual(expected, entry.codeHash)
    if (!matches) {
        entry.attempts += 1
        if (entry.attempts >= 5) {
            pendingRegistrationOtps.remove(cleanEmail)
            return Triple(false, "TOO MANY WRONG CODES. REQUEST A NEW ONE.", null)
        }
        return Triple(false, "INVALID 6-DIGIT CODE (${5 - entry.attempts} ATTEMPTS LEFT).", null)
    }

    pendingRegistrationOtps.remove(cleanEmail)
    return Triple(true, "VERIFIED", entry)
}

fun issuePasswordResetOtp(email: String): String {
    val cleanEmail = email.trim().lowercase(Locale.US)
    val code = (otpRandom.nextInt(900_000) + 100_000).toString()
    passwordResetOtps[cleanEmail] = PasswordResetOtp(
        codeHash = sha256Bytes("$cleanEmail:$code"),
        expiresAtMs = System.currentTimeMillis() + 900_000L, // 15 minutes
        attempts = 0
    )
    return code
}

fun verifyAndConsumeResetOtp(email: String, rawCode: String): Pair<Boolean, String> {
    val cleanEmail = email.trim().lowercase(Locale.US)
    val cleanCode = rawCode.trim()
    val entry = passwordResetOtps[cleanEmail]
        ?: return false to "NO ACTIVE RESET CODE. REQUEST A NEW ONE."

    if (System.currentTimeMillis() > entry.expiresAtMs) {
        passwordResetOtps.remove(cleanEmail)
        return false to "RESET CODE EXPIRED. REQUEST A NEW ONE."
    }

    val expected = sha256Bytes("$cleanEmail:$cleanCode")
    val matches = MessageDigest.isEqual(expected, entry.codeHash)
    if (!matches) {
        entry.attempts += 1
        if (entry.attempts >= 5) {
            passwordResetOtps.remove(cleanEmail)
            return false to "TOO MANY WRONG CODES. REQUEST A NEW ONE."
        }
        return false to "INVALID 6-DIGIT CODE (${5 - entry.attempts} ATTEMPTS LEFT)."
    }

    passwordResetOtps.remove(cleanEmail)
    return true to "VERIFIED"
}

@Serializable
data class ServerPurchaseLog(
    val timestamp: String,
    val gbAdded: Double,
    val costDeductedUsd: Double,
    val remainingLiquidityUsd: Double
)

@Serializable
data class PersistedHostAccount(
    val email: String,
    val companyName: String,
    val password: String,
    val liquidityUsd: Double,
    val dataPoolMb: Double,
    val purchaseHistory: List<ServerPurchaseLog> = emptyList(),
    val scheduledSessions: List<ScheduledSessionRecord> = emptyList(),
    val archivedSessions: List<SessionArchiveRecord> = emptyList()
)

@Serializable
data class PersistedMainframeState(
    val globalTariffPerGbUsd: Double,
    val accounts: List<PersistedHostAccount>,
    val transactions: List<PaynowTransactionRecord> = emptyList()
)

fun saveLocalFallbackJson() {
    synchronized(diskLock) {
        try {
            val accountsSnapshot = hostAccounts.values.map { acc ->
                synchronized(acc) {
                    PersistedHostAccount(
                        email = acc.email,
                        companyName = acc.companyName,
                        password = acc.password,
                        liquidityUsd = acc.liquidityUsd,
                        dataPoolMb = acc.dataPoolMb,
                        purchaseHistory = acc.purchaseHistory.take(25),
                        scheduledSessions = acc.scheduledSessions.take(25),
                        archivedSessions = acc.archivedSessions.take(50)
                    )
                }
            }
            val txSnapshot = paymentTransactions.values.toList().takeLast(200)
            val payload = PersistedMainframeState(
                globalTariffPerGbUsd = globalTariffPerGbUsd,
                accounts = accountsSnapshot,
                transactions = txSnapshot
            )
            val serialized = persistenceJson.encodeToString(PersistedMainframeState.serializer(), payload)
            stateBackupFile.writeText(serialized)
        } catch (_: Exception) {
        }
    }
}

suspend fun persistAccount(account: HostAccount) = withContext(Dispatchers.IO) {
    val liq: Double
    val pool: Double
    val pass: String
    synchronized(account) {
        liq = account.liquidityUsd
        pool = account.dataPoolMb
        pass = account.password
    }
    if (NeonDatabase.isConnected) {
        NeonDatabase.upsertHostAccount(account.email, account.companyName, pass, liq, pool)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun persistAccountWithLog(account: HostAccount, log: ServerPurchaseLog) = withContext(Dispatchers.IO) {
    val liq: Double
    val pool: Double
    val pass: String
    synchronized(account) {
        liq = account.liquidityUsd
        pool = account.dataPoolMb
        pass = account.password
    }
    if (NeonDatabase.isConnected) {
        NeonDatabase.upsertHostAccount(account.email, account.companyName, pass, liq, pool)
        NeonDatabase.insertPurchaseLog(account.email, log)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun persistGlobalTariff(price: Double) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.saveGlobalTariff(price)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun persistPaynowTransaction(tx: PaynowTransactionRecord) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.upsertPaynowTransaction(tx)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun persistScheduledSession(hostEmail: String, session: ScheduledSessionRecord) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.upsertScheduledSession(hostEmail, session)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun removePersistedSchedule(id: String) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.deleteScheduledSession(id)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun persistSessionArchive(hostEmail: String, archive: SessionArchiveRecord) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.insertSessionArchive(hostEmail, archive)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun removePersistedArchive(archiveId: String, hostEmail: String) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.deleteSessionArchive(archiveId, hostEmail)
    } else {
        saveLocalFallbackJson()
    }
}

suspend fun persistArchiveNotesUpdate(
    archiveId: String,
    hostEmail: String,
    attendees: List<String>,
    executiveSummary: String,
    dialogueTranscript: String,
    transcriptStatus: String
) = withContext(Dispatchers.IO) {
    if (NeonDatabase.isConnected) {
        NeonDatabase.updateSessionArchiveNotes(
            archiveId = archiveId,
            hostEmail = hostEmail,
            attendees = attendees,
            executiveSummary = executiveSummary,
            dialogueTranscript = dialogueTranscript,
            transcriptStatus = transcriptStatus
        )
    } else {
        saveLocalFallbackJson()
    }
}

// GOOGLE PLAY MANDATORY COMPLIANCE: ATOMIC IN-MEMORY + NEON ACCOUNT & DATA PURGE
suspend fun permanentlyDeleteHostAccount(account: HostAccount) {
    val targetEmail = account.email

    // 1. Terminate any live rooms owned by this organization without creating new archives
    val ownedRooms = activeRooms.values.filter { !it.isQuickRoom && it.hostEmail == targetEmail }
    for (room in ownedRooms) {
        synchronized(room) {
            room.isActive = false
            room.archived = true
        }
        for (p in room.participants) {
            runCatching {
                p.session.send(Frame.Text("CUTOFF:HOST_ACCOUNT_DELETED"))
                p.session.close(CloseReason(CloseReason.Codes.NORMAL, "Host account deleted"))
            }
        }
        room.participants.clear()
        activeRooms.remove(room.code)
    }

    // 2. Disconnect all active dashboard WebSocket sessions for this host
    for (ws in account.dashboardSessions) {
        runCatching {
            ws.close(CloseReason(CloseReason.Codes.NORMAL, "Account deleted"))
        }
        allConnectedDashboards.remove(ws)
    }
    account.dashboardSessions.clear()

    // 3. Remove account from live memory and redact email PII in cached payment references
    hostAccounts.remove(targetEmail)
    passwordResetOtps.remove(targetEmail)
    pendingRegistrationOtps.remove(targetEmail)
    synchronized(paymentLock) {
        for ((ref, tx) in paymentTransactions) {
            if (tx.hostEmail == targetEmail) {
                paymentTransactions[ref] = tx.copy(hostEmail = "REDACTED")
            }
        }
    }

    // 4. Permanently delete account, schedules, purchase logs, and archives in Neon PostgreSQL (or JSON fallback)
    withContext(Dispatchers.IO) {
        if (NeonDatabase.isConnected) {
            NeonDatabase.deleteHostAccountCompletely(targetEmail)
        } else {
            saveLocalFallbackJson()
        }
    }
}

fun sortSchedulesChronologically(account: HostAccount) {
    synchronized(account) {
        val sorted = account.scheduledSessions.sortedWith(
            compareBy<ScheduledSessionRecord> {
                if (it.scheduledAtEpochMs > 0L) it.scheduledAtEpochMs else Long.MAX_VALUE
            }.thenByDescending { it.createdAt }
        )
        account.scheduledSessions.clear()
        account.scheduledSessions.addAll(sorted)
    }
}

fun initializeMainframeStorage() {
    NeonDatabase.init()

    if (NeonDatabase.isConnected) {
        NeonDatabase.loadAllIntoMemory()
    } else if (stateBackupFile.exists()) {
        synchronized(diskLock) {
            try {
                val raw = stateBackupFile.readText()
                val restored = persistenceJson.decodeFromString(PersistedMainframeState.serializer(), raw)
                globalTariffPerGbUsd = restored.globalTariffPerGbUsd
                restored.accounts.forEach { saved ->
                    hostAccounts[saved.email] = HostAccount(
                        email = saved.email,
                        companyName = saved.companyName,
                        password = saved.password,
                        liquidityUsd = saved.liquidityUsd,
                        dataPoolMb = saved.dataPoolMb,
                        purchaseHistory = CopyOnWriteArrayList(saved.purchaseHistory),
                        scheduledSessions = CopyOnWriteArrayList(saved.scheduledSessions),
                        archivedSessions = CopyOnWriteArrayList(
                            saved.archivedSessions.map { arc ->
                                arc.copy(attendees = mergeDeduplicatedAttendees(arc.attendees, emptyList()))
                            }
                        )
                    )
                }
                restored.transactions.forEach { tx ->
                    paymentTransactions[tx.reference] = tx
                }
            } catch (_: Exception) {
            }
        }
    }

    // Default executive account (host@fellowship.com) is always preserved untouched
    val defaultEmail = "host@fellowship.com"
    if (!hostAccounts.containsKey(defaultEmail)) {
        val defaultAcc = HostAccount(
            email = defaultEmail,
            companyName = "FELLOWSHIP HQ",
            password = PasswordHasher.hash("vault2026"),
            liquidityUsd = EXECUTIVE_STARTING_LIQUIDITY_USD,
            dataPoolMb = STARTING_POOL_MB
        )
        hostAccounts[defaultEmail] = defaultAcc
        if (NeonDatabase.isConnected) {
            NeonDatabase.upsertHostAccount(
                defaultAcc.email,
                defaultAcc.companyName,
                defaultAcc.password,
                defaultAcc.liquidityUsd,
                defaultAcc.dataPoolMb
            )
            NeonDatabase.saveGlobalTariff(globalTariffPerGbUsd)
        } else {
            saveLocalFallbackJson()
        }
    }
}

data class RoomParticipant(
    val session: DefaultWebSocketServerSession,
    val role: String, // "HOST" or "GUEST"
    val displayName: String,
    @Volatile var agoraUid: Int = 0
)

class SponsoredRoom(
    val code: String,
    val hostEmail: String,
    val hostDisplayName: String,
    val title: String,
    val roomMode: String,
    val billingMode: String, // "STANDARD" (Own Data / Zoom-style) or "SPONSORED" (Host Data Shield)
    val channelName: String,
    val agoraToken: String,
    val isQuickRoom: Boolean = false,
    val hostSecret: String = "",
    val startedAtMs: Long = System.currentTimeMillis(),
    val startedAtStr: String = nowCat("yyyy-MM-dd HH:mm"),
    @Volatile var isActive: Boolean = true,
    @Volatile var isLocked: Boolean = false,
    @Volatile var maxDataCapMb: Double = 0.0, // Applies only in SPONSORED mode; 0.0 = full shield
    @Volatile var archived: Boolean = false,
    @Volatile var archiveId: String = "",
    @Volatile var totalConsumedMb: Double = 0.0,
    @Volatile var peakGuests: Int = 0,
    val participants: CopyOnWriteArraySet<RoomParticipant> = CopyOnWriteArraySet(),
    val attendeeNames: CopyOnWriteArraySet<String> = CopyOnWriteArraySet(),
    val uidToName: ConcurrentHashMap<Int, String> = ConcurrentHashMap(),
    val raisedHandUids: CopyOnWriteArraySet<Int> = CopyOnWriteArraySet(),
    val chatLog: CopyOnWriteArrayList<RoomChatMessage> = CopyOnWriteArrayList()
)

fun generateUniqueRoomCode(): String {
    var code: String
    do {
        code = Random.nextInt(100000, 999999).toString()
        val reservedInSchedule = hostAccounts.values.any { acc ->
            acc.scheduledSessions.any { it.roomCode == code && it.status == "UPCOMING" }
        }
    } while (activeRooms.containsKey(code) || reservedInSchedule)
    return code
}

fun findUpcomingScheduleByCode(code: String): Pair<HostAccount, ScheduledSessionRecord>? {
    for (acc in hostAccounts.values) {
        val match = acc.scheduledSessions.firstOrNull { it.roomCode == code && it.status == "UPCOMING" }
        if (match != null) return acc to match
    }
    return null
}

private fun mintAgoraChannelAndToken(roomCode: String): Pair<String, String> {
    val autoMint = isAutoTokenMintingEnabled()
    val channelName = if (autoMint) "ROOM_$roomCode" else "SECTOR_ALPHA"
    val mintedToken = if (autoMint) {
        AgoraTokenGenerator.buildRtcToken(
            appId = AGORA_APP_ID,
            appCertificate = AGORA_APP_CERTIFICATE,
            channelName = channelName,
            uid = 0,
            expireSeconds = 86_400
        )
    } else {
        FALLBACK_TEMP_TOKEN
    }
    return channelName to mintedToken
}

suspend fun openLiveRoomForHost(
    account: HostAccount,
    requestedCode: String?,
    title: String,
    roomMode: String,
    billingMode: String = "STANDARD",
    maxDataCapMb: Double = 0.0
): SponsoredRoom {
    account.activeRoomCode?.let { prevCode ->
        activeRooms[prevCode]?.let { oldRoom ->
            if (oldRoom.isActive) enforceRoomCutoff(oldRoom, "HOST_OPENED_NEW_SECTOR")
        }
    }

    val roomCode = if (!requestedCode.isNullOrBlank() && activeRooms[requestedCode]?.isActive != true) {
        requestedCode
    } else {
        generateUniqueRoomCode()
    }

    val (channelName, mintedToken) = mintAgoraChannelAndToken(roomCode)
    val cleanTitle = sanitizePipeField(title, 60).ifBlank { "${account.companyName} LIVE" }
    val cleanMode = normalizeRoomMode(roomMode)
    val cleanBilling = normalizeBillingMode(billingMode)
    val safeCapMb = if (cleanBilling == "SPONSORED" && maxDataCapMb.isFinite() && maxDataCapMb > 0.0) {
        maxDataCapMb
    } else {
        0.0
    }

    val room = SponsoredRoom(
        code = roomCode,
        hostEmail = account.email,
        hostDisplayName = account.companyName,
        title = cleanTitle,
        roomMode = cleanMode,
        billingMode = cleanBilling,
        channelName = channelName,
        agoraToken = mintedToken,
        isQuickRoom = false,
        maxDataCapMb = safeCapMb
    )
    room.attendeeNames.add("${account.companyName} (Host)")
    val modeSummary = when {
        cleanBilling == "STANDARD" -> "STANDARD FREE • OWN DATA"
        safeCapMb > 0.0 -> "SPONSORED SHIELD • CAP ${String.format(Locale.US, "%.0f", safeCapMb)} MB"
        else -> "SPONSORED SHIELD"
    }
    room.chatLog.add(
        RoomChatMessage(
            timestamp = nowCat("HH:mm"),
            role = "SYSTEM",
            sender = "MAINFRAME",
            text = "SESSION STARTED • $cleanTitle ($cleanMode • $modeSummary)"
        )
    )

    activeRooms[roomCode] = room
    synchronized(account) {
        account.activeRoomCode = roomCode
    }

    pushStateToOrganization(account, "ROOM $roomCode OPENED ($cleanBilling) • $cleanTitle")
    return room
}

// ZOOM-STYLE INSTANT FREE MEETING (NO ACCOUNT REQUIRED • OWN DATA • SECURED BY ONE-TIME HOST SECRET)
fun openQuickStandardRoom(
    hostName: String,
    title: String,
    roomMode: String
): SponsoredRoom {
    val now = System.currentTimeMillis()
    activeRooms.entries.removeIf { (_, r) ->
        r.isQuickRoom && (!r.isActive || (r.participants.isEmpty() && now - r.startedAtMs > 6 * 3_600_000L))
    }

    val roomCode = generateUniqueRoomCode()
    val (channelName, mintedToken) = mintAgoraChannelAndToken(roomCode)
    val cleanHost = sanitizePipeField(hostName, 32).ifBlank { "HOST" }
    val cleanTitle = sanitizePipeField(title, 60).ifBlank { "${cleanHost.uppercase(Locale.US)}'S MEETING" }
    val cleanMode = normalizeRoomMode(roomMode)
    val secret = generateHostSecret()

    val room = SponsoredRoom(
        code = roomCode,
        hostEmail = "",
        hostDisplayName = cleanHost,
        title = cleanTitle,
        roomMode = cleanMode,
        billingMode = "STANDARD",
        channelName = channelName,
        agoraToken = mintedToken,
        isQuickRoom = true,
        hostSecret = secret,
        maxDataCapMb = 0.0
    )
    room.attendeeNames.add("$cleanHost (Host)")
    room.chatLog.add(
        RoomChatMessage(
            timestamp = nowCat("HH:mm"),
            role = "SYSTEM",
            sender = "MAINFRAME",
            text = "INSTANT MEETING STARTED • $cleanTitle ($cleanMode • STANDARD FREE)"
        )
    )
    activeRooms[roomCode] = room
    return room
}

fun buildHostStateResponse(account: HostAccount): HostStateResponse {
    synchronized(account) {
        return HostStateResponse(
            email = account.email,
            companyName = account.companyName,
            liquidityUsd = account.liquidityUsd,
            tariffPerGbUsd = globalTariffPerGbUsd,
            dataPoolMb = account.dataPoolMb,
            activeRoomCode = account.activeRoomCode,
            purchaseHistory = account.purchaseHistory.take(10),
            scheduledSessions = account.scheduledSessions.take(20),
            archivedSessions = account.archivedSessions.take(50)
        )
    }
}

suspend fun broadcastTariffToAllOrganizations(newPrice: Double) {
    synchronized(globalLock) {
        globalTariffPerGbUsd = newPrice
    }
    persistGlobalTariff(newPrice)
    val formatted = String.format(Locale.US, "%,.2f", newPrice)
    val payload = "TARIFF_UPDATE:$newPrice|MOTHER COMMAND: GLOBAL RATE SET TO $$formatted / GB"
    for (session in allConnectedDashboards) {
        try {
            session.send(Frame.Text(payload))
        } catch (_: Exception) {
            allConnectedDashboards.remove(session)
        }
    }
}

suspend fun pushStateToOrganization(account: HostAccount, note: String) {
    val liq: Double
    val pool: Double
    val roomCode: String
    synchronized(account) {
        liq = account.liquidityUsd
        pool = account.dataPoolMb
        roomCode = account.activeRoomCode ?: ""
    }
    val payload = "STATE_SYNC:$liq|$pool|$roomCode|$note"
    for (session in account.dashboardSessions) {
        try {
            session.send(Frame.Text(payload))
        } catch (_: Exception) {
            account.dashboardSessions.remove(session)
            allConnectedDashboards.remove(session)
        }
    }
}

suspend fun applyPaynowSettlement(
    reference: String,
    paynowRef: String,
    reportedStatus: String,
    reportedAmount: Double?
): PaynowTransactionRecord? {
    val tx = paymentTransactions[reference] ?: return null
    val amountValid = reportedAmount == null || abs(reportedAmount - tx.amountUsd) <= 0.02
    val shouldCredit = amountValid && PaynowGateway.isPaidStatus(reportedStatus)

    var creditedAccount: HostAccount? = null
    var creditedAmount = 0.0

    if (NeonDatabase.isConnected) {
        if (shouldCredit) {
            val atomicResult = withContext(Dispatchers.IO) {
                NeonDatabase.tryCreditPaynowAtomically(reference, paynowRef)
            }
            if (atomicResult != null) {
                val (hostEmail, amountUsd, newLiquidity) = atomicResult
                synchronized(paymentLock) {
                    if (paynowRef.isNotBlank()) tx.paynowReference = paynowRef
                    tx.status = "PAID"
                    tx.credited = true
                }
                val acc = hostAccounts[hostEmail]
                if (acc != null) {
                    synchronized(acc) {
                        acc.liquidityUsd = newLiquidity
                    }
                    creditedAccount = acc
                    creditedAmount = amountUsd
                }
            } else {
                synchronized(paymentLock) {
                    if (paynowRef.isNotBlank()) tx.paynowReference = paynowRef
                    if (tx.credited) tx.status = "PAID"
                }
            }
        } else {
            val upperStatus = reportedStatus.ifBlank { tx.status }.uppercase(Locale.US)
            synchronized(paymentLock) {
                if (paynowRef.isNotBlank()) tx.paynowReference = paynowRef
                if (!tx.credited) tx.status = upperStatus
            }
            withContext(Dispatchers.IO) {
                NeonDatabase.updatePaynowStatusOnly(reference, paynowRef, upperStatus)
            }
        }
    } else {
        var creditedNow = false
        synchronized(paymentLock) {
            if (paynowRef.isNotBlank()) tx.paynowReference = paynowRef
            if (reportedStatus.isNotBlank() && !tx.credited) {
                tx.status = reportedStatus.uppercase(Locale.US)
            }
            if (!tx.credited && shouldCredit) {
                val acc = hostAccounts[tx.hostEmail]
                if (acc != null) {
                    synchronized(acc) {
                        acc.liquidityUsd += tx.amountUsd
                    }
                    tx.credited = true
                    tx.status = "PAID"
                    creditedNow = true
                    creditedAccount = acc
                    creditedAmount = tx.amountUsd
                }
            }
        }
        withContext(Dispatchers.IO) { saveLocalFallbackJson() }
        if (!creditedNow) creditedAccount = null
    }

    if (creditedAccount != null) {
        val formatted = String.format(Locale.US, "%,.2f", creditedAmount)
        pushStateToOrganization(creditedAccount!!, "PAYNOW DEPOSIT: +$$formatted CREDITED")
    }

    return tx
}

suspend fun broadcastRoomSync(room: SponsoredRoom) {
    val guestCount = room.participants.count { it.role == "GUEST" }
    if (guestCount > room.peakGuests) {
        room.peakGuests = guestCount
    }

    val remainingMb: Double
    val status: String
    if (room.billingMode == "STANDARD") {
        val account = if (room.hostEmail.isNotBlank()) hostAccounts[room.hostEmail] else null
        remainingMb = account?.let { synchronized(it) { it.dataPoolMb } } ?: 0.0
        status = if (!room.isActive) "ENDED" else "STANDARD"
    } else {
        val account = hostAccounts[room.hostEmail] ?: return
        synchronized(account) {
            remainingMb = account.dataPoolMb
            val capLow = room.maxDataCapMb > 0.0 && (room.maxDataCapMb - room.totalConsumedMb) <= 50.0
            status = when {
                !room.isActive -> "ENDED"
                remainingMb <= 0.0 -> "DEPLETED"
                remainingMb <= 100.0 || capLow -> "LOW_DATA"
                else -> "ACTIVE"
            }
        }
    }

    val payload = "POOL_SYNC:$remainingMb|${room.totalConsumedMb}|$guestCount|$status"
    for (p in room.participants) {
        try {
            p.session.send(Frame.Text(payload))
        } catch (_: Exception) {
            room.participants.remove(p)
        }
    }
}

suspend fun broadcastRoomRoster(room: SponsoredRoom) {
    val serialized = room.uidToName.entries.joinToString(";") { (uid, name) ->
        "$uid=${name.replace(";", " ").replace("=", "-")}"
    }
    val payload = "ROSTER:$serialized"
    for (p in room.participants) {
        try {
            p.session.send(Frame.Text(payload))
        } catch (_: Exception) {
            room.participants.remove(p)
        }
    }
}

// PHASE 2 PUSH 2 & 3: LIVE ROOM MODERATION & CAP SYNC (LOCKED | RAISED_HAND_UIDS | MAX_DATA_CAP_MB)
suspend fun broadcastModerationState(room: SponsoredRoom) {
    val hands = room.raisedHandUids.joinToString(",")
    val payload = "MOD_STATE:${room.isLocked}|$hands|${room.maxDataCapMb}"
    for (p in room.participants) {
        try {
            p.session.send(Frame.Text(payload))
        } catch (_: Exception) {
            room.participants.remove(p)
        }
    }
}

// LIVE FLOATING EMOJI REACTIONS BROADCAST
suspend fun broadcastRoomReaction(room: SponsoredRoom, emoji: String, senderName: String) {
    val safeEmoji = sanitizePipeField(emoji, 8)
    val safeSender = sanitizePipeField(senderName, 28)
    if (safeEmoji.isBlank()) return
    val payload = "REACTION:$safeEmoji|$safeSender"
    for (p in room.participants) {
        try {
            p.session.send(Frame.Text(payload))
        } catch (_: Exception) {
            room.participants.remove(p)
        }
    }
}

suspend fun broadcastRoomChat(room: SponsoredRoom, msg: RoomChatMessage) {
    room.chatLog.add(msg)
    if (room.chatLog.size > 200) {
        runCatching { room.chatLog.removeAt(0) }
    }
    val frameText = "CHAT_MSG:${msg.timestamp}|${msg.role}|${msg.sender}|${msg.text}"
    for (p in room.participants) {
        try {
            p.session.send(Frame.Text(frameText))
        } catch (_: Exception) {
            room.participants.remove(p)
        }
    }
}

suspend fun enforceRoomCutoff(room: SponsoredRoom, reason: String): String {
    val shouldArchive = synchronized(room) {
        room.isActive = false
        if (room.archived) {
            false
        } else {
            room.archived = true
            if (!room.isQuickRoom && room.archiveId.isBlank()) {
                room.archiveId = "ARC-${System.currentTimeMillis()}-${Random.nextInt(100, 999)}"
            }
            !room.isQuickRoom
        }
    }

    val account = if (!room.isQuickRoom && room.hostEmail.isNotBlank()) hostAccounts[room.hostEmail] else null
    if (account != null) {
        synchronized(account) {
            if (account.activeRoomCode == room.code) {
                account.activeRoomCode = null
            }
        }
        persistAccount(account)
    }

    if (shouldArchive && account != null) {
        val endedAtStr = nowCat("yyyy-MM-dd HH:mm")
        val durationSec = ((System.currentTimeMillis() - room.startedAtMs) / 1000L).coerceAtLeast(1L)
        val estimatedCostUsd = if (room.billingMode == "SPONSORED") {
            (room.totalConsumedMb / 1024.0) * globalTariffPerGbUsd
        } else {
            0.0
        }
        room.chatLog.add(
            RoomChatMessage(
                timestamp = nowCat("HH:mm"),
                role = "SYSTEM",
                sender = "MAINFRAME",
                text = "SESSION ARCHIVED • ${reason.replace("_", " ")}"
            )
        )
        val deduplicatedAttendees = mergeDeduplicatedAttendees(room.attendeeNames.toList(), emptyList())
        val archive = SessionArchiveRecord(
            id = room.archiveId,
            title = room.title,
            roomCode = room.code,
            roomMode = room.roomMode,
            billingMode = room.billingMode,
            startedAt = room.startedAtStr,
            endedAt = endedAtStr,
            durationSeconds = durationSec,
            peakGuests = room.peakGuests,
            consumedMb = room.totalConsumedMb,
            estimatedCostUsd = estimatedCostUsd,
            terminationReason = reason.replace("_", " "),
            chatTranscript = room.chatLog.toList(),
            attendees = deduplicatedAttendees,
            executiveSummary = "",
            dialogueTranscript = "",
            transcriptStatus = "NONE"
        )
        account.archivedSessions.add(0, archive)
        while (account.archivedSessions.size > 100) {
            account.archivedSessions.removeAt(account.archivedSessions.size - 1)
        }
        persistSessionArchive(account.email, archive)
    }

    for (p in room.participants) {
        try {
            p.session.send(Frame.Text("CUTOFF:$reason"))
        } catch (_: Exception) {
            room.participants.remove(p)
        }
    }
    if (room.isQuickRoom) {
        activeRooms.remove(room.code)
    }
    if (account != null) {
        pushStateToOrganization(account, "ROOM ${room.code} ARCHIVED: ${reason.replace("_", " ")}")
    }
    return room.archiveId
}

suspend fun processReportedDataUsage(room: SponsoredRoom, deltaMb: Double) {
    if (!room.isActive || deltaMb <= 0.0) return

    // STANDARD MODE (ZOOM-STYLE): TRACK TRAFFIC TELEMETRY ONLY — ZERO SHIELD DEDUCTION & ZERO CUTOFF
    if (room.billingMode == "STANDARD" || room.isQuickRoom) {
        synchronized(room) {
            room.totalConsumedMb += deltaMb
        }
        broadcastRoomSync(room)
        return
    }

    val account = hostAccounts[room.hostEmail] ?: return

    var depletedNow = false
    var capReachedNow = false
    var remainingNow = 0.0
    synchronized(account) {
        account.dataPoolMb = (account.dataPoolMb - deltaMb).coerceAtLeast(0.0)
        room.totalConsumedMb += deltaMb
        remainingNow = account.dataPoolMb
        if (remainingNow <= 0.0) {
            depletedNow = true
        } else if (room.maxDataCapMb > 0.0 && room.totalConsumedMb >= room.maxDataCapMb) {
            capReachedNow = true
        }
    }

    when {
        depletedNow -> {
            broadcastRoomSync(room)
            enforceRoomCutoff(room, "HOST_DATA_SHIELD_DEPLETED")
        }
        capReachedNow -> {
            broadcastRoomSync(room)
            enforceRoomCutoff(room, "ROOM_DATA_CAP_REACHED")
        }
        else -> {
            val now = System.currentTimeMillis()
            if (now - lastUsageDiskSaveMs > 10_000L) {
                lastUsageDiskSaveMs = now
                persistAccount(account)
            }
            broadcastRoomSync(room)
            pushStateToOrganization(
                account,
                "ROOM ${room.code} LIVE • ${String.format(Locale.US, "%.2f", remainingNow)} MB SHIELD LEFT"
            )
        }
    }
}

fun replaceArchiveInMemory(account: HostAccount, updated: SessionArchiveRecord) {
    synchronized(account) {
        val idx = account.archivedSessions.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            account.archivedSessions[idx] = updated
        }
    }
}

fun main() {
    initializeMainframeStorage()

    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val jwtSecret = System.getenv("JWT_SECRET") ?: "fellowship-trillion-dollar-secret-key-2026"
    val jwtIssuer = "fellowship-mother-mainframe"
    val jwtAudience = "fellowship-users"

    val jwtVerifier = JWT.require(Algorithm.HMAC256(jwtSecret))
        .withAudience(jwtAudience)
        .withIssuer(jwtIssuer)
        .build()

    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        install(ContentNegotiation) {
            json(Json {
                prettyPrint = true
                ignoreUnknownKeys = true
                encodeDefaults = true
            })
        }
        install(WebSockets) {
            pingPeriod = 15.seconds
            timeout = 30.seconds
            maxFrameSize = Long.MAX_VALUE
            masking = false
        }
        install(Authentication) {
            jwt("auth-jwt") {
                verifier(jwtVerifier)
                validate { credential ->
                    val email = credential.payload.getClaim("email").asString()
                    if (!email.isNullOrBlank() && hostAccounts.containsKey(email)) {
                        JWTPrincipal(credential.payload)
                    } else null
                }
            }
            basic("auth-admin") {
                realm = "Fellowship Mother Command House"
                validate { credentials ->
                    if (ADMIN_PASSWORD.isBlank()) {
                        null
                    } else {
                        val userOk = MessageDigest.isEqual(
                            credentials.name.toByteArray(Charsets.UTF_8),
                            ADMIN_USERNAME.toByteArray(Charsets.UTF_8)
                        )
                        val passOk = MessageDigest.isEqual(
                            credentials.password.toByteArray(Charsets.UTF_8),
                            ADMIN_PASSWORD.toByteArray(Charsets.UTF_8)
                        )
                        if (userOk && passOk) UserIdPrincipal(credentials.name) else null
                    }
                }
            }
        }

        routing {
            // HEALTH CHECK FOR CLOUD DEPLOYMENT (RENDER / RAILWAY)
            get("/health") {
                call.respond(HttpStatusCode.OK, MessageResponse("FELLOWSHIP MOTHER MAINFRAME ONLINE"))
            }

            // 1. DIRECT UNVERIFIED /register LOCKED DOWN TO PREVENT FAKE-EMAIL SIGNUPS
            post("/register") {
                call.respond(
                    HttpStatusCode.BadRequest,
                    MessageResponse("EMAIL VERIFICATION REQUIRED. PLEASE UPDATE THE APP AND VERIFY YOUR 6-DIGIT EMAIL CODE.")
                )
            }

            // 1A. VERIFIED ORGANIZATION REGISTRATION — STEP 1: VALIDATE & SEND 6-DIGIT BREVO OTP
            post("/api/auth/register/request-code") {
                val ip = call.clientIpAddress()
                val ipWait = SlidingWindowRateLimiter.checkAndRecord("reg-req-ip:$ip", 6, 3_600_000L)
                if (ipWait > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, ipWait.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("TOO MANY REGISTRATION REQUESTS. WAIT ${ipWait}S AND RETRY.")
                    )
                    return@post
                }

                val req = call.receive<RegisterRequest>()
                val email = req.email.trim().lowercase(Locale.US)
                val company = sanitizePipeField(req.companyName, 60).uppercase(Locale.US)
                val password = req.password.trim()

                if (company.length < 2) {
                    call.respond(HttpStatusCode.BadRequest, MessageResponse("ENTER YOUR ORGANIZATION / TEAM NAME (2+ CHARS)."))
                    return@post
                }
                if (!isValidEmailAddress(email)) {
                    call.respond(HttpStatusCode.BadRequest, MessageResponse("ENTER A REAL, VALID EMAIL ADDRESS."))
                    return@post
                }
                if (password.length < 4) {
                    call.respond(HttpStatusCode.BadRequest, MessageResponse("PASSPHRASE MUST BE AT LEAST 4 CHARACTERS."))
                    return@post
                }
                if (hostAccounts.containsKey(email)) {
                    call.respond(HttpStatusCode.Conflict, MessageResponse("ORGANIZATION EMAIL ALREADY REGISTERED. SIGN IN OR RESET PASSPHRASE."))
                    return@post
                }

                val emailWait = SlidingWindowRateLimiter.checkAndRecord("reg-req-email:$email", 3, 900_000L)
                if (emailWait > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, emailWait.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("VERIFICATION CODE ALREADY SENT. WAIT ${emailWait}S BEFORE REQUESTING ANOTHER.")
                    )
                    return@post
                }

                val hashedPassword = withContext(Dispatchers.Default) { PasswordHasher.hash(password) }
                val otpCode = issueRegistrationOtp(company, email, hashedPassword)
                val (sent, errMsg) = BrevoEmailGateway.sendRegistrationVerificationOtp(
                    toEmail = email,
                    companyName = company,
                    otpCode = otpCode
                )

                if (sent) {
                    call.respond(
                        HttpStatusCode.OK,
                        MessageResponse("6-DIGIT VERIFICATION CODE SENT TO $email (VALID 15 MIN).")
                    )
                } else {
                    pendingRegistrationOtps.remove(email)
                    call.respond(
                        HttpStatusCode.BadGateway,
                        MessageResponse("EMAIL VERIFICATION UNAVAILABLE ($errMsg). CHECK ADDRESS OR TRY AGAIN.")
                    )
                }
            }

            // 1B. VERIFIED ORGANIZATION REGISTRATION — STEP 2: VERIFY 6-DIGIT OTP & CREATE ACCOUNT
            post("/api/auth/register/verify") {
                val ip = call.clientIpAddress()
                val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("reg-ver-ip:$ip", 12, 900_000L)
                if (retryAfterSec > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("TOO MANY VERIFICATION ATTEMPTS. WAIT ${retryAfterSec}S.")
                    )
                    return@post
                }

                val req = call.receive<VerifyRegistrationRequest>()
                val email = req.email.trim().lowercase(Locale.US)
                val code = req.code.trim()

                if (!isValidEmailAddress(email) || code.length != 6 || !code.all { it.isDigit() }) {
                    call.respond(HttpStatusCode.BadRequest, MessageResponse("VALID EMAIL AND 6-DIGIT CODE REQUIRED."))
                    return@post
                }
                if (hostAccounts.containsKey(email)) {
                    pendingRegistrationOtps.remove(email)
                    call.respond(HttpStatusCode.Conflict, MessageResponse("ORGANIZATION ALREADY REGISTERED."))
                    return@post
                }

                val (ok, msg, pending) = verifyAndConsumeRegistrationOtp(email, code)
                if (!ok || pending == null) {
                    call.respond(HttpStatusCode.Unauthorized, MessageResponse(msg))
                    return@post
                }

                val newAcc = HostAccount(
                    email = pending.email,
                    companyName = pending.companyName,
                    password = pending.passwordHash,
                    liquidityUsd = STARTING_LIQUIDITY_USD,
                    dataPoolMb = STARTING_POOL_MB
                )
                val existing = hostAccounts.putIfAbsent(pending.email, newAcc)
                if (existing != null) {
                    call.respond(HttpStatusCode.Conflict, MessageResponse("ORGANIZATION ALREADY REGISTERED."))
                    return@post
                }

                persistAccount(newAcc)
                call.respond(
                    HttpStatusCode.OK,
                    MessageResponse("EMAIL VERIFIED • ORGANIZATION REGISTERED: ${pending.companyName}")
                )
            }

            // 2. MULTI-TENANT HOST AUTHENTICATION (UNTOUCHED — host@fellowship.com & ALL EXISTING ORGS LOG IN DIRECTLY)
            post("/login") {
                val ip = call.clientIpAddress()
                val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("login:$ip", 10, 900_000L)
                if (retryAfterSec > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("TOO MANY LOGIN ATTEMPTS. WAIT ${retryAfterSec}S AND RETRY.")
                    )
                    return@post
                }

                val credentials = call.receive<LoginRequest>()
                val email = credentials.email.trim().lowercase(Locale.US)
                val account = hostAccounts[email]
                val passwordValid = if (account != null) {
                    withContext(Dispatchers.Default) {
                        PasswordHasher.verify(credentials.password, account.password)
                    }
                } else {
                    false
                }

                if (account != null && passwordValid) {
                    if (!PasswordHasher.isHashed(account.password)) {
                        val upgradedHash = withContext(Dispatchers.Default) {
                            PasswordHasher.hash(credentials.password)
                        }
                        synchronized(account) {
                            account.password = upgradedHash
                        }
                        persistAccount(account)
                    }

                    val token = JWT.create()
                        .withAudience(jwtAudience)
                        .withIssuer(jwtIssuer)
                        .withClaim("email", account.email)
                        .withExpiresAt(Date(System.currentTimeMillis() + 86_400_000L * 30))
                        .sign(Algorithm.HMAC256(jwtSecret))
                    call.respond(HttpStatusCode.OK, LoginResponse(token = token, message = "CLEARANCE GRANTED"))
                } else {
                    call.respond(HttpStatusCode.Unauthorized, MessageResponse("INVALID CREDENTIALS"))
                }
            }

            // 2B. SELF-SERVICE PASSWORD RECOVERY (BREVO HTTPS OTP + RATE LIMITING)
            post("/api/auth/forgot-password") {
                val ip = call.clientIpAddress()
                val ipWait = SlidingWindowRateLimiter.checkAndRecord("forgot-ip:$ip", 5, 900_000L)
                if (ipWait > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, ipWait.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("TOO MANY RESET REQUESTS. WAIT ${ipWait}S AND RETRY.")
                    )
                    return@post
                }

                val req = call.receive<ForgotPasswordRequest>()
                val email = req.email.trim().lowercase(Locale.US)
                if (!isValidEmailAddress(email)) {
                    call.respond(HttpStatusCode.BadRequest, MessageResponse("ENTER A VALID ORGANIZATION EMAIL."))
                    return@post
                }

                val emailWait = SlidingWindowRateLimiter.checkAndRecord("forgot-email:$email", 3, 900_000L)
                if (emailWait > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, emailWait.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("RESET CODE ALREADY SENT. WAIT ${emailWait}S BEFORE REQUESTING ANOTHER.")
                    )
                    return@post
                }

                val account = hostAccounts[email]
                if (account == null) {
                    call.respond(
                        HttpStatusCode.OK,
                        MessageResponse("IF THAT ORGANIZATION EMAIL IS REGISTERED, A 6-DIGIT CODE HAS BEEN SENT.")
                    )
                    return@post
                }

                val otpCode = issuePasswordResetOtp(email)
                val (sent, errMsg) = BrevoEmailGateway.sendPasswordResetOtp(
                    toEmail = account.email,
                    companyName = account.companyName,
                    otpCode = otpCode
                )

                if (sent) {
                    call.respond(
                        HttpStatusCode.OK,
                        MessageResponse("6-DIGIT RESET CODE SENT TO $email (VALID 15 MIN).")
                    )
                } else {
                    call.respond(
                        HttpStatusCode.BadGateway,
                        MessageResponse("EMAIL DELIVERY UNAVAILABLE ($errMsg). CONTACT $SUPPORT_EMAIL FOR A MANUAL RESET CODE.")
                    )
                }
            }

            post("/api/auth/reset-password") {
                val ip = call.clientIpAddress()
                val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("reset-ip:$ip", 10, 900_000L)
                if (retryAfterSec > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("TOO MANY RESET ATTEMPTS. WAIT ${retryAfterSec}S.")
                    )
                    return@post
                }

                val req = call.receive<ResetPasswordRequest>()
                val email = req.email.trim().lowercase(Locale.US)
                val code = req.code.trim()
                val newPassword = req.newPassword.trim()

                if (!isValidEmailAddress(email) || code.length != 6 || newPassword.length < 4) {
                    call.respond(
                        HttpStatusCode.BadRequest,
                        MessageResponse("VALID EMAIL, 6-DIGIT CODE, AND 4+ CHAR NEW PASSPHRASE REQUIRED.")
                    )
                    return@post
                }

                val account = hostAccounts[email]
                if (account == null) {
                    call.respond(HttpStatusCode.Unauthorized, MessageResponse("INVALID EMAIL OR RESET CODE."))
                    return@post
                }

                val (ok, msg) = verifyAndConsumeResetOtp(email, code)
                if (!ok) {
                    call.respond(HttpStatusCode.Unauthorized, MessageResponse(msg))
                    return@post
                }

                val newHash = withContext(Dispatchers.Default) { PasswordHasher.hash(newPassword) }
                synchronized(account) {
                    account.password = newHash
                }
                persistAccount(account)
                pushStateToOrganization(account, "ORGANIZATION PASSPHRASE UPDATED VIA RECOVERY")
                call.respond(HttpStatusCode.OK, MessageResponse("PASSPHRASE RESET SUCCESSFUL. YOU MAY NOW LOG IN."))
            }

            // 2C. PUBLIC INSTANT ZOOM-STYLE MEETING (1-TAP FREE HOSTING, NO ACCOUNT REQUIRED, OWN DATA)
            post("/api/rooms/quick-create") {
                val ip = call.clientIpAddress()
                val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("quick-create:$ip", 8, 900_000L)
                if (retryAfterSec > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        MessageResponse("TOO MANY INSTANT MEETINGS CREATED. WAIT ${retryAfterSec}S.")
                    )
                    return@post
                }

                val req = runCatching { call.receive<QuickCreateRoomRequest>() }.getOrDefault(QuickCreateRoomRequest())
                val cleanHost = sanitizePipeField(req.hostName, 32)
                if (cleanHost.length < 2) {
                    call.respond(HttpStatusCode.BadRequest, MessageResponse("ENTER YOUR NAME (2+ CHARS) TO HOST."))
                    return@post
                }

                val room = openQuickStandardRoom(
                    hostName = cleanHost,
                    title = req.title,
                    roomMode = req.roomMode
                )
                call.respond(
                    HttpStatusCode.OK,
                    CreateRoomResponse(
                        roomCode = room.code,
                        channelName = room.channelName,
                        agoraToken = room.agoraToken,
                        hostDataPoolMb = 0.0,
                        tokenMode = if (isAutoTokenMintingEnabled()) "AUTO_MINTED" else "FALLBACK_TEMP",
                        title = room.title,
                        roomMode = room.roomMode,
                        billingMode = "STANDARD",
                        hostSecret = room.hostSecret
                    )
                )
            }

            post("/api/rooms/quick-close") {
                val req = call.receive<QuickCloseRoomRequest>()
                val room = activeRooms[req.roomCode.trim()]
                if (room != null && room.isActive && room.isQuickRoom &&
                    req.hostSecret.isNotBlank() &&
                    MessageDigest.isEqual(
                        req.hostSecret.toByteArray(Charsets.UTF_8),
                        room.hostSecret.toByteArray(Charsets.UTF_8)
                    )
                ) {
                    enforceRoomCutoff(room, "HOST_TERMINATED_SESSION")
                }
                call.respond(HttpStatusCode.OK, CloseRoomResponse(message = "INSTANT MEETING ENDED"))
            }

            // 3. ISOLATED PER-ORGANIZATION HOST ENDPOINTS
            authenticate("auth-jwt") {
                fun ApplicationCall.currentHost(): HostAccount? {
                    val email = principal<JWTPrincipal>()?.payload?.getClaim("email")?.asString()
                    return email?.let { hostAccounts[it] }
                }

                get("/balance") {
                    val account = call.currentHost() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                    val liveFormatted = synchronized(account) {
                        String.format(Locale.US, "%,.2f", account.liquidityUsd)
                    }
                    call.respond(HttpStatusCode.OK, BalanceResponse(balance = liveFormatted))
                }

                get("/api/host/state") {
                    val account = call.currentHost() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                    call.respond(HttpStatusCode.OK, buildHostStateResponse(account))
                }

                // GOOGLE PLAY MANDATORY COMPLIANCE: IN-APP PERMANENT HOST ACCOUNT & DATA DELETION
                post("/api/host/delete-account") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val ip = call.clientIpAddress()
                    val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("del-app:$ip", 5, 900_000L)
                    if (retryAfterSec > 0L) {
                        call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                        call.respond(
                            HttpStatusCode.TooManyRequests,
                            MessageResponse("TOO MANY DELETION ATTEMPTS. WAIT ${retryAfterSec}S.")
                        )
                        return@post
                    }

                    val req = call.receive<DeleteHostAccountRequest>()
                    val passwordValid = withContext(Dispatchers.Default) {
                        PasswordHasher.verify(req.password, account.password)
                    }
                    if (!passwordValid) {
                        call.respond(HttpStatusCode.Unauthorized, MessageResponse("INCORRECT PASSWORD — DELETION CANCELED."))
                        return@post
                    }

                    permanentlyDeleteHostAccount(account)
                    call.respond(HttpStatusCode.OK, MessageResponse("ACCOUNT & ASSOCIATED DATA PERMANENTLY DELETED."))
                }

                get("/api/archives") {
                    val account = call.currentHost() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                    call.respond(HttpStatusCode.OK, account.archivedSessions.take(50))
                }

                // MANUAL DOSSIER DELETE (STRICTLY SCOPED TO AUTHENTICATED HOST ORGANIZATION)
                post("/api/archives/delete") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = call.receive<ArchiveIdRequest>()
                    val cleanId = req.id.trim()
                    if (cleanId.isBlank()) {
                        call.respond(HttpStatusCode.BadRequest, MessageResponse("ARCHIVE ID REQUIRED."))
                        return@post
                    }

                    val removed = synchronized(account) {
                        val match = account.archivedSessions.firstOrNull { it.id == cleanId }
                        if (match != null) {
                            account.archivedSessions.remove(match)
                        }
                        match
                    }
                    removePersistedArchive(cleanId, account.email)
                    pushStateToOrganization(
                        account,
                        "DOSSIER DELETED: ${removed?.title ?: cleanId}"
                    )
                    call.respond(HttpStatusCode.OK, MessageResponse("DOSSIER PERMANENTLY DELETED"))
                }

                // AI MEETING SCRIBE: UPLOAD HOST AUDIO + SPEAKER TIMELINE -> DIALOGUE & EXECUTIVE SUMMARY
                post("/api/archives/upload-notes") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = call.receive<UploadArchiveNotesRequest>()

                    val target = synchronized(account) {
                        account.archivedSessions.firstOrNull {
                            req.archiveId.isNotBlank() && it.id == req.archiveId
                        } ?: account.archivedSessions.firstOrNull {
                            req.roomCode.isNotBlank() && it.roomCode == req.roomCode
                        }
                    }

                    if (target == null) {
                        call.respond(HttpStatusCode.NotFound, MessageResponse("ARCHIVED SESSION NOT FOUND."))
                        return@post
                    }

                    val mergedAttendees = mergeDeduplicatedAttendees(target.attendees, req.extraAttendees)

                    val processingRecord = target.copy(
                        attendees = mergedAttendees,
                        transcriptStatus = "PROCESSING"
                    )
                    replaceArchiveInMemory(account, processingRecord)
                    persistArchiveNotesUpdate(
                        archiveId = target.id,
                        hostEmail = account.email,
                        attendees = mergedAttendees,
                        executiveSummary = target.executiveSummary,
                        dialogueTranscript = target.dialogueTranscript,
                        transcriptStatus = "PROCESSING"
                    )
                    pushStateToOrganization(account, "GENERATING AI NOTES FOR ${target.title}...")

                    backgroundScope.launch {
                        val (summary, dialogue, finalStatus) = GeminiMeetingScribe.transcribeAndSummarize(
                            title = target.title,
                            companyName = account.companyName,
                            attendees = mergedAttendees,
                            speakerTimeline = req.speakerTimeline,
                            chatTranscript = target.chatTranscript,
                            audioBase64 = req.audioBase64,
                            mimeType = req.mimeType
                        )
                        val completed = processingRecord.copy(
                            executiveSummary = summary,
                            dialogueTranscript = dialogue,
                            transcriptStatus = finalStatus
                        )
                        replaceArchiveInMemory(account, completed)
                        persistArchiveNotesUpdate(
                            archiveId = target.id,
                            hostEmail = account.email,
                            attendees = mergedAttendees,
                            executiveSummary = summary,
                            dialogueTranscript = dialogue,
                            transcriptStatus = finalStatus
                        )
                        pushStateToOrganization(account, "SESSION NOTES READY: ${target.title}")
                    }

                    call.respond(HttpStatusCode.Accepted, MessageResponse("AUDIO RECEIVED • GENERATING SUMMARY & DIALOGUE"))
                }

                // BULK DATA POOL ALLOCATOR (SUPPORTS 0.5 GB UP TO 10,000 GB IN ONE ATOMIC DEBIT)
                post("/api/host/topup") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = runCatching { call.receive<TopUpPoolRequest>() }.getOrDefault(TopUpPoolRequest())
                    val gbToAdd = (req.gbToAdd * 100.0).roundToLong() / 100.0

                    if (!gbToAdd.isFinite() || gbToAdd < 0.5 || gbToAdd > 10_000.0) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            MessageResponse("ENTER BETWEEN 0.50 GB AND 10,000 GB PER ALLOCATION.")
                        )
                        return@post
                    }

                    var newLog: ServerPurchaseLog? = null
                    var totalCostUsd = 0.0
                    synchronized(account) {
                        val rateUsed = globalTariffPerGbUsd
                        totalCostUsd = (gbToAdd * rateUsed * 100.0).roundToLong() / 100.0
                        if (account.liquidityUsd >= totalCostUsd) {
                            account.liquidityUsd = ((account.liquidityUsd - totalCostUsd) * 100.0).roundToLong() / 100.0
                            account.dataPoolMb += gbToAdd * 1024.0
                            val now = nowCat("HH:mm:ss")
                            val log = ServerPurchaseLog(
                                timestamp = now,
                                gbAdded = gbToAdd,
                                costDeductedUsd = totalCostUsd,
                                remainingLiquidityUsd = account.liquidityUsd
                            )
                            account.purchaseHistory.add(0, log)
                            newLog = log
                        }
                    }

                    val confirmedLog = newLog
                    if (confirmedLog != null) {
                        persistAccountWithLog(account, confirmedLog)
                        val gbStr = String.format(Locale.US, "%.2f", gbToAdd)
                        val costStr = String.format(Locale.US, "%,.2f", totalCostUsd)
                        pushStateToOrganization(account, "POOL ALLOCATED: +$gbStr GB (-$$costStr)")
                        account.activeRoomCode?.let { code ->
                            activeRooms[code]?.let { room ->
                                broadcastRoomSync(room)
                                broadcastRoomChat(
                                    room,
                                    RoomChatMessage(
                                        timestamp = nowCat("HH:mm"),
                                        role = "SYSTEM",
                                        sender = "MAINFRAME",
                                        text = "HOST INJECTED +$gbStr GB TO DATA SHIELD"
                                    )
                                )
                            }
                        }
                        call.respond(HttpStatusCode.OK, buildHostStateResponse(account))
                    } else {
                        val gbStr = String.format(Locale.US, "%.2f", gbToAdd)
                        val costStr = String.format(Locale.US, "%,.2f", totalCostUsd)
                        call.respond(
                            HttpStatusCode.PaymentRequired,
                            MessageResponse("INSUFFICIENT VAULT LIQUIDITY: $gbStr GB REQUIRES $$costStr USD.")
                        )
                    }
                }

                // SCHEDULE ENGINE: CREATE A RESERVED 6-DIGIT MEETING (SUPPORTS STANDARD FREE OR SPONSORED SHIELD)
                post("/api/schedules/create") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = call.receive<CreateScheduleRequest>()
                    val cleanTitle = sanitizePipeField(req.title, 60)
                    val cleanWhen = sanitizePipeField(req.scheduledFor, 48)
                    if (cleanTitle.isBlank() || cleanWhen.isBlank()) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            ScheduleActionResponse(success = false, message = "ENTER MEETING TITLE AND DATE/TIME.")
                        )
                        return@post
                    }

                    val reservedCode = generateUniqueRoomCode()
                    val record = ScheduledSessionRecord(
                        id = "SCH-${System.currentTimeMillis()}-${Random.nextInt(100, 999)}",
                        title = cleanTitle.uppercase(Locale.US),
                        scheduledFor = cleanWhen,
                        scheduledAtEpochMs = req.scheduledAtEpochMs.coerceAtLeast(0L),
                        roomCode = reservedCode,
                        roomMode = normalizeRoomMode(req.roomMode),
                        billingMode = normalizeBillingMode(req.billingMode),
                        status = "UPCOMING",
                        createdAt = nowCat("yyyy-MM-dd HH:mm:ss")
                    )
                    account.scheduledSessions.add(0, record)
                    sortSchedulesChronologically(account)
                    persistScheduledSession(account.email, record)
                    pushStateToOrganization(account, "SCHEDULED (${record.billingMode}): ${record.title} (CODE ${record.roomCode})")

                    call.respond(
                        HttpStatusCode.OK,
                        ScheduleActionResponse(
                            success = true,
                            session = record,
                            message = "RESERVED CODE ${record.roomCode} FOR ${record.scheduledFor}"
                        )
                    )
                }

                // SCHEDULE ENGINE: LAUNCH A SCHEDULED MEETING USING ITS EXACT RESERVED 6-DIGIT CODE
                post("/api/schedules/launch") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = call.receive<ScheduleIdRequest>()
                    val sched = account.scheduledSessions.firstOrNull { it.id == req.id }
                    if (sched == null) {
                        call.respond(HttpStatusCode.NotFound, MessageResponse("SCHEDULED SESSION NOT FOUND."))
                        return@post
                    }

                    val cleanBilling = normalizeBillingMode(sched.billingMode)
                    val poolAvailable = synchronized(account) { account.dataPoolMb }
                    if (cleanBilling == "SPONSORED" && poolAvailable <= 0.0) {
                        call.respond(
                            HttpStatusCode.PaymentRequired,
                            MessageResponse("HOST DATA SHIELD DEPLETED. ALLOCATE DATA POOL OR SWITCH TO STANDARD MODE.")
                        )
                        return@post
                    }

                    account.scheduledSessions.remove(sched)
                    removePersistedSchedule(sched.id)

                    val room = openLiveRoomForHost(
                        account = account,
                        requestedCode = sched.roomCode,
                        title = sched.title,
                        roomMode = sched.roomMode,
                        billingMode = cleanBilling
                    )
                    call.respond(
                        HttpStatusCode.OK,
                        CreateRoomResponse(
                            roomCode = room.code,
                            channelName = room.channelName,
                            agoraToken = room.agoraToken,
                            hostDataPoolMb = poolAvailable,
                            tokenMode = if (isAutoTokenMintingEnabled()) "AUTO_MINTED" else "FALLBACK_TEMP",
                            title = room.title,
                            roomMode = room.roomMode,
                            billingMode = room.billingMode
                        )
                    )
                }

                // SCHEDULE ENGINE: CANCEL AN UPCOMING SCHEDULE
                post("/api/schedules/cancel") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = call.receive<ScheduleIdRequest>()
                    val sched = account.scheduledSessions.firstOrNull { it.id == req.id }
                    if (sched != null) {
                        account.scheduledSessions.remove(sched)
                        removePersistedSchedule(sched.id)
                        pushStateToOrganization(account, "SCHEDULE CANCELED: ${sched.title}")
                    }
                    call.respond(HttpStatusCode.OK, MessageResponse("SCHEDULE CANCELED"))
                }

                // PILLAR 4: INITIATE PAYNOW DEPOSIT (WEB CHECKOUT OR ECOCASH / ONEMONEY EXPRESS)
                post("/api/payments/paynow/initiate") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    if (!isPaynowConfigured()) {
                        call.respond(
                            HttpStatusCode.ServiceUnavailable,
                            PaynowInitiateResponse(
                                success = false,
                                message = "PAYNOW GATEWAY NOT CONFIGURED ON SERVER YET."
                            )
                        )
                        return@post
                    }

                    val req = call.receive<PaynowInitiateRequest>()
                    if (req.amountUsd < 1.0 || req.amountUsd > 100_000.0) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            PaynowInitiateResponse(
                                success = false,
                                message = "ENTER AN AMOUNT BETWEEN $1.00 AND $100,000.00 USD."
                            )
                        )
                        return@post
                    }

                    val method = req.method.trim().lowercase(Locale.US).ifBlank { "web" }
                    val cleanPhone = req.phone.trim()
                    if ((method == "ecocash" || method == "onemoney") && cleanPhone.length < 9) {
                        call.respond(
                            HttpStatusCode.BadRequest,
                            PaynowInitiateResponse(
                                success = false,
                                message = "VALID MOBILE NUMBER REQUIRED (E.G. 0771234567)."
                            )
                        )
                        return@post
                    }

                    val reference = "FLW-${System.currentTimeMillis()}-${Random.nextInt(1000, 9999)}"
                    val authEmail = PAYNOW_TEST_EMAIL.ifBlank { account.email }

                    try {
                        val (ok, resMap) = PaynowGateway.initiate(
                            reference = reference,
                            amountUsd = req.amountUsd,
                            authEmail = authEmail,
                            method = method,
                            phone = cleanPhone,
                            companyName = account.companyName
                        )
                        if (!ok) {
                            call.respond(
                                HttpStatusCode.BadGateway,
                                PaynowInitiateResponse(
                                    success = false,
                                    message = resMap["error"] ?: "PAYNOW INITIALIZATION FAILED."
                                )
                            )
                            return@post
                        }

                        val browserUrl = resMap["browserurl"].orEmpty()
                        val pollUrl = resMap["pollurl"].orEmpty()
                        val instructions = resMap["instructions"].orEmpty()
                        val now = nowCat("yyyy-MM-dd HH:mm:ss")

                        val txRecord = PaynowTransactionRecord(
                            reference = reference,
                            hostEmail = account.email,
                            amountUsd = req.amountUsd,
                            method = method.uppercase(Locale.US),
                            pollUrl = pollUrl,
                            status = "PENDING",
                            credited = false,
                            createdAt = now
                        )
                        paymentTransactions[reference] = txRecord
                        persistPaynowTransaction(txRecord)

                        call.respond(
                            HttpStatusCode.OK,
                            PaynowInitiateResponse(
                                success = true,
                                reference = reference,
                                redirectUrl = browserUrl,
                                pollUrl = pollUrl,
                                instructions = instructions,
                                message = if (browserUrl.isNotBlank()) {
                                    "PAYNOW CHECKOUT READY"
                                } else {
                                    "CHECK YOUR PHONE FOR MOBILE MONEY PIN PROMPT"
                                }
                            )
                        )
                    } catch (e: Exception) {
                        call.respond(
                            HttpStatusCode.BadGateway,
                            PaynowInitiateResponse(
                                success = false,
                                message = "PAYNOW CONNECTION ERROR: ${e.message}"
                            )
                        )
                    }
                }

                // PILLAR 4: MANUAL / AUTO POLL FALLBACK (CREDITS ATOMICALLY IF CALLBACK MISSED COLD START)
                get("/api/payments/paynow/status/{reference}") {
                    val account = call.currentHost() ?: return@get call.respond(HttpStatusCode.Unauthorized)
                    val ref = call.parameters["reference"].orEmpty()
                    val existing = paymentTransactions[ref]

                    if (existing == null || existing.hostEmail != account.email) {
                        call.respond(HttpStatusCode.NotFound, MessageResponse("TRANSACTION NOT FOUND"))
                        return@get
                    }

                    if (!existing.credited && existing.pollUrl.isNotBlank() && isPaynowConfigured()) {
                        runCatching {
                            val (ok, pollMap) = PaynowGateway.poll(existing.pollUrl)
                            if (ok) {
                                applyPaynowSettlement(
                                    reference = ref,
                                    paynowRef = pollMap["paynowreference"].orEmpty(),
                                    reportedStatus = pollMap["status"].orEmpty(),
                                    reportedAmount = pollMap["amount"]?.toDoubleOrNull()
                                )
                            }
                        }
                    }

                    val updated = paymentTransactions[ref] ?: existing
                    val currentLiq = synchronized(account) { account.liquidityUsd }
                    call.respond(
                        HttpStatusCode.OK,
                        PaynowStatusResponse(
                            reference = updated.reference,
                            status = updated.status,
                            credited = updated.credited,
                            amountUsd = updated.amountUsd,
                            liquidityUsd = currentLiq,
                            message = if (updated.credited) {
                                "DEPOSIT CONFIRMED • +$${String.format(Locale.US, "%,.2f", updated.amountUsd)} CREDITED"
                            } else {
                                "PAYMENT STATUS: ${updated.status}"
                            }
                        )
                    )
                }

                // DUAL-MODE ROOM CREATOR: STANDARD (FREE / OWN DATA) OR SPONSORED (HOST DATA SHIELD)
                post("/api/rooms/create") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = runCatching { call.receive<CreateRoomRequest>() }.getOrDefault(CreateRoomRequest())
                    val cleanBilling = normalizeBillingMode(req.billingMode)
                    val poolAvailable = synchronized(account) { account.dataPoolMb }

                    if (cleanBilling == "SPONSORED" && poolAvailable <= 0.0) {
                        call.respond(
                            HttpStatusCode.PaymentRequired,
                            MessageResponse("HOST DATA SHIELD DEPLETED. ALLOCATE DATA POOL OR SWITCH TO STANDARD MODE.")
                        )
                        return@post
                    }

                    val room = openLiveRoomForHost(
                        account = account,
                        requestedCode = null,
                        title = req.title.ifBlank { "${account.companyName} LIVE COMMS" },
                        roomMode = req.roomMode,
                        billingMode = cleanBilling,
                        maxDataCapMb = req.maxDataCapMb
                    )
                    call.respond(
                        HttpStatusCode.OK,
                        CreateRoomResponse(
                            roomCode = room.code,
                            channelName = room.channelName,
                            agoraToken = room.agoraToken,
                            hostDataPoolMb = poolAvailable,
                            tokenMode = if (isAutoTokenMintingEnabled()) "AUTO_MINTED" else "FALLBACK_TEMP",
                            title = room.title,
                            roomMode = room.roomMode,
                            billingMode = room.billingMode
                        )
                    )
                }

                post("/api/rooms/close") {
                    val account = call.currentHost() ?: return@post call.respond(HttpStatusCode.Unauthorized)
                    val req = call.receive<CloseRoomRequest>()
                    val room = activeRooms[req.roomCode]
                    var closedArchiveId = room?.archiveId.orEmpty()
                    if (room != null && room.isActive && !room.isQuickRoom && room.hostEmail == account.email) {
                        closedArchiveId = enforceRoomCutoff(room, "HOST_TERMINATED_SESSION")
                    }
                    call.respond(
                        HttpStatusCode.OK,
                        CloseRoomResponse(
                            message = "ROOM CLOSED & ARCHIVED",
                            archiveId = closedArchiveId
                        )
                    )
                }
            }

// ============================================================
// === END OF Main.kt — BATCH 2 OF 3 (KEEP BATCH 3 AS-IS)   ===
// ============================================================
// ============================================================
// === START OF Main.kt — BATCH 3 OF 3 (PASTE BELOW B2)     ===
// ============================================================

            // GOOGLE PLAY MANDATORY COMPLIANCE: PUBLIC PRIVACY POLICY PAGE (ALIGNED WITH DATA SAFETY FORM)
            get("/privacy") {
                val html = """
                    <!DOCTYPE html>
                    <html lang="en">
                    <head>
                        <meta charset="UTF-8" />
                        <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                        <title>Fellowship • Privacy Policy</title>
                        <style>
                            body { background: #04060A; color: #FFFFFF; font-family: Arial, sans-serif; margin: 0; padding: 28px 16px; line-height: 1.65; }
                            .wrap { max-width: 780px; margin: 0 auto; background: #0A0F1A; border: 1.5px solid #00F0FF; border-radius: 24px; padding: 32px; box-shadow: 0 0 36px rgba(0, 240, 255, 0.14); }
                            h1 { color: #00F0FF; font-size: 20px; letter-spacing: 3px; margin: 0 0 6px 0; }
                            .sub { color: #00E676; font-size: 11px; letter-spacing: 2px; font-weight: bold; margin-bottom: 24px; }
                            h2 { color: #00F0FF; font-size: 13px; letter-spacing: 2px; margin-top: 24px; margin-bottom: 8px; border-bottom: 1px solid rgba(255,255,255,0.08); padding-bottom: 6px; }
                            p, li { color: #C5D1E0; font-size: 13px; }
                            ul { padding-left: 20px; }
                            a { color: #00E676; text-decoration: none; font-weight: bold; }
                            .box { background: #04060A; border: 1px solid rgba(0,230,118,0.4); border-radius: 14px; padding: 14px 16px; margin-top: 18px; }
                        </style>
                    </head>
                    <body>
                        <div class="wrap">
                            <h1>FELLOWSHIP PRIVACY POLICY</h1>
                            <div class="sub">PACKAGE: zw.co.fellowship.app  •  EFFECTIVE: DECEMBER 2026</div>

                            <p>Fellowship provides real-time audio and video conferencing in two optional modes: <b>Standard Mode</b> (participants connect using their own internet or mobile data) and <b>Host-Sponsored Mode</b> (organizations manage and meter dedicated room bandwidth shields). This Privacy Policy explains what data we collect, why we collect it, which service providers process it on our behalf, and how you can permanently delete your account and data.</p>

                            <h2>1. INFORMATION WE COLLECT</h2>
                            <ul>
                                <li><b>Host Account Details:</b> Organization name, email address, and a salted PBKDF2-HMAC-SHA256 cryptographic hash of your password (we never store plaintext passwords).</li>
                                <li><b>Instant Host &amp; Guest Session Details:</b> Instant hosts and guests do not need to create accounts. They enter a chosen display name and a 6-digit access code to host or join a live room.</li>
                                <li><b>Camera, Microphone &amp; Bluetooth Audio:</b> Accessed strictly during active audio/video rooms with your explicit device permission. Live video and audio streams are transmitted ephemerally and never recorded unless optional AI Scribe is enabled by a registered Host.</li>
                                <li><b>In-Room Chat, Reactions &amp; Session Metadata:</b> Room titles, attendee display names, in-room text messages, session duration, and data usage telemetry saved to a registered Host's session archive. Instant Quick Rooms are cleared from memory when the session ends.</li>
                                <li><b>Optional AI Scribe Audio:</b> Only when a registered Host explicitly turns on <b>AI Scribe</b> during a live session (indicated by a visible live recording badge to all participants), mixed session audio is uploaded once the call ends to generate an executive summary and verbatim transcript, after which the temporary audio file is immediately deleted.</li>
                                <li><b>Voluntary Payments:</b> When a Host tops up Vault Liquidity via Paynow Zimbabwe, we record transaction references, payment method, and deposit amounts. Optional mobile numbers entered for EcoCash/OneMoney Express are forwarded ephemerally to Paynow and are not stored in our database. Fellowship never collects or stores card numbers, EcoCash PINs, or OneMoney PINs.</li>
                                <li><b>Technical Diagnostics &amp; Device Identifiers:</b> Real-time network quality metrics, call bitrate/MB telemetry, and technical SDK session/device identifiers collected by our real-time media engine (Agora RTC) to maintain call stability, echo cancellation, and abuse prevention.</li>
                            </ul>

                            <h2>2. HOW WE USE DATA &amp; SERVICE PROVIDERS</h2>
                            <ul>
                                <li><b>Agora RTC:</b> Routes encrypted real-time audio and video streams and collects technical call diagnostics and session device IDs during live meetings.</li>
                                <li><b>Google Gemini API:</b> Processes uploaded session audio and speaker timelines solely when a registered Host enables optional AI Scribe transcription.</li>
                                <li><b>Brevo (Transactional Email):</b> Dispatches one-time 6-digit password recovery codes to registered Host email addresses upon explicit reset request.</li>
                                <li><b>Paynow Zimbabwe:</b> Processes voluntary Host liquidity deposits via Web Checkout, InnBucks, EcoCash, or OneMoney.</li>
                                <li><b>Cloud Infrastructure (Render &amp; Neon PostgreSQL):</b> Securely hosts authentication, live room signaling, bandwidth metering, scheduled sessions, and Host archives over encrypted TLS/HTTPS connections.</li>
                            </ul>
                            <p>We never sell personal data, never share data with third-party data brokers, and never display third-party advertising.</p>

                            <h2>3. DATA RETENTION &amp; DELETION</h2>
                            <ul>
                                <li><b>Session Dossiers:</b> Archived session dossiers remain accessible to the Host until manually deleted inside the app.</li>
                                <li><b>Permanent Account Deletion:</b> Registered Hosts can permanently delete their account, active/scheduled rooms, chat logs, and archived dossiers at any time inside the Fellowship app under <b>Dashboard → Privacy &amp; Account Settings</b>, or online at <a href="$PUBLIC_BASE_URL/delete-account">$PUBLIC_BASE_URL/delete-account</a>.</li>
                                <li><b>Financial Compliance Records:</b> Minimal anonymized Paynow transaction references (with your email permanently redacted) may be retained solely as required for financial audit and tax compliance.</li>
                            </ul>

                            <div class="box">
                                <p style="margin:0;"><b>Privacy &amp; Support Contact:</b> <a href="mailto:$SUPPORT_EMAIL">$SUPPORT_EMAIL</a><br/>
                                <b>Web Account Deletion Portal:</b> <a href="$PUBLIC_BASE_URL/delete-account">$PUBLIC_BASE_URL/delete-account</a></p>
                            </div>
                        </div>
                    </body>
                    </html>
                """.trimIndent()
                call.respondText(html, ContentType.Text.Html)
            }

            // GOOGLE PLAY MANDATORY COMPLIANCE: PUBLIC WEB ACCOUNT DELETION PORTAL
            fun renderDeleteAccountPage(statusBanner: String? = null, isSuccess: Boolean = false): String {
                val bannerHtml = if (!statusBanner.isNullOrBlank()) {
                    val borderColor = if (isSuccess) "#00E676" else "#FF3366"
                    val bgColor = if (isSuccess) "rgba(0,230,118,0.12)" else "rgba(255,51,102,0.14)"
                    """<div class="banner" style="border-color:$borderColor;background:$bgColor;color:$borderColor;">$statusBanner</div>"""
                } else ""

                return """
                    <!DOCTYPE html>
                    <html lang="en">
                    <head>
                        <meta charset="UTF-8" />
                        <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                        <title>Fellowship • Delete Account &amp; Data</title>
                        <style>
                            body { background: #04060A; color: #FFFFFF; font-family: Arial, sans-serif; display: flex; justify-content: center; align-items: center; min-height: 100vh; margin: 0; padding: 20px; }
                            .card { background: #0A0F1A; border: 2px solid #FF3366; border-radius: 24px; padding: 30px; width: 460px; max-width: 100%; box-shadow: 0 0 36px rgba(255, 51, 102, 0.16); }
                            h1 { color: #FF3366; font-size: 18px; letter-spacing: 2.5px; margin: 0 0 6px 0; }
                            .sub { color: #8B9EB7; font-size: 11px; letter-spacing: 1.5px; margin-bottom: 18px; }
                            p, li { color: #C5D1E0; font-size: 12px; line-height: 1.55; }
                            ul { padding-left: 18px; margin: 10px 0 18px 0; }
                            label { display: block; font-size: 10px; color: #00F0FF; letter-spacing: 1.8px; margin: 12px 0 6px 0; font-weight: bold; }
                            input { width: 100%; box-sizing: border-box; padding: 13px; border-radius: 12px; border: 1px solid rgba(255,255,255,0.2); background: #04060A; color: #FFFFFF; font-size: 14px; }
                            button { width: 100%; margin-top: 20px; padding: 14px; border-radius: 28px; border: none; background: linear-gradient(90deg, #FF3366, #D50032); color: #FFFFFF; font-weight: 900; letter-spacing: 1.5px; cursor: pointer; font-size: 12px; }
                            .banner { border: 1.5px solid; border-radius: 14px; padding: 12px 14px; font-size: 12px; font-weight: bold; margin-bottom: 16px; text-align: center; }
                            .links { margin-top: 18px; text-align: center; font-size: 11px; color: #8B9EB7; }
                            a { color: #00F0FF; text-decoration: none; font-weight: bold; }
                        </style>
                    </head>
                    <body>
                        <div class="card">
                            <h1>DELETE FELLOWSHIP ACCOUNT</h1>
                            <div class="sub">PERMANENT ACCOUNT &amp; ASSOCIATED DATA REMOVAL</div>
                            $bannerHtml
                            <p>Verify your Host credentials below to permanently delete your Fellowship organization account. This action is immediate and irreversible.</p>
                            <ul>
                                <li><b>Deleted immediately:</b> Host account profile, password hash, active/scheduled rooms, bandwidth allocation history, chat transcripts, and archived AI Scribe dossiers.</li>
                                <li><b>Anonymized for compliance:</b> Paynow transaction reference IDs and amounts have your email address permanently replaced with <code>REDACTED</code>.</li>
                            </ul>
                            <form method="POST" action="/delete-account">
                                <label for="email">HOST ACCOUNT EMAIL</label>
                                <input id="email" name="email" type="email" required placeholder="organization@domain.co.zw" />
                                <label for="password">ACCOUNT PASSWORD</label>
                                <input id="password" name="password" type="password" required placeholder="Enter your password" />
                                <button type="submit">PERMANENTLY DELETE ACCOUNT &amp; DATA</button>
                            </form>
                            <div class="links">
                                <a href="/privacy">View Privacy Policy</a>  •  Need help? <a href="mailto:$SUPPORT_EMAIL">$SUPPORT_EMAIL</a>
                            </div>
                        </div>
                    </body>
                    </html>
                """.trimIndent()
            }

            get("/delete-account") {
                call.respondText(renderDeleteAccountPage(), ContentType.Text.Html)
            }

            post("/delete-account") {
                val ip = call.clientIpAddress()
                val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("del-web:$ip", 5, 900_000L)
                if (retryAfterSec > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                    call.respondText(
                        renderDeleteAccountPage("Too many deletion attempts. Please wait ${retryAfterSec}s and try again.", false),
                        ContentType.Text.Html,
                        HttpStatusCode.TooManyRequests
                    )
                    return@post
                }

                val params = call.receiveParameters()
                val email = params["email"].orEmpty().trim().lowercase(Locale.US)
                val password = params["password"].orEmpty()

                val account = hostAccounts[email]
                val passwordValid = if (account != null) {
                    withContext(Dispatchers.Default) {
                        PasswordHasher.verify(password, account.password)
                    }
                } else {
                    false
                }

                if (account == null || !passwordValid) {
                    call.respondText(
                        renderDeleteAccountPage("Invalid email or password. Account was not deleted.", false),
                        ContentType.Text.Html,
                        HttpStatusCode.Unauthorized
                    )
                    return@post
                }

                permanentlyDeleteHostAccount(account)
                call.respondText(
                    renderDeleteAccountPage("Your Fellowship Host account and all associated sessions, schedules, and dossiers have been permanently deleted.", true),
                    ContentType.Text.Html,
                    HttpStatusCode.OK
                )
            }

            // PILLAR 4: PUBLIC PAYNOW SERVER-TO-SERVER RESULT CALLBACK (SHA-512 VERIFIED)
            post("/api/payments/paynow/callback") {
                if (!isPaynowConfigured()) {
                    call.respond(HttpStatusCode.ServiceUnavailable, "Paynow not configured")
                    return@post
                }
                val rawBody = call.receiveText()
                val parsed = PaynowGateway.parseFormUrlEncodedOrdered(rawBody)
                if (!PaynowGateway.verifyHash(parsed, PAYNOW_INTEGRATION_KEY)) {
                    call.respond(HttpStatusCode.BadRequest, "INVALID HASH")
                    return@post
                }

                val map = parsed.associate { it.first.lowercase(Locale.US) to it.second }
                val reference = map["reference"].orEmpty()
                val paynowRef = map["paynowreference"].orEmpty()
                val status = map["status"].orEmpty()
                val amount = map["amount"]?.toDoubleOrNull()

                if (reference.isNotBlank()) {
                    applyPaynowSettlement(
                        reference = reference,
                        paynowRef = paynowRef,
                        reportedStatus = status,
                        reportedAmount = amount
                    )
                }
                call.respond(HttpStatusCode.OK, "OK")
            }

            // PILLAR 4: PUBLIC PAYNOW BROWSER RETURN PAGE
            get("/payment-return") {
                val ref = call.request.queryParameters["ref"].orEmpty()
                    .replace("<", "")
                    .replace(">", "")
                    .take(64)
                val html = """
                    <!DOCTYPE html>
                    <html>
                    <head>
                        <meta name="viewport" content="width=device-width, initial-scale=1.0" />
                        <title>FELLOWSHIP • PAYMENT SUBMITTED</title>
                        <style>
                            body { background: #04060A; color: #FFFFFF; font-family: Arial, sans-serif; display: flex; justify-content: center; align-items: center; min-height: 100vh; margin: 0; padding: 20px; }
                            .card { background: #0A0F1A; border: 2px solid #00E676; border-radius: 24px; padding: 32px; max-width: 420px; text-align: center; box-shadow: 0 0 40px rgba(0, 230, 118, 0.2); }
                            h1 { color: #00E676; font-size: 18px; letter-spacing: 3px; margin-bottom: 10px; }
                            p { color: #8B9EB7; font-size: 13px; line-height: 1.5; }
                            .ref { color: #00F0FF; font-weight: bold; font-size: 12px; letter-spacing: 1px; margin: 16px 0; }
                        </style>
                    </head>
                    <body>
                        <div class="card">
                            <h1>PAYMENT SUBMITTED</h1>
                            <div class="ref">REF: $ref</div>
                            <p>Return to the <b>Fellowship</b> app now. Your Vault Liquidity will credit automatically once Paynow confirms settlement.</p>
                        </div>
                    </body>
                    </html>
                """.trimIndent()
                call.respondText(html, ContentType.Text.Html)
            }

            // 4. PUBLIC GUEST ROOM JOIN (DUAL-MODE STANDARD/SPONSORED + QUICK ROOMS + LOCK CHECK + SCHEDULED STATUS)
            post("/api/rooms/join") {
                val ip = call.clientIpAddress()
                val retryAfterSec = SlidingWindowRateLimiter.checkAndRecord("join:$ip", 20, 300_000L)
                if (retryAfterSec > 0L) {
                    call.response.header(HttpHeaders.RetryAfter, retryAfterSec.toString())
                    call.respond(
                        HttpStatusCode.TooManyRequests,
                        JoinRoomResponse(
                            allowed = false,
                            channelName = "",
                            agoraToken = "",
                            hostDataPoolMb = 0.0,
                            hostCompany = "",
                            message = "TOO MANY ROOM CODE ATTEMPTS. WAIT ${retryAfterSec}S AND TRY AGAIN."
                        )
                    )
                    return@post
                }

                val req = call.receive<JoinRoomRequest>()
                val cleanCode = req.roomCode.trim()
                val cleanGuestName = sanitizePipeField(req.guestName, 32)
                val room = activeRooms[cleanCode]
                val hostAccount = if (room != null && !room.isQuickRoom && room.hostEmail.isNotBlank()) {
                    hostAccounts[room.hostEmail]
                } else {
                    null
                }
                val isSponsored = room?.billingMode == "SPONSORED"
                val poolAvailable = hostAccount?.let { synchronized(it) { it.dataPoolMb } } ?: 0.0
                val hostLabel = room?.hostDisplayName?.ifBlank { hostAccount?.companyName.orEmpty() }
                    ?: hostAccount?.companyName.orEmpty()
                val isHostRejoining = room != null && !room.isQuickRoom && hostAccount != null &&
                    cleanGuestName.equals(hostAccount.companyName, ignoreCase = true)

                when {
                    room == null || !room.isActive || (!room.isQuickRoom && hostAccount == null) -> {
                        val upcoming = findUpcomingScheduleByCode(cleanCode)
                        if (upcoming != null) {
                            val (schedHost, sched) = upcoming
                            call.respond(
                                HttpStatusCode.Conflict,
                                JoinRoomResponse(
                                    allowed = false,
                                    channelName = "",
                                    agoraToken = "",
                                    hostDataPoolMb = 0.0,
                                    hostCompany = schedHost.companyName,
                                    title = sched.title,
                                    roomMode = sched.roomMode,
                                    billingMode = sched.billingMode,
                                    message = "${sched.title} IS SCHEDULED FOR ${sched.scheduledFor} • WAITING FOR ${schedHost.companyName} TO START."
                                )
                            )
                        } else {
                            call.respond(
                                HttpStatusCode.NotFound,
                                JoinRoomResponse(
                                    allowed = false,
                                    channelName = "",
                                    agoraToken = "",
                                    hostDataPoolMb = 0.0,
                                    hostCompany = "",
                                    message = "INVALID OR EXPIRED MEETING CODE."
                                )
                            )
                        }
                    }
                    room.isLocked && !isHostRejoining -> {
                        call.respond(
                            HttpStatusCode.Forbidden,
                            JoinRoomResponse(
                                allowed = false,
                                channelName = "",
                                agoraToken = "",
                                hostDataPoolMb = 0.0,
                                hostCompany = hostLabel,
                                title = room.title,
                                roomMode = room.roomMode,
                                billingMode = room.billingMode,
                                message = "ROOM IS LOCKED BY $hostLabel. NEW ENTRIES ARE CLOSED."
                            )
                        )
                    }
                    isSponsored && poolAvailable <= 0.0 -> {
                        call.respond(
                            HttpStatusCode.Forbidden,
                            JoinRoomResponse(
                                allowed = false,
                                channelName = "",
                                agoraToken = "",
                                hostDataPoolMb = 0.0,
                                hostCompany = hostLabel,
                                title = room.title,
                                roomMode = room.roomMode,
                                billingMode = room.billingMode,
                                message = "HOST DATA SHIELD DEPLETED (0.00 MB)."
                            )
                        )
                    }
                    else -> {
                        if (cleanGuestName.isNotBlank() && !isHostRejoining) {
                            room.attendeeNames.add(cleanGuestName)
                        }
                        call.respond(
                            HttpStatusCode.OK,
                            JoinRoomResponse(
                                allowed = true,
                                channelName = room.channelName,
                                agoraToken = room.agoraToken,
                                hostDataPoolMb = if (isSponsored) poolAvailable else 0.0,
                                hostCompany = hostLabel,
                                title = room.title,
                                roomMode = room.roomMode,
                                billingMode = room.billingMode,
                                message = if (isSponsored) {
                                    "SPONSORED BY $hostLabel • DATA SHIELD ACTIVE"
                                } else {
                                    "HOSTED BY $hostLabel • STANDARD MEETING"
                                }
                            )
                        )
                    }
                }
            }

            // 5. PER-ORGANIZATION LIVE WEBSOCKET STREAM (GLOBAL TARIFFS + ISOLATED STATE)
            webSocket("/secure-feed") {
                val rawToken = call.request.queryParameters["token"].orEmpty()
                val email = runCatching {
                    jwtVerifier.verify(rawToken).getClaim("email").asString()
                }.getOrNull()
                val account = email?.let { hostAccounts[it] }

                allConnectedDashboards.add(this)
                account?.dashboardSessions?.add(this)

                try {
                    val initRate = String.format(Locale.US, "%,.2f", globalTariffPerGbUsd)
                    send(Frame.Text("TARIFF_UPDATE:$globalTariffPerGbUsd|MOTHER MAINFRAME ONLINE ($$initRate / GB)"))
                    if (account != null) {
                        pushStateToOrganization(account, "${account.companyName} SYNCED")
                    }

                    while (true) {
                        delay(8.seconds)
                        if (account != null) {
                            val pool = String.format(Locale.US, "%.2f", account.dataPoolMb)
                            val roomNote = account.activeRoomCode?.let { "ROOM $it LIVE" } ?: "STANDBY"
                            send(Frame.Text("${account.companyName} • SHIELD: $pool MB • $roomNote"))
                        } else {
                            send(Frame.Text("MOTHER GLOBAL TARIFF: $$initRate / GB"))
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    allConnectedDashboards.remove(this)
                    account?.dashboardSessions?.remove(this)
                }
            }

            // 6. LIVE ROOM METERING, ROSTER, CHAT, EMOJI REACTIONS, HOST MODERATION & CUTOFF WEBSOCKET
            webSocket("/ws/room/{code}") {
                val code = call.parameters["code"] ?: ""
                val requestedRole = call.request.queryParameters["role"]?.uppercase() ?: "GUEST"
                val providedSecret = call.request.queryParameters["secret"].orEmpty()
                val rawName = call.request.queryParameters["name"].orEmpty()
                val room = activeRooms[code]
                val hostAccount = if (room != null && !room.isQuickRoom && room.hostEmail.isNotBlank()) {
                    hostAccounts[room.hostEmail]
                } else {
                    null
                }

                if (room == null || !room.isActive || (!room.isQuickRoom && hostAccount == null)) {
                    send(Frame.Text("CUTOFF:ROOM_NOT_ACTIVE"))
                    close(CloseReason(CloseReason.Codes.NORMAL, "Room inactive"))
                    return@webSocket
                }

                // Prevent role spoofing on Quick Rooms using the one-time hostSecret
                val role = if (requestedRole == "HOST" && room.isQuickRoom) {
                    val secretOk = providedSecret.isNotBlank() &&
                        room.hostSecret.isNotBlank() &&
                        MessageDigest.isEqual(
                            providedSecret.toByteArray(Charsets.UTF_8),
                            room.hostSecret.toByteArray(Charsets.UTF_8)
                        )
                    if (secretOk) "HOST" else "GUEST"
                } else {
                    requestedRole
                }

                if (role == "GUEST" && room.isLocked) {
                    send(Frame.Text("CUTOFF:ROOM_LOCKED_BY_HOST"))
                    close(CloseReason(CloseReason.Codes.NORMAL, "Room locked"))
                    return@webSocket
                }

                if (room.billingMode == "SPONSORED" && (hostAccount == null || hostAccount.dataPoolMb <= 0.0)) {
                    send(Frame.Text("CUTOFF:HOST_DATA_SHIELD_DEPLETED"))
                    close(CloseReason(CloseReason.Codes.NORMAL, "Shield depleted"))
                    return@webSocket
                }

                val displayName = sanitizePipeField(rawName, 32).ifBlank {
                    if (role == "HOST") room.hostDisplayName else "GUEST"
                }

                val participant = RoomParticipant(
                    session = this,
                    role = role,
                    displayName = displayName
                )
                room.participants.add(participant)
                if (role == "GUEST" && !displayName.equals(room.hostDisplayName, ignoreCase = true)) {
                    room.attendeeNames.add(displayName)
                }

                // Replay existing room chat & announcements to the newly joined participant
                for (past in room.chatLog) {
                    runCatching {
                        send(Frame.Text("CHAT_MSG:${past.timestamp}|${past.role}|${past.sender}|${past.text}"))
                    }
                }
                if (role == "GUEST") {
                    broadcastRoomChat(
                        room,
                        RoomChatMessage(
                            timestamp = nowCat("HH:mm"),
                            role = "SYSTEM",
                            sender = "MAINFRAME",
                            text = "$displayName JOINED THE ROOM"
                        )
                    )
                }
                broadcastRoomSync(room)
                broadcastRoomRoster(room)
                broadcastModerationState(room)

                try {
                    for (frame in incoming) {
                        if (frame is Frame.Text) {
                            val text = frame.readText()
                            when {
                                text.startsWith("USAGE:") -> {
                                    val deltaMb = text.removePrefix("USAGE:").toDoubleOrNull() ?: 0.0
                                    processReportedDataUsage(room, deltaMb)
                                }
                                text.startsWith("UID:") -> {
                                    val uid = text.removePrefix("UID:").trim().toIntOrNull()
                                    if (uid != null && uid != 0) {
                                        participant.agoraUid = uid
                                        room.uidToName[uid] = participant.displayName
                                        broadcastRoomRoster(room)
                                        broadcastModerationState(room)
                                    }
                                }
                                text.startsWith("REACTION:") -> {
                                    val emoji = text.removePrefix("REACTION:").trim()
                                    broadcastRoomReaction(room, emoji, participant.displayName)
                                }
                                text.startsWith("CHAT:") -> {
                                    val body = text.removePrefix("CHAT:")
                                    val parts = body.split("|", limit = 2)
                                    val rawSender = if (parts.size == 2) parts[0] else participant.displayName
                                    val rawMsg = if (parts.size == 2) parts[1] else parts[0]
                                    val cleanSender = sanitizePipeField(rawSender, 28)
                                        .ifBlank { participant.displayName }
                                    val cleanMsg = sanitizePipeField(rawMsg, 400)
                                    if (cleanMsg.isNotBlank()) {
                                        broadcastRoomChat(
                                            room,
                                            RoomChatMessage(
                                                timestamp = nowCat("HH:mm"),
                                                role = role,
                                                sender = cleanSender,
                                                text = cleanMsg
                                            )
                                        )
                                    }
                                }
                                text.startsWith("ANNOUNCE:") && role == "HOST" -> {
                                    val cleanMsg = sanitizePipeField(text.removePrefix("ANNOUNCE:"), 400)
                                    if (cleanMsg.isNotBlank()) {
                                        broadcastRoomChat(
                                            room,
                                            RoomChatMessage(
                                                timestamp = nowCat("HH:mm"),
                                                role = "ANNOUNCE",
                                                sender = room.hostDisplayName,
                                                text = cleanMsg
                                            )
                                        )
                                    }
                                }
                                // --- PHASE 2 PUSH 2: HOST MODERATION COMMANDS (SUPPORTS ALL NON-ZERO AGORA UIDS) ---
                                text.startsWith("LOCK_ROOM:") && role == "HOST" -> {
                                    val locked = text.removePrefix("LOCK_ROOM:").trim().equals("true", ignoreCase = true)
                                    room.isLocked = locked
                                    broadcastModerationState(room)
                                    broadcastRoomChat(
                                        room,
                                        RoomChatMessage(
                                            timestamp = nowCat("HH:mm"),
                                            role = "SYSTEM",
                                            sender = "MAINFRAME",
                                            text = if (locked) "HOST LOCKED ROOM (NEW ENTRIES BLOCKED)" else "HOST UNLOCKED ROOM"
                                        )
                                    )
                                }
                                text == "MUTE_ALL" && role == "HOST" -> {
                                    for (p in room.participants) {
                                        if (p.role == "GUEST") {
                                            runCatching { p.session.send(Frame.Text("FORCE_MUTE:HOST")) }
                                        }
                                    }
                                    broadcastRoomChat(
                                        room,
                                        RoomChatMessage(
                                            timestamp = nowCat("HH:mm"),
                                            role = "SYSTEM",
                                            sender = "MAINFRAME",
                                            text = "HOST MUTED ALL GUESTS"
                                        )
                                    )
                                }
                                text.startsWith("MUTE_GUEST:") && role == "HOST" -> {
                                    val targetUid = text.removePrefix("MUTE_GUEST:").trim().toIntOrNull()
                                    if (targetUid != null && targetUid != 0) {
                                        val targets = room.participants.filter { it.role == "GUEST" && it.agoraUid == targetUid }
                                        targets.forEach { t ->
                                            runCatching { t.session.send(Frame.Text("FORCE_MUTE:HOST")) }
                                        }
                                        val targetName = targets.firstOrNull()?.displayName ?: room.uidToName[targetUid] ?: "GUEST $targetUid"
                                        broadcastRoomChat(
                                            room,
                                            RoomChatMessage(
                                                timestamp = nowCat("HH:mm"),
                                                role = "SYSTEM",
                                                sender = "MAINFRAME",
                                                text = "HOST MUTED $targetName"
                                            )
                                        )
                                    }
                                }
                                text.startsWith("KICK_GUEST:") && role == "HOST" -> {
                                    val targetUid = text.removePrefix("KICK_GUEST:").trim().toIntOrNull()
                                    if (targetUid != null && targetUid != 0) {
                                        val targets = room.participants.filter { it.role == "GUEST" && it.agoraUid == targetUid }
                                        val targetName = targets.firstOrNull()?.displayName ?: room.uidToName[targetUid] ?: "GUEST $targetUid"
                                        room.raisedHandUids.remove(targetUid)
                                        room.uidToName.remove(targetUid)
                                        targets.forEach { t ->
                                            room.participants.remove(t)
                                            runCatching {
                                                t.session.send(Frame.Text("CUTOFF:REMOVED_BY_HOST"))
                                                t.session.close(CloseReason(CloseReason.Codes.NORMAL, "Removed by host"))
                                            }
                                        }
                                        broadcastRoomChat(
                                            room,
                                            RoomChatMessage(
                                                timestamp = nowCat("HH:mm"),
                                                role = "SYSTEM",
                                                sender = "MAINFRAME",
                                                text = "$targetName WAS REMOVED BY HOST"
                                            )
                                        )
                                        broadcastRoomSync(room)
                                        broadcastRoomRoster(room)
                                        broadcastModerationState(room)
                                    }
                                }
                                text.startsWith("RAISE_HAND:") -> {
                                    val raised = text.removePrefix("RAISE_HAND:").trim().equals("true", ignoreCase = true)
                                    val uid = participant.agoraUid
                                    if (uid != 0) {
                                        if (raised) {
                                            if (room.raisedHandUids.add(uid)) {
                                                broadcastRoomChat(
                                                    room,
                                                    RoomChatMessage(
                                                        timestamp = nowCat("HH:mm"),
                                                        role = "SYSTEM",
                                                        sender = "MAINFRAME",
                                                        text = "${participant.displayName} RAISED HAND"
                                                    )
                                                )
                                            }
                                        } else {
                                            room.raisedHandUids.remove(uid)
                                        }
                                        broadcastModerationState(room)
                                    }
                                }
                                text == "LOWER_ALL_HANDS" && role == "HOST" -> {
                                    room.raisedHandUids.clear()
                                    broadcastModerationState(room)
                                }
                                // --- PHASE 2 PUSH 3: LIVE PER-ROOM DATA CAP UPDATE (SPONSORED MODE ONLY) ---
                                text.startsWith("SET_DATA_CAP:") && role == "HOST" && room.billingMode == "SPONSORED" -> {
                                    val capMb = text.removePrefix("SET_DATA_CAP:").trim().toDoubleOrNull() ?: 0.0
                                    room.maxDataCapMb = if (capMb.isFinite() && capMb > 0.0) capMb else 0.0
                                    broadcastModerationState(room)
                                    broadcastRoomSync(room)
                                    broadcastRoomChat(
                                        room,
                                        RoomChatMessage(
                                            timestamp = nowCat("HH:mm"),
                                            role = "SYSTEM",
                                            sender = "MAINFRAME",
                                            text = if (room.maxDataCapMb > 0.0) {
                                                "HOST SET ROOM DATA CAP: ${String.format(Locale.US, "%.0f", room.maxDataCapMb)} MB"
                                            } else {
                                                "HOST REMOVED ROOM DATA CAP (FULL SHIELD)"
                                            }
                                        )
                                    )
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    room.participants.remove(participant)
                    if (participant.agoraUid != 0) {
                        room.raisedHandUids.remove(participant.agoraUid)
                    }
                    if (room.isActive) {
                        broadcastRoomSync(room)
                        broadcastModerationState(room)
                    }
                }
            }

            // 7 & 8. PASSWORD-PROTECTED PRODUCER MOTHER COMMAND HOUSE & ADMIN APIS
            authenticate("auth-admin") {
                get("/api/admin/overview") {
                    val orgs = hostAccounts.values.sortedBy { it.companyName }.map { acc ->
                        val roomCode = acc.activeRoomCode
                        val room = roomCode?.let { activeRooms[it] }
                        val guests = room?.participants?.count { it.role == "GUEST" } ?: 0
                        val roomDisplay = when {
                            room != null && room.isActive -> "${room.code} (${if (room.billingMode == "SPONSORED") "SPN" else "STD"})"
                            roomCode != null -> roomCode
                            else -> "NONE"
                        }
                        AdminOrgOverview(
                            companyName = acc.companyName,
                            email = acc.email,
                            liquidityFormatted = String.format(Locale.US, "%,.2f", acc.liquidityUsd),
                            dataPoolMbFormatted = String.format(Locale.US, "%.2f", acc.dataPoolMb),
                            activeRoomCode = roomDisplay,
                            connectedGuests = guests
                        )
                    }
                    val activeQuickCount = activeRooms.values.count { it.isQuickRoom && it.isActive }
                    call.respond(
                        HttpStatusCode.OK,
                        AdminOverviewResponse(
                            autoMintEnabled = isAutoTokenMintingEnabled(),
                            paynowEnabled = isPaynowConfigured(),
                            aiScribeEnabled = isAiScribeConfigured(),
                            brevoEnabled = isBrevoConfigured(),
                            securityHardened = true,
                            dbMode = if (NeonDatabase.isConnected) "NEON POSTGRES" else "LOCAL JSON",
                            globalTariffPerGbUsd = globalTariffPerGbUsd,
                            connectedDevices = allConnectedDashboards.size,
                            activeQuickRooms = activeQuickCount,
                            organizations = orgs
                        )
                    )
                }

                get("/command-house") {
                    val currentPrice = String.format(Locale.US, "%.2f", globalTariffPerGbUsd)
                    val html = """
                        <!DOCTYPE html>
                        <html>
                        <head>
                            <title>FELLOWSHIP • PRODUCER MOTHER COMMAND HOUSE</title>
                            <style>
                                body { background: #04060A; color: #FFFFFF; font-family: Arial, sans-serif; display: flex; justify-content: center; padding: 36px 16px; margin: 0; }
                                .card { background: #0A0F1A; border: 2px solid #00F0FF; border-radius: 24px; padding: 32px; width: 980px; max-width: 100%; box-shadow: 0 0 40px rgba(0, 240, 255, 0.2); }
                                h1 { color: #00F0FF; font-size: 20px; letter-spacing: 4px; margin: 0 0 6px 0; }
                                p { color: #8B9EB7; font-size: 11px; letter-spacing: 2px; margin: 0 0 22px 0; }
                                .banner { background: #04060A; border: 1px solid rgba(255,255,255,0.12); border-radius: 14px; padding: 14px 18px; margin-bottom: 22px; font-size: 12px; display: flex; justify-content: space-between; flex-wrap: wrap; gap: 10px; }
                                label { display: block; font-size: 11px; color: #00F0FF; letter-spacing: 2px; margin-bottom: 8px; }
                                .row { display: flex; gap: 12px; margin-bottom: 18px; }
                                input { flex: 1; padding: 14px; border-radius: 12px; border: 1px solid #00F0FF; background: #04060A; color: #FFFFFF; font-size: 18px; font-weight: bold; }
                                button { padding: 14px 22px; border-radius: 30px; border: none; background: linear-gradient(90deg, #00F0FF, #0038FF); color: #04060A; font-weight: 900; letter-spacing: 1.5px; cursor: pointer; font-size: 12px; }
                                .mini-danger { background: transparent; border: 1px solid #FF3366; color: #FF3366; padding: 8px 12px; font-size: 10px; border-radius: 18px; cursor: pointer; margin-right: 4px; }
                                .mini-cyan { background: transparent; border: 1px solid #00F0FF; color: #00F0FF; padding: 8px 12px; font-size: 10px; border-radius: 18px; cursor: pointer; }
                                table { width: 100%; border-collapse: collapse; margin-top: 16px; font-size: 12px; }
                                th, td { text-align: left; padding: 12px 10px; border-bottom: 1px solid rgba(255,255,255,0.08); }
                                th { color: #8B9EB7; font-size: 10px; letter-spacing: 2px; }
                                .status { margin-top: 14px; font-size: 12px; color: #00E676; font-weight: bold; letter-spacing: 1px; }
                            </style>
                        </head>
                        <body>
                            <div class="card">
                                <h1>MOTHER COMMAND HOUSE</h1>
                                <p>GLOBAL PRODUCER CONTROL • DUAL-MODE (STANDARD + SPONSORED) • PBKDF2 + BREVO OTP</p>
                                <div class="banner">
                                    <div id="tokenEngineBadge">AGORA: LOADING...</div>
                                    <div id="paynowBadge">PAYNOW: LOADING...</div>
                                    <div id="aiScribeBadge">AI SCRIBE: LOADING...</div>
                                    <div id="brevoBadge">BREVO: LOADING...</div>
                                    <div id="secBadge">SECURITY: LOADING...</div>
                                    <div id="dbBadge">DB: LOADING...</div>
                                    <div id="countsBadge">ORGS: 0 | QUICK: 0 | DEVICES: 0</div>
                                </div>
                                <label>GLOBAL PRICE PER 1 GB SPONSORED POOL (USD) — BROADCASTS TO ALL CHILD APPS</label>
                                <div class="row">
                                    <input type="number" id="tariffInput" value="$currentPrice" step="0.50" />
                                    <button onclick="broadcastTariff()">BROADCAST GLOBALLY</button>
                                </div>
                                <div class="status" id="statusText">MAINFRAME ARMED • ADMIN SESSION VERIFIED</div>
                                <table>
                                    <thead>
                                        <tr>
                                            <th>ORGANIZATION</th>
                                            <th>VAULT LIQUIDITY</th>
                                            <th>DATA SHIELD</th>
                                            <th>ACTIVE ROOM</th>
                                            <th>GUESTS</th>
                                            <th>ENFORCEMENT &amp; RECOVERY</th>
                                        </tr>
                                    </thead>
                                    <tbody id="orgTableBody"></tbody>
                                </table>
                            </div>
                            <script>
                                async function refreshOverview() {
                                    try {
                                        const res = await fetch('/api/admin/overview', { credentials: 'same-origin' });
                                        if (!res.ok) return;
                                        const data = await res.json();
                                        const badge = data.autoMintEnabled
                                            ? '<span style="color:#00E676;font-weight:bold">AUTO-MINT (007)</span>'
                                            : '<span style="color:#FFB300;font-weight:bold">FALLBACK TOKEN</span>';
                                        const pnBadge = data.paynowEnabled
                                            ? '<span style="color:#00E676;font-weight:bold">ARMED</span>'
                                            : '<span style="color:#FFB300;font-weight:bold">ADD ENV KEYS</span>';
                                        const aiBadge = data.aiScribeEnabled
                                            ? '<span style="color:#00E676;font-weight:bold">ARMED</span>'
                                            : '<span style="color:#FFB300;font-weight:bold">ADD GEMINI_API_KEY</span>';
                                        const brevoBadge = data.brevoEnabled
                                            ? '<span style="color:#00E676;font-weight:bold">ARMED</span>'
                                            : '<span style="color:#FFB300;font-weight:bold">ADD BREVO_API_KEY</span>';
                                        const secBadge = data.securityHardened
                                            ? '<span style="color:#00E676;font-weight:bold">PBKDF2 + RATE LIMIT</span>'
                                            : '<span style="color:#FFB300;font-weight:bold">BASIC</span>';
                                        const dbBadge = data.dbMode === 'NEON POSTGRES'
                                            ? '<span style="color:#00E676;font-weight:bold">NEON POSTGRES</span>'
                                            : '<span style="color:#FFB300;font-weight:bold">LOCAL JSON</span>';
                                        document.getElementById('tokenEngineBadge').innerHTML = 'AGORA: ' + badge;
                                        document.getElementById('paynowBadge').innerHTML = 'PAYNOW: ' + pnBadge;
                                        document.getElementById('aiScribeBadge').innerHTML = 'AI SCRIBE: ' + aiBadge;
                                        document.getElementById('brevoBadge').innerHTML = 'BREVO: ' + brevoBadge;
                                        document.getElementById('secBadge').innerHTML = 'SECURITY: ' + secBadge;
                                        document.getElementById('dbBadge').innerHTML = 'DB: ' + dbBadge;
                                        document.getElementById('countsBadge').innerHTML =
                                            'ORGS: <b style="color:#00F0FF">' + data.organizations.length +
                                            '</b>  |  QUICK ROOMS: <b style="color:#FFB300">' + (data.activeQuickRooms || 0) +
                                            '</b>  |  DEVICES: <b style="color:#00E676">' + data.connectedDevices + '</b>';

                                        let rowsHtml = '';
                                        for (const org of data.organizations) {
                                            rowsHtml += '<tr>' +
                                                '<td><b>' + org.companyName + '</b><br/><small style="color:#8B9EB7">' + org.email + '</small></td>' +
                                                '<td>$' + org.liquidityFormatted + '</td>' +
                                                '<td style="color:#00E676;font-weight:bold">' + org.dataPoolMbFormatted + ' MB</td>' +
                                                '<td style="color:#00F0FF;font-weight:bold">' + org.activeRoomCode + '</td>' +
                                                '<td style="color:#FFFFFF;font-weight:bold">' + org.connectedGuests + '</td>' +
                                                '<td>' +
                                                    '<button class="mini-danger" onclick="drainOrg(\'' + org.email + '\')">TEST 0 MB CUTOFF</button>' +
                                                    '<button class="mini-cyan" onclick="issueReset(\'' + org.email + '\')">RESET CODE</button>' +
                                                '</td>' +
                                                '</tr>';
                                        }
                                        document.getElementById('orgTableBody').innerHTML = rowsHtml;
                                    } catch (e) {}
                                }

                                async function broadcastTariff() {
                                    const val = document.getElementById('tariffInput').value;
                                    const res = await fetch('/api/set-tariff', {
                                        method: 'POST',
                                        credentials: 'same-origin',
                                        headers: { 'Content-Type': 'application/json' },
                                        body: JSON.stringify({ pricePerGb: parseFloat(val) })
                                    });
                                    if (!res.ok) {
                                        document.getElementById('statusText').innerText = 'AUTHORIZATION REQUIRED OR INVALID TARIFF';
                                        return;
                                    }
                                    const data = await res.json();
                                    document.getElementById('statusText').innerText = data.message;
                                    refreshOverview();
                                }

                                async function drainOrg(email) {
                                    const res = await fetch('/api/test-drain', {
                                        method: 'POST',
                                        credentials: 'same-origin',
                                        headers: { 'Content-Type': 'application/json' },
                                        body: JSON.stringify({ email: email })
                                    });
                                    if (!res.ok) {
                                        document.getElementById('statusText').innerText = 'AUTHORIZATION REQUIRED OR REQUEST FAILED';
                                        return;
                                    }
                                    const data = await res.json();
                                    document.getElementById('statusText').innerText = data.message;
                                    refreshOverview();
                                }

                                async function issueReset(email) {
                                    const res = await fetch('/api/admin/issue-reset-code', {
                                        method: 'POST',
                                        credentials: 'same-origin',
                                        headers: { 'Content-Type': 'application/json' },
                                        body: JSON.stringify({ email: email })
                                    });
                                    const data = await res.json();
                                    document.getElementById('statusText').innerText = data.message || 'RESET CODE FAILED';
                                }

                                refreshOverview();
                                setInterval(refreshOverview, 4000);
                            </script>
                        </body>
                        </html>
                    """.trimIndent()
                    call.respondText(html, ContentType.Text.Html)
                }

                post("/api/set-tariff") {
                    val req = call.receive<TariffRequest>()
                    if (req.pricePerGb >= 0.0) {
                        broadcastTariffToAllOrganizations(req.pricePerGb)
                        val formatted = String.format(Locale.US, "%,.2f", req.pricePerGb)
                        call.respond(HttpStatusCode.OK, MessageResponse("GLOBAL TARIFF BROADCASTED: $$formatted / GB TO ${allConnectedDashboards.size} DEVICES"))
                    } else {
                        call.respond(HttpStatusCode.BadRequest, MessageResponse("INVALID TARIFF"))
                    }
                }

                post("/api/test-drain") {
                    val req = call.receive<DrainOrgRequest>()
                    val account = hostAccounts[req.email.trim().lowercase(Locale.US)]
                    if (account == null) {
                        call.respond(HttpStatusCode.NotFound, MessageResponse("ORGANIZATION NOT FOUND"))
                        return@post
                    }
                    synchronized(account) {
                        account.dataPoolMb = 0.0
                    }
                    persistAccount(account)
                    val liveRoom = account.activeRoomCode?.let { activeRooms[it] }
                    if (liveRoom != null && liveRoom.isActive && liveRoom.billingMode == "SPONSORED") {
                        broadcastRoomSync(liveRoom)
                        enforceRoomCutoff(liveRoom, "HOST_DATA_SHIELD_DEPLETED")
                        call.respond(HttpStatusCode.OK, MessageResponse("${account.companyName} DRAINED TO 0 MB • SPONSORED ROOM ${liveRoom.code} CUT OFF!"))
                    } else {
                        pushStateToOrganization(account, "SHIELD DRAINED TO 0.00 MB (TEST)")
                        call.respond(HttpStatusCode.OK, MessageResponse("${account.companyName} SHIELD DRAINED TO 0.00 MB"))
                    }
                }

                // COMMAND HOUSE FAILOVER: MANUALLY ISSUE A 6-DIGIT RESET CODE IF CLIENT EMAIL IS FIREWALLED
                post("/api/admin/issue-reset-code") {
                    val req = call.receive<DrainOrgRequest>()
                    val email = req.email.trim().lowercase(Locale.US)
                    val account = hostAccounts[email]
                    if (account == null) {
                        call.respond(HttpStatusCode.NotFound, MessageResponse("ORGANIZATION NOT FOUND"))
                        return@post
                    }
                    val code = issuePasswordResetOtp(email)
                    call.respond(
                        HttpStatusCode.OK,
                        MessageResponse("MANUAL RESET CODE FOR ${account.companyName} ($email): $code  •  VALID 15 MIN")
                    )
                }
            }
        }
    }.start(wait = true)
}

@Serializable data class MessageResponse(val message: String)
@Serializable data class RegisterRequest(val companyName: String, val email: String, val password: String)
@Serializable data class LoginRequest(val email: String, val password: String)
@Serializable data class LoginResponse(val token: String, val message: String)
@Serializable data class ForgotPasswordRequest(val email: String)
@Serializable data class ResetPasswordRequest(val email: String, val code: String, val newPassword: String)
@Serializable data class BalanceResponse(val balance: String)
@Serializable data class TariffRequest(val pricePerGb: Double)
@Serializable data class DrainOrgRequest(val email: String)
@Serializable data class DeleteHostAccountRequest(val password: String)

@Serializable
data class TopUpPoolRequest(
    val gbToAdd: Double = 1.0
)

@Serializable
data class QuickCreateRoomRequest(
    val hostName: String = "",
    val title: String = "",
    val roomMode: String = "INTERACTIVE"
)

@Serializable
data class QuickCloseRoomRequest(
    val roomCode: String,
    val hostSecret: String = ""
)

@Serializable
data class CreateRoomRequest(
    val title: String = "",
    val roomMode: String = "INTERACTIVE",
    val billingMode: String = "STANDARD",
    val maxDataCapMb: Double = 0.0
)

@Serializable
data class CreateScheduleRequest(
    val title: String,
    val scheduledFor: String,
    val scheduledAtEpochMs: Long = 0L,
    val roomMode: String = "INTERACTIVE",
    val billingMode: String = "STANDARD"
)

@Serializable
data class ScheduleIdRequest(
    val id: String
)

@Serializable
data class ArchiveIdRequest(
    val id: String
)

@Serializable
data class ScheduleActionResponse(
    val success: Boolean,
    val session: ScheduledSessionRecord? = null,
    val message: String = ""
)

@Serializable
data class UploadArchiveNotesRequest(
    val archiveId: String = "",
    val roomCode: String = "",
    val speakerTimeline: String = "",
    val audioBase64: String = "",
    val mimeType: String = "audio/wav",
    val extraAttendees: List<String> = emptyList()
)

@Serializable
data class PaynowInitiateRequest(
    val amountUsd: Double,
    val method: String = "web",
    val phone: String = ""
)

@Serializable
data class PaynowInitiateResponse(
    val success: Boolean,
    val reference: String = "",
    val redirectUrl: String = "",
    val pollUrl: String = "",
    val instructions: String = "",
    val message: String = ""
)

@Serializable
data class PaynowStatusResponse(
    val reference: String,
    val status: String,
    val credited: Boolean,
    val amountUsd: Double,
    val liquidityUsd: Double,
    val message: String
)

@Serializable
data class HostStateResponse(
    val email: String,
    val companyName: String,
    val liquidityUsd: Double,
    val tariffPerGbUsd: Double,
    val dataPoolMb: Double,
    val activeRoomCode: String?,
    val purchaseHistory: List<ServerPurchaseLog>,
    val scheduledSessions: List<ScheduledSessionRecord> = emptyList(),
    val archivedSessions: List<SessionArchiveRecord> = emptyList()
)

@Serializable
data class CreateRoomResponse(
    val roomCode: String,
    val channelName: String,
    val agoraToken: String,
    val hostDataPoolMb: Double,
    val tokenMode: String,
    val title: String = "LIVE SESSION",
    val roomMode: String = "INTERACTIVE",
    val billingMode: String = "STANDARD",
    val hostSecret: String = ""
)

@Serializable
data class JoinRoomRequest(
    val roomCode: String,
    val guestName: String = ""
)

@Serializable
data class JoinRoomResponse(
    val allowed: Boolean,
    val channelName: String,
    val agoraToken: String,
    val hostDataPoolMb: Double,
    val hostCompany: String,
    val title: String = "LIVE SESSION",
    val roomMode: String = "INTERACTIVE",
    val billingMode: String = "STANDARD",
    val message: String
)

@Serializable data class CloseRoomRequest(val roomCode: String)

@Serializable
data class CloseRoomResponse(
    val message: String,
    val archiveId: String = ""
)

@Serializable
data class AdminOrgOverview(
    val companyName: String,
    val email: String,
    val liquidityFormatted: String,
    val dataPoolMbFormatted: String,
    val activeRoomCode: String,
    val connectedGuests: Int
)

@Serializable
data class AdminOverviewResponse(
    val autoMintEnabled: Boolean,
    val paynowEnabled: Boolean,
    val aiScribeEnabled: Boolean = false,
    val brevoEnabled: Boolean = false,
    val securityHardened: Boolean = true,
    val dbMode: String,
    val globalTariffPerGbUsd: Double,
    val connectedDevices: Int,
    val activeQuickRooms: Int = 0,
    val organizations: List<AdminOrgOverview>
)

// ============================================================
// === END OF Main.kt — BATCH 3 OF 3 (COMPLETE Main.kt)     ===
// ============================================================
