// Supabase Edge Function: payments
// Handles:
//   - GET  /functions/v1/payments              (user billing overview, plans, signed receipt URLs)
//   - POST /functions/v1/payments (JSON)       (create_intent OM-XXXXXX code, OR SociaBuzz webhook)
//   - POST /functions/v1/payments (multipart)  (manual receipt upload with optional Turnstile check)

import { createClient } from "https://esm.sh/@supabase/supabase-js@2";
import { notifyPaymentReview, sendUserEmail } from "../_shared/email.ts";

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info, x-sociabuzz-token",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
};

const MAX_RECEIPT_BYTES = 5 * 1024 * 1024;
const ALLOWED_MIME_EXT: Record<string, string> = {
  "image/png": "png",
  "image/jpeg": "jpg",
  "image/webp": "webp",
  "application/pdf": "pdf",
};
const VALID_PLANS = new Set(["pass-15", "pass-30", "ultra-30", "wallet-topup"]);
const INTENT_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
      ...CORS_HEADERS,
    },
  });
}

function generateIntentCode(): string {
  const bytes = new Uint8Array(6);
  crypto.getRandomValues(bytes);
  let out = "OM-";
  for (let i = 0; i < 6; i++) {
    out += INTENT_ALPHABET[bytes[i] % INTENT_ALPHABET.length];
  }
  return out;
}

