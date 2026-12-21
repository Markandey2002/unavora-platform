import { BRAND } from "../lib/brand";   // relative: also loaded by Vitest (no path aliases)
import type { Lang } from "./dictionaries";

/**
 * "Meet Our Founder & Director" (/[lang]/about/founder). Biography supplied by the owner on 2026-11-14 and used
 * verbatim, except that the retired name "UA INFRA REAL ESTATE" reads as the public brand and the retired closing
 * tagline is dropped (owner's choice, D-048). The legal entity name was confirmed by the owner in the same message.
 * Statements are the company's own; they have NOT been independently verified. Do not add qualifications,
 * employers, awards, clients, transactions or figures that the owner has not supplied.
 *
 * English only: no reviewed Hindi translation exists, so the Hindi page shows this English text (marked lang="en")
 * with a "translation pending" note, is not indexed and has no Hindi hreflang. When a reviewed translation arrives,
 * add `hi` to `founderProfile` and the Hindi page switches over without layout changes.
 */
const brandName = BRAND.name.en;

const en = {
  name: "Rahul Shukla",
  designation: `Founder & Director | ${brandName}`,
  legalEntity: "UNAVORA ANANT INFRA REAL ESTATE PVT. LTD.",
  qualifications: ["MBA – Sales & Marketing Management", "CISI Level 3 – Wealth & Investment Management, London, UK"],
  expertise: ["International Banking", "Wealth Management", "Real Estate Leadership", "Strategic Business Development"],
  tagline: "Global Perspective. Financial Expertise. Real Estate Excellence.",
  email: "Rahul.Shukla@uainfrarealestate.com",
  bio: {
    title: "Meet Our Founder",
    paragraphs: [
      "Mr. Rahul Shukla is a distinguished banking and financial services professional, entrepreneur, and visionary business leader with over eight years of combined professional experience across India and the United Arab Emirates (UAE), complemented by an international business outlook encompassing the sophisticated financial and real estate markets of Dubai and Singapore.",
      "With an accomplished background in corporate banking, wealth and investment management, real estate finance, strategic sales, and business leadership, he brings together financial expertise, commercial intelligence, and a forward-thinking entrepreneurial mindset.",
      "His understanding of international financial practices and evolving investment markets influences his vision of introducing globally inspired professionalism, transparency, and service excellence into India’s real estate industry.",
      `As the Founder & Director of ${brandName}, Mr. Shukla is committed to establishing a trusted real estate organisation that combines financial knowledge, innovative business strategies, and enduring client relationships.`,
    ],
  },
  academic: {
    title: "Academic Excellence & International Qualifications",
    cards: [
      { title: "Master of Business Administration (MBA)", detail: "Sales & Marketing Management",
        body: "Mr. Shukla holds a Master of Business Administration (MBA) in Sales & Marketing Management, strengthening his expertise in corporate strategy, business development, marketing leadership, and organisational management." },
      { title: "CISI Level 3 International Certificate", detail: "Wealth & Investment Management · Chartered Institute for Securities & Investment (CISI), London, UK",
        body: "He also holds the prestigious CISI Level 3 International Certificate in Wealth & Investment Management, awarded by the Chartered Institute for Securities & Investment (CISI), headquartered in London, United Kingdom." },
    ],
    closing: "His academic and professional qualifications provide a strong foundation in investment principles, financial markets, wealth preservation, risk management, and strategic asset allocation.",
  },
  banking: {
    title: "Banking, Wealth Management & Financial Leadership",
    paragraphs: [
      "Throughout his career, Mr. Shukla has developed substantial expertise in corporate banking, credit assessment, business financing, trade finance, secured lending, financial structuring, and high-value relationship management.",
      "His professional exposure includes engagements with corporate clients, real estate developers, construction businesses, entrepreneurs, and financial institutions.",
      "His knowledge of wealth management and financial planning principles adds a valuable dimension to his understanding of real estate as an asset class for long-term wealth creation.",
    ],
    areasLabel: "Areas of expertise",
    areas: ["Corporate banking", "Credit assessment", "Business financing", "Trade finance", "Secured lending", "Financial structuring", "High-value relationship management"],
  },
  realEstate: {
    title: "Real Estate Expertise & Strategic Vision",
    lead: "Mr. Shukla approaches real estate with a combination of market intelligence, financial analysis, commercial foresight, and client-focused decision-making.",
    focusIntro: "His areas of focus include residential and commercial property, land investment opportunities, property valuation, developer assessment, investment feasibility, capital appreciation, and rental yield analysis.",
    focusLabel: "Areas of focus",
    focus: ["Residential and commercial property", "Land investment opportunities", "Property valuation", "Developer assessment", "Investment feasibility", "Capital appreciation", "Rental yield analysis"],
    vision: `Under his leadership, ${brandName} aims to establish a premium, professionally managed real estate services platform across Lucknow, Noida, Prayagraj, and Delhi NCR.`,
    cities: ["Lucknow", "Noida", "Prayagraj", "Delhi NCR"],
  },
  message: {
    title: "A Message from Our Founder",
    paragraphs: [
      "My vision is to bring together international business standards, financial intelligence, and real estate expertise to create an organisation where trust defines every relationship and excellence guides every transaction.",
      `At ${brandName}, we believe that real estate is not simply about buying and selling property. It is about creating opportunities, securing futures, and building lasting value for generations.`,
    ],
    signName: "Rahul Shukla",
    signRole: "Founder & Director",
    signCompany: brandName,
  },
};

