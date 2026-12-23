// CRM blog editor (staff only). Public blog text lives in extra.ts (insights).
import type { Lang } from "./dictionaries";

const en = {
  status: { draft: "Draft", in_review: "In review", scheduled: "Scheduled", published: "Published", archived: "Archived" } as Record<string, string>,
  all: "All", none: "No articles here yet.", goesLive: "Goes live", publishedOn: "Published", noHindi: "English only", both: "English and Hindi",
  details: "Article details", image: "Featured image", noImage: "No featured image", notApproved: "not approved yet",
  imageHelp: "Upload and approve images in the image library first. Wide images (16:9, at least 1600 px) work best.",
  featured: "Show as the lead article on the blog",
  slugHelp: "The web address: short, lowercase, words joined by hyphens. The Hindi article may use the same slug.",
  summaryHelp: "Shown under the title and on the blog cards.",
  bodyHelp: "Blank line: new paragraph. “## ” heading, “### ” smaller heading, “- ” list, “1. ” numbered list, “> ” quotation, **bold**, [link text](/properties).",
  tags: "Tags", tagsHelp: "Separate with commas, up to 10.", coverAlt: "Image alt text", coverAltHelp: "What the picture shows. Empty: the text from the image library is used.",
  seo: "Search and sharing", seoTitle: "SEO title", seoTitleHelp: "About 60 characters. Empty: the article title is used.",
  meta: "Meta description", metaHelp: "About 155 characters. Empty: the summary is used.",
  canonical: "Canonical URL", canonicalHelp: "Leave empty. Only for an article that was first published on another website.",
  preview: "Search result preview", saving: "Saving…", failed: "Not saved. Your text is still here.",
  approve: "Publish", facts: "I have read this article and checked its facts, prices, figures and sources.",
  factsNote: "Never publish property facts, market statistics, prices or investment claims without a source. Text drafted with AI needs the same check.",
  time: "Go live at (India time)", schedule: "Schedule", submit: "Submit for review", other: "Change status",
  unsaved: "You have unsaved changes. Save them first; the publishing options then appear again.",
  checkedBy: "Facts checked by {name}, {date}", locked: "This article is live or scheduled. Only staff with publishing permission can change it.",
};
type Dict = typeof en;

const hi: Dict = {
  status: { draft: "ड्राफ्ट", in_review: "समीक्षा में", scheduled: "निर्धारित", published: "प्रकाशित", archived: "संग्रहीत" },
  all: "सभी", none: "यहाँ अभी कोई लेख नहीं है।", goesLive: "लाइव होगा", publishedOn: "प्रकाशित", noHindi: "केवल अंग्रेज़ी", both: "अंग्रेज़ी और हिन्दी",
  details: "लेख विवरण", image: "मुख्य चित्र", noImage: "कोई मुख्य चित्र नहीं", notApproved: "अभी स्वीकृत नहीं",
  imageHelp: "पहले चित्र संग्रह में चित्र अपलोड और स्वीकृत करें। चौड़े चित्र (16:9, कम से कम 1600 px) सबसे अच्छे रहते हैं।",
  featured: "ब्लॉग पर मुख्य लेख के रूप में दिखाएँ",
  slugHelp: "वेब पता: छोटा, अंग्रेज़ी के छोटे अक्षर, शब्दों के बीच हाइफ़न। हिन्दी लेख में वही स्लग रख सकते हैं।",
  summaryHelp: "शीर्षक के नीचे और ब्लॉग कार्ड पर दिखता है।",
  bodyHelp: "खाली पंक्ति: नया अनुच्छेद। “## ” शीर्षक, “### ” छोटा शीर्षक, “- ” सूची, “1. ” क्रमांकित सूची, “> ” उद्धरण, **मोटा**, [लिंक](/properties)।",
  tags: "टैग", tagsHelp: "अल्पविराम से अलग करें, अधिकतम 10।", coverAlt: "चित्र का वर्णन (alt)", coverAltHelp: "चित्र में क्या है। खाली: चित्र संग्रह का वर्णन लिया जाएगा।",
  seo: "सर्च और शेयरिंग", seoTitle: "SEO शीर्षक", seoTitleHelp: "लगभग 60 अक्षर। खाली: लेख का शीर्षक लिया जाएगा।",
  meta: "मेटा विवरण", metaHelp: "लगभग 155 अक्षर। खाली: सारांश लिया जाएगा।",
  canonical: "कैनोनिकल URL", canonicalHelp: "खाली रखें। केवल तब भरें जब लेख पहले किसी और वेबसाइट पर छपा हो।",
  preview: "सर्च परिणाम का पूर्वावलोकन", saving: "सहेजा जा रहा है…", failed: "सहेजा नहीं गया। आपका लिखा हुआ यहीं सुरक्षित है।",
  approve: "प्रकाशन", facts: "मैंने यह लेख पढ़ा है और इसके तथ्य, कीमतें, आँकड़े और स्रोत जाँच लिए हैं।",
  factsNote: "बिना स्रोत के संपत्ति के तथ्य, बाज़ार के आँकड़े, कीमतें या निवेश के दावे कभी प्रकाशित न करें। AI से लिखे मसौदे की भी यही जाँच ज़रूरी है।",
  time: "लाइव होने का समय (भारतीय समय)", schedule: "समय निर्धारित करें", submit: "समीक्षा के लिए भेजें", other: "स्थिति बदलें",
  unsaved: "कुछ बदलाव सहेजे नहीं गए हैं। पहले सहेजें; उसके बाद प्रकाशन के विकल्प फिर दिखेंगे।",
  checkedBy: "तथ्य जाँचे: {name}, {date}", locked: "यह लेख लाइव या निर्धारित है। केवल प्रकाशन अनुमति वाले कर्मचारी इसे बदल सकते हैं।",
};

export type BlogStaffDictionary = Dict;
export const getBlogStaffDictionary = (lang: Lang): Dict => (lang === "hi" ? hi : en);
