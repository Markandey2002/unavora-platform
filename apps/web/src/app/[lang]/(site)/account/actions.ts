"use server";

import { cookies } from "next/headers";
import { customerApi, sessionFrom } from "@/lib/customer";

export type OtpState = {
  step: "phone" | "code" | "done"; phone?: string; code?: string; message?: "sent" | "verified"; error?: string;
  /** epoch ms: when the current code expires / when a new code may be requested (drives the on-screen countdowns) */
  expiresAt?: number; resendAt?: number;
};

export async function whatsappAction(prev: OtpState, form: FormData): Promise<OtpState> {
  const session = sessionFrom(await cookies());
  if (!session) return { step: "phone", error: "session_required" };
  const intent = String(form.get("intent") ?? "");
  const lang = String(form.get("lang") ?? "en");
  const phone = String(form.get("phone") ?? prev.phone ?? "").trim();

  if (intent === "change") return { step: "phone" };
  if (intent === "send") {
    const r = await customerApi.requestOtp(session, phone, lang);
    if (!r.ok) {
      // a failed delivery leaves no usable code: go back to the number so it can be corrected
      const step = r.code === "otp_delivery_failed" ? "phone" : prev.step === "code" ? "code" : "phone";
      return { step, phone, error: r.code, expiresAt: step === "code" ? prev.expiresAt : undefined,
        resendAt: r.code === "otp_resend_too_soon" ? prev.resendAt ?? Date.now() + 30_000 : prev.resendAt };
    }
    if (r.data.alreadyVerified) return { step: "done", phone, message: "verified" };
    const now = Date.now();
    return { step: "code", phone, message: "sent", expiresAt: now + r.data.expiresInSeconds * 1000, resendAt: now + r.data.resendAfterSeconds * 1000 };
  }
  const r = await customerApi.verifyOtp(session, phone, String(form.get("code") ?? "").trim());
  if (!r.ok) return { step: "code", phone, error: r.code, expiresAt: prev.expiresAt, resendAt: prev.resendAt };
  return { step: "done", phone: r.data.whatsappNumber ?? phone, message: "verified" };
}

export type RequestState = { status: "idle" | "ok" | "error"; reference?: string; code?: string };

export type PrefsState = { status: "idle" | "withdrawn" | "error" };

/** Withdraws marketing consent (service contact about the customer's own requests is unaffected). */
export async function withdrawMarketingAction(_prev: PrefsState, _form: FormData): Promise<PrefsState> {
  const session = sessionFrom(await cookies());
  if (!session) return { status: "error" };
  const r = await customerApi.withdrawMarketing(session);
  return r.ok ? { status: "withdrawn" } : { status: "error" };
}

export async function customerRequestAction(_prev: RequestState, form: FormData): Promise<RequestState> {
  const session = sessionFrom(await cookies());
  if (!session) return { status: "error", code: "session_required" };
  const type = String(form.get("type") ?? "enquiry");
  if (type !== "enquiry" && type !== "callback" && type !== "site_visit") return { status: "error", code: "validation_failed" };
  if (form.get("enquiryConsent") !== "on") return { status: "error", code: "validation_failed" };
  const r = await customerApi.createRequest(session, String(form.get("idempotencyKey") ?? crypto.randomUUID()), {
    type,
    propertyId: String(form.get("propertyId") ?? "") || undefined,
    message: String(form.get("message") ?? "").trim() || undefined,
    preferredDate: String(form.get("preferredDate") ?? "") || undefined,
    enquiryConsent: true,
    marketingConsent: form.get("marketingConsent") === "on",
  });
  return r.ok ? { status: "ok", reference: r.data.reference } : { status: "error", code: r.code };
}
