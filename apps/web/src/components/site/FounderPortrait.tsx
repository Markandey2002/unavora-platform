import Image from "next/image";
import type { ImageSlot } from "@/lib/assets";
import { BRAND } from "@/lib/brand";

/**
 * Founder portrait, framed at the photograph's own proportions (nothing cropped). Without a photograph the frame is
 * 4:5 and shows a branded placeholder (logo green, gold rule, UA monogram on cream) — never a stock or generated
 * likeness. `people.founder` in lib/assets.ts supplies the photograph; replacing it needs no layout change.
 */
export function FounderPortrait({ photo, lang, alt, pendingText, pendingLabel, priority = false }: {
  photo: ImageSlot; lang: string; alt: string; pendingText: string; pendingLabel: string; priority?: boolean;
}) {
  return (
    <div className="relative mx-auto w-[calc(100%-1rem)] max-w-[20rem] sm:max-w-sm lg:w-full lg:max-w-none">
      {/* offset gold frame behind the portrait */}
      <div aria-hidden className="absolute -bottom-3 -right-3 left-3 top-3 border border-gold-600/70 sm:-bottom-4 sm:-right-4 sm:left-4 sm:top-4" />
      <div className="relative aspect-[4/5] overflow-hidden shadow-[var(--shadow-lift)]"
        style={{ backgroundColor: BRAND.colours.green, ...(photo ? { aspectRatio: `${photo.width} / ${photo.height}` } : {}) }}>
        {photo ? (
          <Image src={photo.src} alt={(lang === "hi" ? photo.alt.hi : photo.alt.en) || alt} fill priority={priority}
            sizes="(min-width: 1024px) 40vw, (min-width: 640px) 24rem, 90vw" className="object-cover" />
        ) : (
          <div role="img" aria-label={pendingLabel} data-testid="founder-portrait-placeholder"
            className="absolute inset-0 flex flex-col items-center justify-center gap-6 p-8">
            <div aria-hidden className="absolute inset-4 border border-gold/35" />
            <div aria-hidden className="bg-[#FEFAF7] px-5 py-4 shadow-[var(--shadow-card)]">
              <Image src={BRAND.logo.mark.src} width={BRAND.logo.mark.width} height={BRAND.logo.mark.height} alt=""
                sizes="160px" className="h-auto w-28 sm:w-36" />
            </div>
            <span aria-hidden className="h-px w-16 bg-gold" />
            <span aria-hidden className="eyebrow text-center text-ivory/80">{pendingText}</span>
          </div>
        )}
      </div>
    </div>
  );
}
