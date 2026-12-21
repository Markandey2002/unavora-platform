"use client";

import { useActionState } from "react";
import { withdrawMarketingAction, type PrefsState } from "@/app/[lang]/(site)/account/actions";

type Labels = { title: string; service: string; on: string; off: string; withdraw: string; withdrawn: string; note: string; error: string };

/** Service contact and marketing are separate; this release only lets the customer WITHDRAW marketing consent. */
export function ContactPreferences({ marketing, labels }: { marketing: boolean; labels: Labels }) {
  const [state, action, pending] = useActionState<PrefsState, FormData>(withdrawMarketingAction, { status: "idle" });
  const on = marketing && state.status !== "withdrawn";
  return (
    <div data-testid="contact-preferences">
      <h2 id="prefs" className="font-display text-2xl font-semibold">{labels.title}</h2>
      <ul className="mt-3 space-y-2 text-sm">
        <li className="flex gap-2"><span aria-hidden className="text-gold-700">✓</span>{labels.service}</li>
        <li className="flex gap-2" data-testid="marketing-state"><span aria-hidden className="text-gold-700">{on ? "✓" : "–"}</span>{on ? labels.on : labels.off}</li>
      </ul>
      {on && (
        <form action={action} className="mt-4">
          <button disabled={pending} className="min-h-11 rounded-lg border border-navy px-5 text-sm font-semibold disabled:opacity-60">{labels.withdraw}</button>
        </form>
      )}
      {state.status === "withdrawn" && <p role="status" className="mt-3 rounded-lg bg-gold/30 p-3 text-sm">{labels.withdrawn}</p>}
      {state.status === "error" && <p role="alert" className="mt-3 text-sm font-medium text-red-700">{labels.error}</p>}
      <p className="mt-3 text-xs text-muted">{labels.note}</p>
    </div>
  );
}