export type FounderProfile = typeof en;

/** Reviewed profile text per language; `hi` stays absent until a native-speaker review is approved. */
export const founderProfile: { en: FounderProfile; hi?: FounderProfile } = { en };

/** Page chrome (labels only). Hindi labels are draft UI wording, like the rest of the site's Hindi interface. */
const labels = {
  en: {
    nav: "Founder & Director",
    pageTitle: "Meet Our Founder & Director",
    metaTitle: "Rahul Shukla — Founder & Director",
    metaDescription: `Meet Rahul Shukla, Founder & Director of ${brandName}: international banking, wealth management and real estate leadership across Lucknow, Noida, Prayagraj and Delhi NCR.`,
    qualificationsLabel: "Qualifications",
    expertiseLabel: "Expertise",
    emailCta: "Email Rahul Shukla",
    readMessage: "Read his message",
    contactTitle: "Speak with our founder",
    contactBody: "For investment discussions, partnerships or enquiries, write to Mr. Shukla directly or reach our team through the contact page.",
    contactPage: "Contact our team",
    portraitAlt: "Portrait of Rahul Shukla, Founder & Director",
    portraitPending: "Portrait to follow",
    portraitPendingLabel: "Portrait of Rahul Shukla, Founder & Director — photograph to be added",
    translationPending: "",
  },
  hi: {
    nav: "संस्थापक एवं निदेशक",
    pageTitle: "हमारे संस्थापक एवं निदेशक",
    metaTitle: "राहुल शुक्ला — संस्थापक एवं निदेशक",
    metaDescription: `${BRAND.name.hi} के संस्थापक एवं निदेशक राहुल शुक्ला का परिचय।`,
    qualificationsLabel: "योग्यताएँ",
    expertiseLabel: "विशेषज्ञता",
    emailCta: "राहुल शुक्ला को ई-मेल करें",
    readMessage: "उनका संदेश पढ़ें",
    contactTitle: "हमारे संस्थापक से बात करें",
    contactBody: "निवेश, साझेदारी या किसी भी पूछताछ के लिए श्री शुक्ला को सीधे लिखें या संपर्क पृष्ठ से हमारी टीम से जुड़ें।",
    contactPage: "हमारी टीम से संपर्क करें",
    portraitAlt: "राहुल शुक्ला, संस्थापक एवं निदेशक का चित्र",
    portraitPending: "चित्र जल्द ही",
    portraitPendingLabel: "राहुल शुक्ला, संस्थापक एवं निदेशक का चित्र — फ़ोटो जोड़ी जानी है",
    translationPending: "इस पृष्ठ का हिन्दी अनुवाद समीक्षा के लिए लंबित है। तब तक नीचे अंग्रेज़ी संस्करण दिखाया गया है।",
  },
} satisfies Record<Lang, Record<string, string>>;

export type FounderLabels = (typeof labels)["en"];
export const founderLabels = (lang: Lang): FounderLabels => labels[lang];
export const FOUNDER_PATH = "/about/founder";