async function verifyTurnstileIfRequired(
  token: string,
  req: Request,
  captchaEnabled: boolean,
): Promise<{ ok: boolean; message?: string }> {
  if ((Deno.env.get("TURNSTILE_BYPASS_DEV") ?? "").trim().toLowerCase() === "true") {
    return { ok: true };
  }
  const secret = (Deno.env.get("TURNSTILE_SECRET_KEY") ?? "").trim();
  if (!secret || !captchaEnabled) {
    return { ok: true };
  }
  const clean = token.trim();
  if (!clean) {
    return { ok: false, message: "Please complete the verification check before uploading." };
  }
  const remoteIp =
    req.headers.get("cf-connecting-ip") ||
    req.headers.get("x-forwarded-for")?.split(",")[0]?.trim() ||
    "";
  const body = new URLSearchParams({ secret, response: clean });
  if (remoteIp) body.set("remoteip", remoteIp);

  try {
    const resp = await fetch("https://challenges.cloudflare.com/turnstile/v0/siteverify", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: body.toString(),
    });
    const data = (await resp.json().catch(() => ({}))) as { success?: boolean; "error-codes"?: string[] };
    if (data.success) return { ok: true };
    const codes = Array.isArray(data["error-codes"]) ? data["error-codes"].join(", ") : "";
    return {
      ok: false,
      message: codes ? `Verification failed (${codes}). Please retry.` : "Verification failed. Please retry.",
    };
  } catch {
    return { ok: false, message: "Could not verify bot check. Please retry." };
  }
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return jsonResponse({ ok: true }, 200);

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  if (!supabaseUrl || !serviceRoleKey) {
    return jsonResponse({ error: "unconfigured", message: "Missing Supabase service configuration." }, 503);
  }

  const admin = createClient(supabaseUrl, serviceRoleKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  const { data: cfgRow } = await admin.from("app_settings").select("*").eq("id", 1).maybeSingle();
  const topupPaused = Boolean(cfgRow?.topup_paused ?? false);
  const paymentLink = String(cfgRow?.payment_link ?? "https://sociabuzz.com/minetallestmc/tribe");
  const freeStarterQuota = Number(cfgRow?.free_starter_quota ?? 1_000_000);
  const coinQuotaUnits = Number(cfgRow?.coin_quota_units ?? 250_000);
  const captchaEnabled = cfgRow?.captcha_enabled !== false;

  const plans = [
    {
      id: "pass-30",
      name: "30-day pass",
      price_myr: 29,
      days: 30,
      bundle_units: Number(cfgRow?.pass_30_quota ?? 50_000_000),
      coin_cost: Number(cfgRow?.pass_30_coin_cost ?? 29),
    },
    {
      id: "pass-15",
      name: "15-day pass",
      price_myr: 14.99,
      days: 15,
      bundle_units: Number(cfgRow?.pass_15_quota ?? 25_000_000),
      coin_cost: Number(cfgRow?.pass_15_coin_cost ?? 15),
    },
    {
      id: "ultra-30",
      name: "Ultra",
      price_myr: 89,
      days: 30,
      bundle_units: Number(cfgRow?.ultra_30_quota ?? 200_000_000),
      coin_cost: Number(cfgRow?.ultra_30_coin_cost ?? 89),
    },
  ];

  // ==================== SociaBuzz Webhook (unauthenticated, token-verified) ====================
  const authHeader = req.headers.get("Authorization") ?? "";
  const bearer = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";

  if (req.method === "POST" && !bearer) {
    const contentType = (req.headers.get("content-type") ?? "").toLowerCase();
    if (!contentType.includes("application/json")) {
      return jsonResponse({ error: "unauthorized", message: "Missing bearer token." }, 401);
    }

    const expectedWebhookToken = (Deno.env.get("SOCIABUZZ_WEBHOOK_TOKEN") ?? "").trim();
    const urlObj = new URL(req.url);
    const providedToken =
      (req.headers.get("x-sociabuzz-token") ?? "").trim() ||
      (urlObj.searchParams.get("token") ?? "").trim();

    let payload: Record<string, unknown> = {};
    try {
      payload = (await req.json()) as Record<string, unknown>;
    } catch {
      return jsonResponse({ error: "invalid_json" }, 400);
    }

    const bodyToken = String(payload.token ?? "").trim();
    if (expectedWebhookToken && providedToken !== expectedWebhookToken && bodyToken !== expectedWebhookToken) {
      return jsonResponse({ error: "forbidden", message: "Invalid SociaBuzz webhook token." }, 403);
    }

    const externalId = String(payload.id ?? payload.transaction_id ?? `SBZ-${Date.now()}`).trim();
    const amount = Number(payload.amount_raw ?? payload.amount ?? 0);
    const currency = String(payload.currency ?? "MYR").trim().toUpperCase() || "MYR";
    const supporterName = String(payload.supporter ?? payload.supporter_name ?? "").trim();
    const supporterEmail = String(payload.email_supporter ?? payload.supporter_email ?? "").trim();
    const message = String(payload.message ?? "").trim();
    const codeMatch = message.match(/\b(OM-[A-Z0-9]{6})\b/i);
    const intentCode = codeMatch ? codeMatch[1].toUpperCase() : null;

    const { data: result, error } = await admin.rpc("process_sociabuzz_webhook", {
      p_external_id: externalId,
      p_amount: Number.isFinite(amount) ? amount : 0,
      p_currency: currency,
      p_supporter_name: supporterName,
      p_supporter_email: supporterEmail,
      p_message: message,
      p_intent_code: intentCode,
      p_raw_payload: payload,
    });
    if (error) {
      return jsonResponse({ error: "webhook_error", message: error.message }, 500);
    }

    if (result?.status === "auto_approved" && result?.user_id) {
      await notifyPaymentReview(admin, {
        userId: String(result.user_id),
        decision: "approved",
        planId: String(result.plan_id ?? "pass-30"),
        reference: externalId,
        paidUntil: result.paid_until ?? null,
        creditGranted: Number(result.credit_granted ?? 0),
        unitsGranted: Number(result.units_granted ?? 0),
      });
    }

    return jsonResponse({ ok: true, result });
  }

  // ==================== Authenticated User Endpoints ====================
  if (!bearer) {
    return jsonResponse({ error: "unauthorized", message: "Sign in required." }, 401);
  }
  const { data: userData, error: userErr } = await admin.auth.getUser(bearer);
  if (userErr || !userData?.user) {
    return jsonResponse({ error: "unauthorized", message: "Invalid or expired session." }, 401);
  }
  const user = userData.user;

  // ---------- GET: Payments Overview ----------
  if (req.method === "GET") {
    const [{ data: creditRow }, { data: reqRows }] = await Promise.all([
      admin.from("user_credits").select("*").eq("user_id", user.id).maybeSingle(),
      admin
        .from("payment_requests")
        .select("*")
        .eq("user_id", user.id)
        .order("created_at", { ascending: false })
        .limit(30),
    ]);

    const nowMs = Date.now();
    const ultraUntil = creditRow?.ultra_until ?? null;
    const paidUntil = creditRow?.paid_until ?? null;
    const isUltra = Boolean(ultraUntil && Date.parse(ultraUntil) > nowMs);
    const isPaid = isUltra || Boolean(paidUntil && Date.parse(paidUntil) > nowMs);

    const enrichedRequests = await Promise.all(
      (reqRows ?? []).map(async (r) => {
        let receiptUrl: string | null = null;
        if (r.receipt_path) {
          const { data: signed } = await admin.storage
            .from("receipts")
            .createSignedUrl(String(r.receipt_path), 600);
          receiptUrl = signed?.signedUrl ?? null;
        }
        return {
          ...r,
          receipt_url: receiptUrl,
        };
      }),
    );

    return jsonResponse({
      credits: {
        ...(creditRow ?? {}),
        is_ultra: isUltra,
        is_paid: isPaid,
        has_paid: Boolean(creditRow?.has_paid ?? false),
        free_starter_quota: freeStarterQuota,
      },
      plans,
      payment_link: paymentLink,
      topup_paused: topupPaused,
      free_starter_quota: freeStarterQuota,
      coin_quota_units: coinQuotaUnits,
      requests: enrichedRequests,
    });
  }

  // ---------- POST: Create Intent or Upload Receipt ----------
  if (req.method === "POST") {
    if (topupPaused) {
      return jsonResponse(
        { error: "topup_paused", message: "Checkout and receipt uploads are temporarily paused." },
        503,
      );
    }

    const contentType = (req.headers.get("content-type") ?? "").toLowerCase();

    // 1. Multipart receipt upload
    if (contentType.includes("multipart/form-data")) {
      const form = await req.formData();
      const planId = String(form.get("plan_id") ?? "").trim();
      const amountMyr = Number(String(form.get("amount_myr") ?? "").trim());
      const reference = String(form.get("reference") ?? "").trim();
      const note = String(form.get("note") ?? "").trim().slice(0, 500);
      const turnstileToken = String(form.get("turnstile_token") ?? "").trim();
      const receiptFile = form.get("receipt");

      if (!VALID_PLANS.has(planId)) {
        return jsonResponse({ error: "invalid_plan", message: "Please select a valid plan." }, 400);
      }
      if (!Number.isFinite(amountMyr) || amountMyr <= 0) {
        return jsonResponse({ error: "invalid_amount", message: "Enter a valid payment amount greater than 0." }, 400);
      }
      if (!reference || reference.length > 120) {
        return jsonResponse({ error: "invalid_reference", message: "Enter your SociaBuzz transaction reference." }, 400);
      }
      if (!(receiptFile instanceof File) || receiptFile.size <= 0) {
        return jsonResponse({ error: "missing_receipt", message: "Please attach your receipt file." }, 400);
      }
      if (receiptFile.size > MAX_RECEIPT_BYTES) {
        return jsonResponse({ error: "file_too_large", message: "Receipt file must be 5 MB or smaller." }, 400);
      }
      const ext = ALLOWED_MIME_EXT[receiptFile.type.toLowerCase()];
      if (!ext) {
        return jsonResponse(
          { error: "unsupported_file_type", message: "Receipt must be a PNG, JPEG, WEBP, or PDF file." },
          400,
        );
      }

      const tsCheck = await verifyTurnstileIfRequired(turnstileToken, req, captchaEnabled);
      if (!tsCheck.ok) {
        return jsonResponse({ error: "captcha_failed", message: tsCheck.message ?? "Bot check failed." }, 400);
      }

      const filePath = `${user.id}/${Date.now()}-${crypto.randomUUID()}.${ext}`;
      const bytes = new Uint8Array(await receiptFile.arrayBuffer());
      const { error: uploadErr } = await admin.storage
        .from("receipts")
        .upload(filePath, bytes, { contentType: receiptFile.type, upsert: false });

      if (uploadErr) {
        return jsonResponse({ error: "upload_failed", message: uploadErr.message }, 500);
      }

      const { data: inserted, error: insertErr } = await admin
        .from("payment_requests")
        .insert({
          user_id: user.id,
          plan_id: planId,
          amount_myr: Math.round(amountMyr * 100) / 100,
          reference,
          note,
          receipt_path: filePath,
          status: "pending",
          source: "manual_receipt",
        })
        .select("*")
        .single();

      if (insertErr) {
        await admin.storage.from("receipts").remove([filePath]).catch(() => {});
        return jsonResponse({ error: "db_error", message: insertErr.message }, 500);
      }

      const notifyAdminEmail = (Deno.env.get("RECEIPT_NOTIFY_EMAIL") ?? "").trim();
      if (notifyAdminEmail) {
        await sendUserEmail({
          to: notifyAdminEmail,
          subject: `[Openmi] New receipt uploaded: ${planId} (RM ${amountMyr.toFixed(2)})`,
          text: [
            `User: ${user.email || user.id}`,
            `Plan: ${planId}`,
            `Amount (MYR): RM ${amountMyr.toFixed(2)}`,
            `Reference: ${reference}`,
            note ? `Note: ${note}` : "",
            `Request ID: ${inserted.id}`,
          ]
            .filter(Boolean)
            .join("\n"),
        });
      }

      return jsonResponse({ ok: true, request: inserted }, 201);
    }

    // 2. JSON create_intent
    let body: Record<string, unknown> = {};
    try {
      body = (await req.json()) as Record<string, unknown>;
    } catch {
      return jsonResponse({ error: "invalid_json", message: "Expected JSON body." }, 400);
    }

    if (body.action === "create_intent") {
      const planId = String(body.plan_id ?? "").trim();
      if (!VALID_PLANS.has(planId)) {
        return jsonResponse({ error: "invalid_plan", message: "Unsupported plan ID." }, 400);
      }
      const expectedMyr =
        planId === "pass-15" ? 14.99 : planId === "pass-30" ? 29 : planId === "ultra-30" ? 89 : 1;
      const expiresAt = new Date(Date.now() + 2 * 60 * 60 * 1000).toISOString();
      let created = null;
      let lastErr: string | null = null;
      for (let attempt = 0; attempt < 5; attempt++) {
        const code = generateIntentCode();
        const { data, error } = await admin
          .from("payment_intents")
          .insert({
            user_id: user.id,
            plan_id: planId,
            expected_myr: expectedMyr,
            code,
            status: "pending",
            expires_at: expiresAt,
          })
          .select("id, code, plan_id, expires_at")
          .single();
        if (!error && data) {
          created = data;
          break;
        }
        lastErr = error?.message ?? "Failed to create intent";
      }
      if (!created) {
        return jsonResponse({ error: "intent_failed", message: lastErr ?? "Could not generate payment code." }, 500);
      }
      return jsonResponse({ ok: true, intent: created });
    }

    return jsonResponse({ error: "unknown_action", message: "Unsupported action." }, 400);
  }

  return jsonResponse({ error: "method_not_allowed" }, 405);
});
