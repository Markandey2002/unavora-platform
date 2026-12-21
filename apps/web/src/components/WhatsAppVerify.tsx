"use client";

import { useActionState, useEffect, useState } from "react";
import { whatsappAction, type OtpState } from "@/app/[lang]/(site)/account/actions";
import type { Dictionary } from "@/i18n/dictionaries";

/** Seconds left until `at` (epoch ms), ticking once per second; 0 when passed or unknown. */
function useSecondsLeft(at?: number): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    setNow(Date.now());   // restart from the real current time whenever a new deadline arrives
    if (!at || at <= Date.now()) return;
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [at]);
  return at ? Math.max(0, Math.ceil((at - now) / 1000)) : 0;
}

/**
 * WhatsApp number verification (server action → BFF → API; the code never touches client storage or logs).
 * States: phone entry → sending → code sent (expiry countdown, resend cooldown) → verifying → verified;
 * errors: delivery failed (back to the number), wrong code, expired, locked, too many requests, unavailable.
 */
export function WhatsAppVerify({ lang, t }: { lang: string; t: Dictionary }) {
  const [state, action, pending] = useActionState<OtpState, FormData>(whatsappAction, { step: "phone" });
  const [intent, setIntent] = useState<"send" | "verify" | "change">("send");
  const expiresIn = useSecondsLeft(state.expiresAt);
  const resendIn = useSecondsLeft(state.resendAt);
  const field = "mt-1 block min-h-11 w-full rounded-lg border border-slate/40 bg-white px-3 py-2 text-base";

  if (state.step === "done") {
    return (
      <div role="status" className="rounded-lg bg-gold/30 p-4" data-testid="whatsapp-verified">
        <p className="font-semibold">{t.whatsappVerified}: {state.phone}</p>
        <p className="mt-1 text-sm">{t.whatsappVerifiedNote}</p>
      </div>
    );
  }
  const expired = state.step === "code" && state.expiresAt !== undefined && expiresIn === 0;
  const error =
    state.error === "otp_delivery_failed" ? t.otpDeliveryFailed
    : state.error === "otp_invalid" ? t.otpInvalid
    : state.error === "otp_expired" || state.error === "otp_not_requested" ? t.otpExpired
    : state.error === "otp_locked" ? t.otpLocked
    : state.error === "otp_resend_too_soon" || state.error === "otp_rate_limited" ? t.otpTooSoon
    : state.error === "invalid_phone" ? t.errorPhone
    : state.error === "whatsapp_unavailable" ? t.otpUnavailable
    : state.error ? t.errorGeneric : null;
  const last4 = (state.phone ?? "").replace(/\D/g, "").slice(-4);
  const mmss = `${Math.floor(expiresIn / 60)}:${String(expiresIn % 60).padStart(2, "0")}`;

  return (
    <form action={action} className="space-y-3" aria-busy={pending}>
      <input type="hidden" name="lang" value={lang} />
      <label className="block text-sm">{t.whatsappNumber}
        <input name="phone" required inputMode="tel" autoComplete="tel" maxLength={20} defaultValue={state.phone}
          readOnly={state.step === "code"} className={field} />
      </label>
      {state.step === "code" && (
        <>
          {state.message === "sent" && !expired && !state.error && (
            <p role="status" className="text-sm" data-testid="otp-sent">{t.codeSentTo.replace("{last4}", last4)}</p>
          )}
          {!expired && state.expiresAt !== undefined && (
            <p className="text-xs text-muted" data-testid="otp-expiry">{t.codeValidFor.replace("{t}", mmss)}</p>
          )}
          {expired
            ? <p role="alert" className="text-sm font-medium text-red-700" data-testid="otp-expired">{t.otpExpired}</p>
            : (
              <label className="block text-sm">{t.codeLabel}
                <input name="code" required inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} className={field} />
              </label>
            )}
        </>
      )}
      {error && !expired && <p role="alert" className="text-sm font-medium text-red-700" data-testid="otp-error">{error}</p>}
      {pending && (
        <p role="status" className="text-sm text-muted">{intent === "verify" ? t.otpVerifying : t.otpSending}</p>
      )}
      <div className="flex flex-wrap items-center gap-3">
        {state.step === "code" && !expired && (
          <button name="intent" value="verify" disabled={pending} onClick={() => setIntent("verify")}
            className="min-h-12 rounded-lg bg-navy px-6 font-semibold text-ivory disabled:opacity-60">{t.verify}</button>
        )}
        <button name="intent" value="send" disabled={pending || (state.step === "code" && resendIn > 0)} onClick={() => setIntent("send")}
          formNoValidate={state.step === "code"} data-testid="otp-send"
          className={state.step === "code" && !expired
            ? "min-h-12 rounded-lg border border-navy px-6 font-semibold disabled:opacity-60"
            : "min-h-12 rounded-lg bg-navy px-6 font-semibold text-ivory disabled:opacity-60"}>
          {state.step === "code" ? t.resendCode : t.sendCode}
        </button>
        {state.step === "code" && resendIn > 0 && (
          <span className="text-xs text-muted" aria-live="polite" data-testid="otp-cooldown">{t.resendIn.replace("{s}", String(resendIn))}</span>
        )}
        {state.step === "code" && (
          <button name="intent" value="change" formNoValidate disabled={pending} onClick={() => setIntent("change")}
            className="min-h-11 text-sm font-semibold text-navy underline underline-offset-4">{t.changeNumber}</button>
        )}
      </div>
    </form>
  );
}
